package app.geostamp.camera

import java.util.Locale
import kotlin.math.roundToInt

object Zoom {
    /** The zoom buttons this camera can do. [wide] is the ratio of a separate wide lens, if the phone has one. */
    fun steps(min: Float, max: Float, wide: Float?): List<Float> {
        val widest = if (min < 0.95f) min else wide
        return listOfNotNull(widest) + listOf(1f, 2f, 5f, 10f).filter { it in min..max }
    }

    fun label(ratio: Float): String {
        val tenths = (ratio * 10).roundToInt()
        return if (tenths % 10 == 0) "${tenths / 10}×" else String.format(Locale.US, "%.1f×", tenths / 10f)
    }

    /** Which button belongs to the zoom in use: the last one that is not above it. */
    fun current(steps: List<Float>, ratio: Float) = steps.indexOfLast { it <= ratio + 0.05f }.coerceAtLeast(0)
}
