package app.geostamp.camera

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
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

    private val TYPED_TIME = DateTimeFormatter.ofPattern("d/M/uuuu H:m").withResolverStyle(ResolverStyle.STRICT)

    /** Parses a typed "22/12/2026 16:05"; null when it is not a real date and time. */
    fun time(text: String): LocalDateTime? = runCatching { LocalDateTime.parse(text.trim(), TYPED_TIME) }.getOrNull()

    fun altitude(text: String): Double? = text.trim().toDoubleOrNull()?.takeIf { it in -500.0..20000.0 }

    fun latitude(text: String): Double? = text.trim().toDoubleOrNull()?.takeIf { it in -90.0..90.0 }

    fun longitude(text: String): Double? = text.trim().toDoubleOrNull()?.takeIf { it in -180.0..180.0 }

    /** Web Mercator position in pixels on the whole world map made of 256 px tiles. */
    fun worldPixel(lat: Double, lon: Double, zoom: Int): Pair<Double, Double> {
        val size = 256.0 * (1 shl zoom)
        val y = (1 - asinh(tan(Math.toRadians(lat.coerceIn(-85.05, 85.05)))) / PI) / 2 * size
        return (lon + 180) / 360 * size to y
    }

    fun tile(pixel: Double) = floor(pixel / 256).toInt()
}
