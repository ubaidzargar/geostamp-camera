package app.geostamp.camera

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom) // top includes the title bar
            insets
        }
        findViewById<TextView>(R.id.version).text = getString(R.string.version, BuildConfig.VERSION_NAME)
        for ((button, address) in listOf(
            R.id.author to R.string.linkedin, R.id.linkedin to R.string.snowstag_linkedin,
            R.id.website to R.string.website, R.id.snowstag to R.string.website,
            R.id.github to R.string.github, R.id.unpiece to R.string.unpiece_site,
            R.id.unpiece_instagram to R.string.unpiece_instagram, R.id.unpiece_linkedin to R.string.unpiece_linkedin,
        )) findViewById<View>(button).setOnClickListener { open(address) }
    }

    private fun open(address: Int) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://${getString(address)}")))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, address, Toast.LENGTH_LONG).show()
        }
    }
}
