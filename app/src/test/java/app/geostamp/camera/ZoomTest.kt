package app.geostamp.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomTest {
    @Test fun offersOnlyWhatTheLensCanDo() {
        assertEquals(listOf(0.6f, 1f, 2f, 5f), Zoom.steps(0.6f, 8f, null))
        assertEquals(listOf(1f, 2f), Zoom.steps(1f, 4f, null))
    }

    @Test fun separateWideLensComesFirst() = assertEquals(listOf(0.5f, 1f, 2f, 5f, 10f), Zoom.steps(1f, 10f, 0.5f))

    @Test fun labels() = assertEquals(listOf("0.6×", "1×", "2.5×"), listOf(0.6f, 1f, 2.5f).map(Zoom::label))

    @Test fun findsTheButtonInUse() {
        val steps = listOf(0.6f, 1f, 2f)
        assertEquals(listOf(0, 1, 1, 2), listOf(0.6f, 0.98f, 1.7f, 7f).map { Zoom.current(steps, it) })
    }
}
