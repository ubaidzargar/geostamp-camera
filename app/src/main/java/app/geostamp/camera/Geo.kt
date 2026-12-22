package app.geostamp.camera

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.tan

/** Pure location maths, kept free of Android types so it runs in plain unit tests. */
object Geo {
    private val COMPASS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    fun decimal(lat: Double, lon: Double) = String.format(Locale.US, "Lat %.6f°  Long %.6f°", lat, lon)

    fun dms(lat: Double, lon: Double) =
        "${dms(lat, if (lat < 0) "S" else "N")}  ${dms(lon, if (lon < 0) "W" else "E")}"

    private fun dms(value: Double, hemisphere: String): String {
        // Round once in tenths of a second so 59.96" carries over instead of printing 60.0".
        val tenths = (abs(value) * 36000).roundToLong()
        return String.format(
            Locale.US, "%d°%02d'%02d.%d\"%s",
            tenths / 36000, tenths / 600 % 60, tenths / 10 % 60, tenths % 10, hemisphere,
        )
    }

    fun heading(degrees: Float): String {
        val whole = Math.floorMod(Math.round(degrees), 360)
        return "$whole° ${COMPASS[(whole + 22) / 45 % 8]}"
    }

    /** Flag emoji for a two-letter country code, built from the two matching regional letters. */
    fun flag(countryCode: String?): String =
        if (countryCode == null || !countryCode.matches(Regex("[A-Z]{2}"))) ""
        else countryCode.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")

    /** Parses "lat, lon"; null when the text is something else or out of range. */
    fun parse(text: String): Pair<Double, Double>? {
        val parts = text.split(',', ' ').filter { it.isNotBlank() }.map { it.toDoubleOrNull() ?: return null }
        if (parts.size != 2) return null
        return (parts[0] to parts[1]).takeIf { it.first in -90.0..90.0 && it.second in -180.0..180.0 }
    }

    /** Web Mercator position in pixels on the whole world map made of 256 px tiles. */
    fun worldPixel(lat: Double, lon: Double, zoom: Int): Pair<Double, Double> {
        val size = 256.0 * (1 shl zoom)
        val y = (1 - asinh(tan(Math.toRadians(lat.coerceIn(-85.05, 85.05)))) / PI) / 2 * size
        return (lon + 180) / 360 * size to y
    }

    fun tile(pixel: Double) = floor(pixel / 256).toInt()
}
