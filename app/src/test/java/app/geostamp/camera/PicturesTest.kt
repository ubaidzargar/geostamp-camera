package app.geostamp.camera

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PicturesTest {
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
