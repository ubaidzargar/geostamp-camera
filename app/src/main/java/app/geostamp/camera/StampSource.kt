package app.geostamp.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.preference.PreferenceManager
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.atan2
import kotlin.math.roundToInt

/** Everything the renderer draws. */
data class Stamp(
    val label: String,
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
    private val io = Executors.newSingleThreadExecutor()

    var location: Location? = null
        private set
    private var address: Address? = null
    private var weather: Weather? = null
    private var map: Bitmap? = null
    private var mapType = ""
    private var logo: Bitmap? = null
    private var heading: Float? = null

    private var lookedUp: Location? = null
    private var lookedUpKey = ""
    private var lookedUpAt = 0L
    private var lookupComplete = false

    private val onLocation = LocationListener { accept(it) }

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
        val manual = typed("manual")
        if (manual.isNotEmpty()) {
            location = null
            findManual(manual)
            return
        }
        if (location?.provider == MANUAL) location = null
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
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

    fun close() = io.shutdownNow()

    private fun findManual(text: String) {
        io.execute {
            val point = Geo.parse(text) ?: runCatching {
                @Suppress("DEPRECATION")
                Geocoder(context).getFromLocationName(text, 1)?.firstOrNull()?.let { it.latitude to it.longitude }
            }.getOrNull()
            main.post {
                // Ignore the answer if the setting changed while we were looking.
                if (point != null && typed("manual") == text) {
                    accept(Location(MANUAL).apply { latitude = point.first; longitude = point.second })
                }
            }
        }
    }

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
        val type = prefs.getString("map", "satellite")!!
        val wantWeather = prefs.getBoolean("weather", true)
        val key = "$type $wantWeather"
        val age = SystemClock.elapsedRealtime() - lookedUpAt
        val moved = lookedUp?.let { it.distanceTo(here) > 30 } ?: true
        val due = key != lookedUpKey || (moved && age > 5_000) || age > if (lookupComplete) 900_000 else 30_000
        if (lookedUp != null && !due) return

        if (lookedUp?.let { it.distanceTo(here) > 1000 } != false) { address = null; weather = null; map = null }
        if (type != mapType) map = null
        mapType = type
        lookedUp = here
        lookedUpKey = key
        lookedUpAt = SystemClock.elapsedRealtime()
        lookupComplete = false

        io.execute {
            val foundAddress = attempt("address") {
                @Suppress("DEPRECATION")
                Geocoder(context).getFromLocation(here.latitude, here.longitude, 1)?.firstOrNull()
            }
            main.post { if (lookedUp === here && foundAddress != null) address = foundAddress }
            val foundWeather = if (wantWeather) attempt("weather") { fetchWeather(here) } else null
            main.post { if (lookedUp === here && foundWeather != null) weather = foundWeather }
            val foundMap = TILES[type]?.let { attempt("map") { fetchMap(here, it.first) } }
            main.post {
                if (lookedUp === here && lookedUpKey == key) {
                    if (foundMap != null) map = foundMap
                    lookupComplete = foundAddress != null && (foundWeather != null || !wantWeather) &&
                        (foundMap != null || type !in TILES)
                }
            }
        }
    }

    private fun <T> attempt(what: String, block: () -> T?): T? =
        runCatching(block).onFailure { Log.w(TAG, "$what lookup failed", it) }.getOrNull()

    private fun <T> get(url: String, read: (java.io.InputStream) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("User-Agent", "GeoStampCamera/${BuildConfig.VERSION_NAME}")
        return try {
            connection.inputStream.use(read)
        } finally {
            connection.disconnect()
        }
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
    private fun fetchMap(l: Location, template: String): Bitmap {
        val zoom = 17
        val (x, y) = Geo.worldPixel(l.latitude, l.longitude, zoom)
        val left = x - MAP_PX / 2
        val top = y - MAP_PX / 2
        val out = Bitmap.createBitmap(MAP_PX, MAP_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        for (tx in Geo.tile(left)..Geo.tile(left + MAP_PX - 1)) for (ty in Geo.tile(top)..Geo.tile(top + MAP_PX - 1)) {
            if (ty !in 0 until (1 shl zoom)) continue
            val url = template.replace("{z}", "$zoom").replace("{y}", "$ty")
                .replace("{x}", "${Math.floorMod(tx, 1 shl zoom)}")
            val tile = get(url) { BitmapFactory.decodeStream(it) } ?: error("Bad tile $url")
            canvas.drawBitmap(tile, (tx * 256 - left).toFloat(), (ty * 256 - top).toFloat(), null)
        }
        val c = MAP_PX / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawCircle(c, c, 22f, paint.apply { color = Color.WHITE })
        canvas.drawCircle(c, c, 16f, paint.apply { color = 0xFFE53935.toInt() })
        return out
    }

    /** What the user typed for [key], or an empty string. */
    private fun typed(key: String) = prefs.getString(key, "").orEmpty().trim()

    fun current(): Stamp {
        val l = location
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
            add(ZonedDateTime.now().format(DateTimeFormatter.ofPattern("$pattern 'GMT'xxx", Locale.ENGLISH)))
            weather?.takeIf { prefs.getBoolean("weather", true) }?.let {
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
            prefs.getString("label", context.getString(R.string.app_name)).orEmpty().trim(),
            title.ifEmpty { if (l == null) "Finding location…" else "" }, lines, map, credit, logo,
            prefs.getString("style", "dark")!!, prefs.getString("position", "bottom") == "top",
        )
    }

    companion object {
        private const val TAG = "GeoStamp"
        private const val MANUAL = "manual"
        private const val MAP_PX = 512
        private val TILES = mapOf(
            "street" to ("https://tile.openstreetmap.org/{z}/{x}/{y}.png" to "© OpenStreetMap"),
            "satellite" to ("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}" to "© Esri, Maxar"),
            "terrain" to ("https://a.tile.opentopomap.org/{z}/{x}/{y}.png" to "© OpenStreetMap, OpenTopoMap"),
        )

        fun logoFile(context: Context) = File(context.filesDir, "logo.png")
    }
}
