package app.geostamp.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PicturesTest {
    @Test
    fun turnsAPhotoOnlyOnce() {
        assertEquals(270, Pictures.turn(270, 270, 4000, 3000)) // selfie, as most phones hand it over
        assertEquals(0, Pictures.turn(270, 0, 3000, 4000)) // selfie the phone already turned
        assertEquals(0, Pictures.turn(270, 270, 3000, 4000)) // the same, on a phone that does not say so
        assertEquals(0, Pictures.turn(180, 0, 4000, 3000)) // already turned, in landscape
        assertEquals(180, Pictures.turn(180, 180, 4000, 3000))
        assertEquals(90, Pictures.turn(90, 0, 4000, 3000)) // what CameraX says is out of date
        assertEquals(90, Pictures.turn(null, 90, 4000, 3000))
    }

    @Test
    fun knowsHowThePhoneIsHeld() = assertEquals(listOf(0, 3, 2, 1, 0), listOf(10, 90, 180, 270, 350).map(Pictures::held))

    @Test
    fun brighterShotIsNotMovement() {
        val random = Random(1)
        val lead = ByteArray(300 * 200 * 3) { random.nextInt(10, 200).toByte() }
        // A lighter shot whose colours also mix a little, as cameras do.
        val shot = ByteArray(lead.size) {
            val at = it / 3 * 3
            val grey = (0..2).sumOf { c -> lead[at + c].toInt() and 255 } / 3
            (((lead[it].toInt() and 255) * 0.9 + grey * 0.3)).toInt().coerceAtMost(255).toByte()
        }
        assertTrue(Pictures.farOff(lead, shot).max() < 10)

        // Something black came into the picture.
        for (point in 1000 until 1200) for (c in 0..2) { lead[point * 3 + c] = 150.toByte(); shot[point * 3 + c] = 0 }
        val far = Pictures.farOff(lead, shot)
        assertTrue((1000 until 1200).all { far[it] > 60 })
        assertTrue(far.filterIndexed { i, _ -> i !in 1000 until 1200 }.average() < 10)
    }
}
