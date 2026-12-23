package app.geostamp.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import kotlin.math.roundToInt

/** The hand controls of the Pro mode: a row of names, and one slider for the chosen name. Far left is always Auto. */
class ProPanel(private val row: LinearLayout, private val bar: SeekBar, private val changed: (Values?) -> Unit) {
    /** Null is Auto. [time] in nanoseconds, [focus] in dioptres (0 is far away), [white] a CONTROL_AWB_MODE. */
    data class Values(val iso: Int?, val time: Long?, val focus: Float?, val white: Int?)

    private class Knob(val name: Int, val steps: List<Pair<String, Number>>) { var at = 0 }

    private var knobs = emptyList<Knob>()
    private var chosen = 0

    init {
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, byUser: Boolean) {
                if (!byUser) return
                knobs.getOrNull(chosen)?.at = value
                show()
                changed(Values(value(R.string.pro_iso)?.toInt(), value(R.string.pro_speed)?.toLong(), value(R.string.pro_focus)?.toFloat(), value(R.string.pro_white)?.toInt()))
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    private fun value(name: Int): Number? = knobs.find { it.name == name }?.let { it.steps.getOrNull(it.at - 1)?.second }

    /** Everything back to Auto. */
    fun reset() {
        if (knobs.any { it.at > 0 }) changed(null)
        knobs = emptyList()
        chosen = 0
    }

    /** Offers what this lens can really do. */
    @OptIn(ExperimentalCamera2Interop::class)
    fun fill(info: CameraInfo) {
        if (knobs.isNotEmpty()) return show()
        val lens = Camera2CameraInfo.from(info)
        val abilities = lens.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        val byHand = abilities?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
        val isos = lens.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE).takeIf { byHand }
        val times = lens.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE).takeIf { byHand }
        val nearest = lens.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val whites = lens.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: IntArray(0)
        knobs = listOf(
            Knob(R.string.pro_iso, ISOS.filter { isos?.contains(it) == true }.map { "$it" to it }),
            Knob(R.string.pro_speed, SPEEDS.map { (if (it < 0) "${-it}s" else "1/$it") to (if (it < 0) -it * 1_000_000_000L else 1_000_000_000L / it) }
                .filter { times?.contains(it.second) == true }),
            Knob(R.string.pro_focus, if (nearest <= 0f) emptyList() else (0..20).map { i ->
                val dioptres = nearest * i * i / 400f // finer steps for far things
                (if (i == 0) "∞" else if (dioptres < 1) "%.1fm".format(1 / dioptres) else "${(100 / dioptres).roundToInt()}cm") to dioptres
            }),
            Knob(R.string.pro_white, WHITES.filter { it.second in whites }),
        ).filter { it.steps.isNotEmpty() }
        show()
    }

    private fun show() {
        row.removeAllViews()
        val context = row.context
        knobs.forEachIndexed { i, knob ->
            val now = if (knob.at == 0) context.getString(R.string.pro_auto) else knob.steps[knob.at - 1].first
            row.addView(TextView(context).apply {
                text = context.getString(knob.name) + "\n" + now
                textSize = 12f
                gravity = Gravity.CENTER
                isSelected = i == chosen
                setTextColor(if (i == chosen) 0xFF2BE0AE.toInt() else 0xFFFFFFFF.toInt())
                setOnClickListener { chosen = i; show() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
        val knob = knobs.getOrNull(chosen) ?: return
        bar.max = knob.steps.size
        bar.progress = knob.at
        bar.contentDescription = context.getString(knob.name)
    }

    private companion object {
        val ISOS = listOf(50, 100, 200, 400, 800, 1600, 3200, 6400)
        /** Parts of a second; below zero whole seconds. */
        val SPEEDS = listOf(4000, 2000, 1000, 500, 250, 125, 60, 30, 15, 8, 4, 2, -1)
        val WHITES = listOf(
            "Bulb" to CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT, "Tube" to CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT,
            "Sun" to CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT, "Cloud" to CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
            "Shade" to CameraMetadata.CONTROL_AWB_MODE_SHADE,
        )
    }
}
