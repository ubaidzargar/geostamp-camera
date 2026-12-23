package app.geostamp.camera

import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.HttpsURLConnection
import java.security.cert.CertificateFactory
import java.security.KeyStore
import android.os.Build
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.drawable.toBitmap
import androidx.core.location.LocationListenerCompat
import androidx.preference.PreferenceManager
import org.json.JSONObject
import android.net.http.HttpResponseCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.atan2
import kotlin.math.roundToInt

/** Everything the renderer draws. */
data class Stamp(
    val time: ZonedDateTime,
    val label: String,
    val icon: Bitmap,
    val title: String,
    val lines: List<String>,
    val map: Bitmap?,
    val mapCredit: String,
    val logo: Bitmap?,
    val style: String,
    val top: Boolean,
)

/** Collects location, address, map, weather and compass while the camera is open. Main thread only, except [io]. */
class StampSource(private val context: Context) {
    private data class Weather(val celsius: Double, val humidity: Int, val windKmh: Double, val hpa: Double, val sky: String)

    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val locations = context.getSystemService(LocationManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool()
    private val tiles = Executors.newFixedThreadPool(8) // its own pool: a map on [io] waits for its tiles

    var location: Location? = null
        private set
    private var address: Address? = null
    private var weather: Weather? = null
    private var map: Bitmap? = null
    private var mapType = ""
    private val maps = HashMap<String, Bitmap>() // every type fetched for this place, so changing it is instant
    private var logo: Bitmap? = null
    private val icon = context.getDrawable(R.mipmap.ic_launcher)!!.toBitmap(256, 256)
    private var heading: Float? = null

    private var lookedUp: Location? = null
    private var shownFor: Location? = null
    private var lookedUpKey = ""
    private var lookedUpAt = 0L
    private var lookupComplete = false
    private var lookupRun = 0
    private var onRefreshed: ((Boolean) -> Unit)? = null

    // The Compat one also has the calls that crash before Android 11 when GPS is switched on or off.
    private val onLocation = LocationListenerCompat { accept(it) }

    private val onRotation = object : SensorEventListener {
        private val r = FloatArray(9)
        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(r, event.values)
            // Back camera looks along the device's -Z axis; this is that axis in east/north terms.
            val magnetic = Math.toDegrees(atan2(-r[2].toDouble(), -r[5].toDouble())).toFloat()
            val declination = location?.let {
                GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), it.altitude.toFloat(), System.currentTimeMillis()).declination
            } ?: 0f
            heading = magnetic + declination
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    @SuppressLint("MissingPermission") // the caller starts us only after asking; a refusal lands in the catch
    fun start() {
        logo = BitmapFactory.decodeFile(logoFile(context).path)
        sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensors.registerListener(onRotation, it, SensorManager.SENSOR_DELAY_UI)
        }
        val lat = Geo.latitude(typed("lat"))
        val lon = Geo.longitude(typed("lon"))
        if (lat != null && lon != null) {
            accept(Location(MANUAL).apply { latitude = lat; longitude = lon })
            return
        }
        if (location?.provider == MANUAL) location = null
        for (provider in listOf(LocationManager.GPS_PROVIDER, FUSED, LocationManager.NETWORK_PROVIDER)) {
            if (provider !in locations.allProviders) continue
            try {
                locations.getLastKnownLocation(provider)?.takeIf { ageMs(it) < 120_000 }?.let(::accept)
                locations.requestLocationUpdates(provider, 1000, 0f, onLocation)
            } catch (e: SecurityException) {
                Log.i(TAG, "No permission for $provider")
            }
        }
    }

    fun stop() {
        locations.removeUpdates(onLocation)
        sensors.unregisterListener(onRotation)
    }

    init {
        // Keeps map tiles on the phone, so a map seen before shows at once.
        io.execute { attempt("cache") { HttpResponseCache.getInstalled() ?: HttpResponseCache.install(File(context.cacheDir, "http"), 30L shl 20) } }
    }

    fun close() {
        io.shutdownNow()
        tiles.shutdownNow()
    }

    /** Fetches position, address, weather and map again; [done] hears whether everything arrived. */
    fun refresh(done: (Boolean) -> Unit) {
        lookedUp = null
        onRefreshed = done
        stop()
        start()
        lookUp()
    }

    /** Call every second: tries again after a failed fetch, also when the position does not change. */
    fun keepFresh() = lookUp()

    private fun ageMs(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000

    private fun accept(new: Location) {
        val old = location
        // A rough network fix must not replace a good fix from the last minute.
        if (old != null && new.provider != MANUAL && ageMs(old) < 60_000 && new.accuracy > old.accuracy * 2) return
        location = new
        lookUp()
    }

    /** Refreshes the online details when we moved, settings changed, data got old, or the last try failed. */
    private fun lookUp() {
        val here = location ?: return
        val type = prefs.getString("map", "hybrid")!!
        val wantWeather = prefs.getBoolean("weather", true)
        // Better no address or map for a moment than one from another place.
        if (shownFor?.let { near(it, here) } != true) { address = null; weather = null; map = null; maps.clear(); shownFor = here }
        if (type != mapType) { map = maps[type]; mapType = type }

        val key = "$type $wantWeather"
        val age = SystemClock.elapsedRealtime() - lookedUpAt
        val moved = lookedUp?.let { it.distanceTo(here) > 30 } ?: true
        val due = key != lookedUpKey || (moved && age > 5_000) || age > if (lookupComplete) 900_000 else 15_000
        if (lookedUp != null && !due) return

        lookedUp = here
        lookedUpKey = key
        lookedUpAt = SystemClock.elapsedRealtime()
        lookupComplete = false
        val run = ++lookupRun
        var waiting = 0
        var complete = true
        // Each part shows as soon as it is there; none waits for another.
        fun <T> part(what: String, find: () -> T?, show: (T) -> Unit) {
            waiting++
            io.execute {
                val found = attempt(what, find)
                main.post {
                    // The position can jump while we wait, for example when manual is switched on.
                    if (found != null && location?.let { near(it, here) } == true) show(found)
                    if (found == null) complete = false
                    if (--waiting == 0 && run == lookupRun) {
                        lookupComplete = complete
                        onRefreshed?.invoke(complete)
                        onRefreshed = null
                    }
                }
            }
        }
        TILES[type]?.let { (layers, _) -> part("map", { fetchMap(here, layers) }) { maps[type] = it; if (mapType == type) map = it } }
        if (wantWeather) part("weather", { fetchWeather(here) }) { weather = it }
        part("address", {
            @Suppress("DEPRECATION")
            Geocoder(context).getFromLocation(here.latitude, here.longitude, 1)?.firstOrNull()
        }) { address = it }
    }

    /** Fetches the other map types too. Called when the settings open, not always: the map services ask not to load what nobody looks at. */
    fun loadAllMaps() {
        val here = location ?: return
        for ((type, source) in TILES) if (type !in maps) io.execute {
            val found = attempt("$type map") { fetchMap(here, source.first) } ?: return@execute
            main.post { if (type !in maps && shownFor?.let { near(it, here) } == true) maps[type] = found }
        }
    }

    private fun near(a: Location, b: Location) = a.distanceTo(b) < 250

    private fun <T> attempt(what: String, block: () -> T?): T? =
        runCatching(block).onFailure { Log.w(TAG, "$what lookup failed", it) }.getOrNull()

    /** Phones before Android 7.1 do not know the authority behind the weather service: what they trust, plus that one. */
    private val trust by lazy {
        val known = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val all = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        for (name in known.aliases()) if (name.startsWith("system:")) all.setCertificateEntry(name, known.getCertificate(name))
        val extra = context.resources.openRawResource(R.raw.isrg_root_x1).use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        all.setCertificateEntry("isrg", extra)
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(all) }.trustManagers
        SSLContext.getInstance("TLS").apply { init(null, managers, null) }.socketFactory
    }

    private fun <T> get(url: String, read: (java.io.InputStream) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        if (Build.VERSION.SDK_INT < 25) (connection as? HttpsURLConnection)?.sslSocketFactory = trust
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("User-Agent", "GeoStampCamera/${BuildConfig.VERSION_NAME}")
        return connection.inputStream.use(read) // not disconnected, so the next tile reuses the connection
    }

    private fun fetchWeather(l: Location): Weather {
        // Two decimals (about 1 km) is plenty for weather and shares less.
        val url = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&current=temperature_2m,relative_humidity_2m,wind_speed_10m,pressure_msl,weather_code",
            l.latitude, l.longitude,
        )
        val now = JSONObject(get(url) { it.reader().readText() }).getJSONObject("current")
        return Weather(
            now.getDouble("temperature_2m"), now.getInt("relative_humidity_2m"),
            now.getDouble("wind_speed_10m"), now.getDouble("pressure_msl"),
            when (now.getInt("weather_code")) {
                0 -> "Clear"
                1, 2 -> "Partly cloudy"
                3 -> "Cloudy"
                45, 48 -> "Fog"
                in 51..67, in 80..82 -> "Rain"
                in 71..77, 85, 86 -> "Snow"
                in 95..99 -> "Storm"
                else -> ""
            },
        )
    }

    /** Square map picture with [l] in the exact middle and a pin on it. */
    private fun fetchMap(l: Location, layers: List<String>): Bitmap {
        val zoom = 17
        val (x, y) = Geo.worldPixel(l.latitude, l.longitude, zoom)
        val left = x - MAP_PX / 2
        val top = y - MAP_PX / 2
        val out = Bitmap.createBitmap(MAP_PX, MAP_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val columns = Geo.tile(left)..Geo.tile(left + MAP_PX - 1)
        val rows = (Geo.tile(top)..Geo.tile(top + MAP_PX - 1)).filter { it in 0 until (1 shl zoom) }
        val loading = layers.flatMapIndexed { i, layer -> columns.flatMap { tx -> rows.map { ty ->
            val url = layer.replace("{z}", "$zoom").replace("{y}", "$ty").replace("{x}", "${Math.floorMod(tx, 1 shl zoom)}")
            // Read to the end first: only then is the tile cached and the connection reused.
            val tile = tiles.submit(Callable { get(url) { it.readBytes() }.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: error("Bad tile $url") })
            Triple(i, tile, PointF((tx * 256 - left).toFloat(), (ty * 256 - top).toFloat()))
        } } }
        for ((i, tile, at) in loading) {
            // The map itself is a must; the layers with names on top are a bonus.
            val bitmap = if (i == 0) tile.get() else runCatching { tile.get() }.getOrNull() ?: continue
            canvas.drawBitmap(bitmap, at.x, at.y, null)
        }
        val c = MAP_PX / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawCircle(c, c, 22f, paint.apply { color = Color.WHITE })
        canvas.drawCircle(c, c, 16f, paint.apply { color = 0xFFE53935.toInt() })
        return out
    }

    /** What the user typed for [key]; empty when nothing was typed or manual details are switched off. */
    private fun typed(key: String) =
        if (prefs.getBoolean("manual_on", false)) prefs.getString(key, "").orEmpty().trim() else ""

    /** Where we are, with the typed altitude in place of the measured one. */
    fun position(): Location? {
        val l = location ?: return null
        val typedAltitude = Geo.altitude(typed("own_altitude")) ?: return l
        return Location(l).apply { altitude = typedAltitude }
    }

    fun current(): Stamp {
        val l = position()
        val time = Geo.time(typed("own_date"))?.atZone(ZoneId.systemDefault()) ?: ZonedDateTime.now()
        val a = address
        val title = typed("place").ifEmpty { listOfNotNull(a?.locality ?: a?.subAdminArea, a?.adminArea, a?.countryName).distinct().joinToString(", ")
            .let { "$it ${Geo.flag(a?.countryCode)}".trim() } }
        val lines = buildList {
            if (prefs.getBoolean("address", true)) add(typed("own_address").ifEmpty { a?.getAddressLine(0).orEmpty() })
            if (l != null) when (prefs.getString("coords", "decimal")) {
                "decimal" -> add(Geo.decimal(l.latitude, l.longitude))
                "dms" -> add(Geo.dms(l.latitude, l.longitude))
            }
            val pattern = prefs.getString("date", "dd/MM/yyyy hh:mm:ss a")
            add(time.format(DateTimeFormatter.ofPattern("$pattern 'GMT'xxx", Locale.ENGLISH)))
            val ownWeather = typed("own_weather")
            if (ownWeather.isNotEmpty()) add("Weather $ownWeather")
            else weather?.takeIf { prefs.getBoolean("weather", true) }?.let {
                val temp = if (prefs.getString("unit", "c") == "f") "${(it.celsius * 9 / 5 + 32).roundToInt()}°F" else "${it.celsius.roundToInt()}°C"
                add("Weather $temp ${it.sky}  Wind ${it.windKmh.roundToInt()} km/h  Humidity ${it.humidity}%  Pressure ${it.hpa.roundToInt()} hPa")
            }
            add(buildList {
                if (l != null && prefs.getBoolean("altitude", true)) {
                    if (l.hasAltitude()) add("Altitude ${l.altitude.roundToInt()} m")
                    if (l.hasAccuracy()) add("Accuracy ±${l.accuracy.roundToInt()} m")
                }
                heading?.takeIf { prefs.getBoolean("compass", true) }?.let { add("Compass ${Geo.heading(it)}") }
            }.joinToString("  "))
            for ((key, name) in listOf("person" to "Name", "contact" to "Contact", "note" to "Note")) {
                typed(key).let { if (it.isNotEmpty()) add("$name: $it") }
            }
            addAll(typed("details").lines())
        }.filter { it.isNotBlank() }
        val credit = TILES[mapType]?.second.orEmpty()
        return Stamp(
            time,
            prefs.getString("label", context.getString(R.string.app_name)).orEmpty().trim(),
            icon,
            title.ifEmpty { if (l == null) "Finding location…" else "" }, lines, map, credit, logo,
            prefs.getString("style", "dark")!!, prefs.getString("position", "bottom") == "top",
        )
    }

    companion object {
        private const val TAG = "GeoStamp"
        private const val MANUAL = "manual"

        /** LocationManager.FUSED_PROVIDER, which only has a name from Android 12 on. */
        const val FUSED = "fused"
        private const val MAP_PX = 512
        private fun esri(service: String) = "https://server.arcgisonline.com/ArcGIS/rest/services/$service/MapServer/tile/{z}/{y}/{x}"

        /** Map layers from bottom to top, and the credit their owners ask for. */
        private val TILES = mapOf(
            "hybrid" to (listOf("World_Imagery", "Reference/World_Transportation", "Reference/World_Boundaries_and_Places").map(::esri) to "© Esri, Maxar"),
            "street" to (listOf("https://tile.openstreetmap.org/{z}/{x}/{y}.png") to "© OpenStreetMap"),
            "satellite" to (listOf(esri("World_Imagery")) to "© Esri, Maxar"),
            "terrain" to (listOf(esri("World_Topo_Map")) to "© Esri, OpenStreetMap"),
        )

        fun logoFile(context: Context) = File(context.filesDir, "logo.png")
    }
}
