package app.geostamp.camera

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import kotlin.math.max

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = findViewById<android.view.View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(0, 0, 0, bars.bottom)
            insets
        }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(android.R.id.content, Screen()).commit()
        }
    }

    class Screen : PreferenceFragmentCompat() {
        private val pick = registerForActivityResult(PickVisualMedia()) { uri -> uri?.let(::saveLogo) }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.settings, rootKey)
            val logo = findPreference<Preference>("logo")!!
            findPreference<EditTextPreference>("details")!!.setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            findPreference<EditTextPreference>("contact")!!.setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_PHONE }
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

        private fun showLogoState() {
            val set = StampSource.logoFile(requireContext()).exists()
            findPreference<Preference>("logo")!!.summary = if (set) "Logo added. Tap to remove." else "None. Tap to choose a picture."
        }

        private fun saveLogo(uri: Uri) {
            try {
                val source = ImageDecoder.createSource(requireContext().contentResolver, uri)
                val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val scale = 512f / max(info.size.width, info.size.height)
                    if (scale < 1) decoder.setTargetSize(
                        max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()),
                    )
                }
                StampSource.logoFile(requireContext()).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } catch (e: java.io.IOException) {
                Toast.makeText(requireContext(), getString(R.string.save_failed, e.message), Toast.LENGTH_LONG).show()
            }
            showLogoState()
        }
    }
}
