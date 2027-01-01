package app.geostamp.camera

import app.geostamp.camera.People.Face
import org.junit.Assert.assertEquals
import org.junit.Test

class PeopleTest {
    @Test fun numbersGoRowByRowFromLeftToRight() {
        val back = listOf(Face(100f, 210f, 30f), Face(300f, 190f, 30f), Face(500f, 200f, 30f))
        val front = listOf(Face(200f, 420f, 30f), Face(400f, 400f, 30f))
        assertEquals(back + front, People.inOrder((back + front).shuffled(java.util.Random(1))))
        assertEquals(emptyList<Face>(), People.inOrder(emptyList()))
    }

    @Test fun knowsWhichFacesTheStampWouldCover() {
        val faces = listOf(Face(100f, 100f, 20f), Face(300f, 700f, 20f))
        assertEquals(0, People.covered(faces, 0f, 200f, 400f, 600f))
        assertEquals(1, People.covered(faces, 0f, 720f, 400f, 900f)) // only the chin
        assertEquals(0, People.covered(faces, 0f, 600f, 200f, 900f)) // beside the face
    }

    @Test fun numbersStayWhilePanningButGhostsNeverShow() {
        val a = Face(100f, 100f, 20f)
        val b = Face(300f, 100f, 20f)
        val tracker = People.Tracker()
        assertEquals(listOf(a), tracker.update(listOf(a, b.copy(score = 0.5f)))) // a doubtful one has to come twice
        assertEquals(listOf(a, b), tracker.update(listOf(a, b, Face(700f, 700f, 20f, 0.5f)))) // a ghost, seen only once
        // The camera moves 30 to the side and b is lost in the blur: b moves along.
        assertEquals(listOf(130f, 330f), tracker.update(listOf(a.copy(x = 130f))).map { it.x })
        assertEquals(2, tracker.update(listOf(a.copy(x = 130f))).size)
        assertEquals(1, tracker.update(listOf(a.copy(x = 130f))).size) // b is really gone
    }
}
