package app.geostamp.camera

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.location.Address
import android.location.Geocoder
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.text.InputType
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.max

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = findViewById<android.view.View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom) // top includes the title bar
            insets
        }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(android.R.id.content, if (intent.getBooleanExtra(MANUAL, false)) ManualScreen() else Screen()).commit()
        }
    }

    companion object {
        const val MANUAL = "manual"
    }

    class Screen : PreferenceFragmentCompat() {
        private val pick = registerForActivityResult(PickVisualMedia()) { uri -> uri?.let(::saveLogo) }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.settings, rootKey)
            val logo = findPreference<Preference>("logo")!!
            findPreference<Preference>("manual_details")!!.setOnPreferenceClickListener {
                parentFragmentManager.beginTransaction().replace(android.R.id.content, ManualScreen()).addToBackStack(null).commit()
                true
            }
            showLogoState()
            findPreference<Preference>("about")!!.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), AboutActivity::class.java))
                true
            }
            logo.setOnPreferenceClickListener {
                if (!StampSource.logoFile(requireContext()).delete()) {
                    pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                }
                showLogoState()
                true
            }
        }

        override fun onResume() {
            super.onResume()
            requireActivity().setTitle(R.string.settings)
        }

        private fun showLogoState() {
            val set = StampSource.logoFile(requireContext()).exists()
            findPreference<Preference>("logo")!!.summary = if (set) "Logo added. Tap to remove." else "None. Tap to choose a picture."
        }

        private fun saveLogo(uri: Uri) {
            try {
                val bitmap = if (Build.VERSION.SDK_INT >= 28) decode(uri) else decodeOld(uri)
                StampSource.logoFile(requireContext()).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } catch (e: java.io.IOException) {
                Toast.makeText(requireContext(), getString(R.string.save_failed, e.message), Toast.LENGTH_LONG).show()
            }
            showLogoState()
        }

        @RequiresApi(28)
        private fun decode(uri: Uri): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(requireContext().contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = 512f / max(info.size.width, info.size.height)
            if (scale < 1) decoder.setTargetSize(
                max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()),
            )
        }

        private fun decodeOld(uri: Uri): Bitmap {
            fun read(options: BitmapFactory.Options) =
                requireContext().contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            read(options)
            options.inSampleSize = max(1, max(options.outWidth, options.outHeight) / 512) // rounded down to 1, 2, 4...: never below 512
            options.inJustDecodeBounds = false
            return read(options) ?: throw java.io.IOException("not a picture")
        }
    }

    @Suppress("DEPRECATION") // the newer Geocoder calls need Android 13
    class ManualScreen : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.manual, rootKey)
            findPreference<EditTextPreference>("details")!!.setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            findPreference<EditTextPreference>("contact")!!.setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_PHONE }
            for (key in listOf("lat", "lon", "own_altitude")) findPreference<EditTextPreference>(key)!!.setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            }
            check("lat", ::followPosition) { Geo.latitude(it) != null }
            check("lon", ::followPosition) { Geo.longitude(it) != null }
            findPreference<Preference>("fetch")!!.setOnPreferenceClickListener { fetchLocation(); true }
            findPreference<Preference>("search")!!.setOnPreferenceChangeListener { _, name -> search((name as String).trim()); false }
            check("own_date") { Geo.time(it) != null }
            check("own_altitude") { Geo.altitude(it) != null }
        }

        override fun onResume() {
            super.onResume()
            requireActivity().setTitle(R.string.manual_details)
        }

        private fun fetchLocation() {
            val context = requireContext()
            val manager = context.getSystemService(LocationManager::class.java)
            val provider = listOf(StampSource.FUSED, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .firstOrNull { it in manager.allProviders && manager.isProviderEnabled(it) } ?: return say(R.string.no_location)
            say(R.string.getting_location)
            try {
                LocationManagerCompat.getCurrentLocation(manager, provider, null as CancellationSignal?, ContextCompat.getMainExecutor(context)) { found ->
                    if (found == null) say(R.string.no_location)
                    else lookUp(found.latitude, found.longitude, if (found.hasAltitude()) found.altitude else null)
                }
            } catch (e: SecurityException) {
                say(R.string.no_location)
            }
        }

        /** Shows the position at once and adds the address when the geocoder answers. */
        private fun lookUp(lat: Double, lon: Double, altitude: Double?) {
            fill(lat, lon, altitude, null)
            geocode({ it.getFromLocation(lat, lon, 1) }) { address -> fill(lat, lon, altitude, address) }
        }

        private fun search(name: String) {
            if (name.isEmpty()) return
            geocode({ it.getFromLocationName(name, 1) }) { address ->
                if (address == null) say(R.string.no_place) else fill(address.latitude, address.longitude, null, address)
            }
        }

        private fun geocode(ask: (Geocoder) -> List<Address>?, done: (Address?) -> Unit) {
            val geocoder = Geocoder(requireContext().applicationContext)
            val main = ContextCompat.getMainExecutor(requireContext())
            thread {
                val address = runCatching { ask(geocoder)?.firstOrNull() }.getOrNull()
                main.execute { done(address) }
            }
        }

        /** After a typed latitude or longitude: brings place and address in line with the new position. */
        private fun followPosition() {
            if (!isAdded) return
            val lat = Geo.latitude(value("lat")) ?: return
            val lon = Geo.longitude(value("lon")) ?: return
            geocode({ it.getFromLocation(lat, lon, 1) }) { address -> if (isAdded) describe(null, address, false) }
        }

        private fun fill(lat: Double, lon: Double, altitude: Double?, address: Address?) {
            if (!isAdded) return // the page was closed while we were waiting
            put("lat", String.format(Locale.US, "%.6f", lat))
            put("lon", String.format(Locale.US, "%.6f", lon))
            describe(altitude, address, true)
        }

        /** Fills altitude, place and address; without [replace] it leaves what the user wrote alone. */
        private fun describe(altitude: Double?, address: Address?, replace: Boolean) {
            val prefs = preferenceManager.sharedPreferences!!
            for ((key, found) in listOf(
                "own_altitude" to altitude?.let { String.format(Locale.US, "%.0f", it) }.orEmpty(),
                "place" to listOfNotNull(address?.locality ?: address?.subAdminArea, address?.adminArea, address?.countryName).distinct().joinToString(", "),
                "own_address" to address?.getAddressLine(0).orEmpty(),
            )) {
                val now = value(key)
                if (!replace && now.isNotEmpty() && now != prefs.getString("filled_$key", "")) continue
                put(key, found)
                prefs.edit().putString("filled_$key", found).apply()
            }
        }

        private fun value(key: String) = findPreference<EditTextPreference>(key)!!.text.orEmpty()

        private fun put(key: String, value: String) { findPreference<EditTextPreference>(key)!!.text = value }

        private fun say(message: Int) {
            if (isAdded) Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
        }

        /** Keeps the old value and says so when the new one makes no sense; empty always means automatic. */
        private fun check(key: String, saved: () -> Unit = {}, valid: (String) -> Boolean) {
            findPreference<Preference>(key)!!.setOnPreferenceChangeListener { _, new ->
                val text = (new as String).trim()
                (text.isEmpty() || valid(text)).also { ok ->
                    if (ok) listView.post(saved) else say(R.string.bad_value)
                }
            }
        }
    }
}
