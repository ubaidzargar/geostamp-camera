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

    @Test fun parseAcceptsCoordinatesOnly() {
        assertEquals(34.08 to 74.79, Geo.parse("34.08, 74.79"))
        assertEquals(-34.0 to 151.0, Geo.parse("-34 151"))
        assertNull(Geo.parse("95, 10"))
        assertNull(Geo.parse("Srinagar, India"))
        assertNull(Geo.parse(""))
    }

    @Test fun tileMatchesKnownSlippyMapTile() {
        // Reference values from the OSM wiki formula for zoom 10.
        val (x, y) = Geo.worldPixel(51.5074, -0.1278, 10)
        assertEquals(511 to 340, Geo.tile(x) to Geo.tile(y))
    }
}
