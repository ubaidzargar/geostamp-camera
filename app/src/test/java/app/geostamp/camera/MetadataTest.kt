package app.geostamp.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class MetadataTest {
    private val text = "Site <A> & \"B\"\nName: یاسر 🇮🇳\nLat 1.5°  ±3 m"

    @Test fun xmpGivesBackExactlyWhatWasTyped() {
        val xml = Metadata.xmp(text)
        assertTrue(xml.all { it in ' '..'~' })
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        assertEquals(text, doc.getElementsByTagName("rdf:li").item(0).textContent)
    }

    @Test fun exifIsPlainAscii() {
        assertEquals("Site <A> & \"B\"\nName:\nLat 1.5 deg  +/-3 m", Metadata.exif(text))
    }
}
