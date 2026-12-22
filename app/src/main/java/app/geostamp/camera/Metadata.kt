package app.geostamp.camera

/** Turns the stamp text into the two forms photo readers understand. */
object Metadata {
    /** EXIF text fields hold plain ASCII only, so other scripts are left to [xmp]. */
    fun exif(text: String) = text.replace("°", " deg").replace("±", "+/-").replace("…", "...")
        .filter { it == '\n' || it in ' '..'~' }
        .lines().joinToString("\n") { it.trim() }.trim()

    /** XMP description with every language kept: non-ASCII letters are written as XML number codes. */
    fun xmp(text: String): String {
        val safe = buildString {
            var i = 0
            while (i < text.length) {
                val c = text.codePointAt(i)
                i += Character.charCount(c)
                when {
                    c == '\n'.code -> append("&#10;")
                    c < 32 -> Unit
                    c > 126 || c.toChar() in "<>&\"'" -> append("&#$c;")
                    else -> append(c.toChar())
                }
            }
        }
        return """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""" +
            """<rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:description><rdf:Alt>""" +
            """<rdf:li xml:lang="x-default">$safe</rdf:li></rdf:Alt></dc:description></rdf:Description></rdf:RDF></x:xmpmeta>"""
    }
}
