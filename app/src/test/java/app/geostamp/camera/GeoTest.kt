package app.geostamp.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeoTest {
    @Test fun dmsCarriesRoundingAndPicksHemisphere() {
        assertEquals("29°00'00.0\"N  0°30'00.0\"W", Geo.dms(28.99999999, -0.5))
    }

    @Test fun headingWraps() {
        assertEquals("0° N", Geo.heading(359.7f))
        assertEquals("270° W", Geo.heading(-90f))
        assertEquals("23° NE", Geo.heading(23f))
    }

    @Test fun flagNeedsTwoLetterCode() {
        assertEquals("\uD83C\uDDEE\uD83C\uDDF3", Geo.flag("IN"))
        assertEquals("", Geo.flag(null))
        assertEquals("", Geo.flag("IND"))
    }

    @Test fun typedValuesMustMakeSense() {
        assertEquals(java.time.LocalDateTime.of(2026, 2, 3, 4, 5), Geo.time(" 3/2/2026 4:05 "))
        assertNull(Geo.time("30/2/2026 10:00"))
        assertNull(Geo.time("tomorrow"))
        assertEquals(1580.5, Geo.altitude("1580.5")!!, 0.0)
        assertNull(Geo.altitude("NaN"))
        assertNull(Geo.altitude("99999"))
        assertEquals(-34.5, Geo.latitude(" -34.5 ")!!, 0.0)
        assertNull(Geo.latitude("95"))
        assertNull(Geo.latitude(""))
        assertEquals(151.0, Geo.longitude("151")!!, 0.0)
        assertNull(Geo.longitude("181"))
    }

    @Test fun tileMatchesKnownSlippyMapTile() {
        // Reference values from the OSM wiki formula for zoom 10.
        val (x, y) = Geo.worldPixel(51.5074, -0.1278, 10)
        assertEquals(511 to 340, Geo.tile(x) to Geo.tile(y))
    }
}
