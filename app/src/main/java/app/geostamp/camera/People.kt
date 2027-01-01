package app.geostamp.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Finds the people in a photo on the phone itself (YuNet model, run by OpenCV) and writes a number above each head. */
object People {
    /** Point between the eyes and the usual distance between eyes for a face this wide, in photo pixels. */
    data class Face(val x: Float, val y: Float, val eyes: Float, val score: Float = 1f)

    /** From this score on it is a face. Below it can also be a hand, a sign or a knot in the wood. */
    private const val SURE = 0.8f
    private const val CLOSE = 320.0
    /** How much is seen around a doubtful face, in distances between the eyes. Flowers on a curtain look like a face at one of these, not at both. */
    private val CLOSER = listOf(8.0, 14.0)

    /** Longest side the picture gets before looking: big finds small faces, small finds blurred, dark and very big ones. */
    val LIVE = listOf(1000)
    /** Much quicker: keeps the live numbers on moving faces. Small faces it misses move along until the next [LIVE] look. */
    val QUICK = listOf(640)
    val PHOTO = listOf(1600, 1000, 640)

    /** One for each picture size: changing the size of a detector costs more than the look itself. */
    private val detectors = mutableMapOf<Size, FaceDetectorYN>()

    @Synchronized // live view and photo share the one detector
    fun find(context: Context, picture: Bitmap, sides: List<Int>): List<Face> {
        check(OpenCVLoader.initLocal()) { "OpenCV did not load" }
        fun look(part: Mat, found: Mat): List<Face> {
            if (detectors.size > 8) detectors.clear() // other shapes of photo and screen
            return look(detectors.getOrPut(part.size()) { load(context, part.size()) }, part, found)
        }
        val color = Mat()
        val scaled = Mat()
        val found = Mat()
        val people = mutableListOf<Face>()
        try {
            Utils.bitmapToMat(picture, color)
            Imgproc.cvtColor(color, color, Imgproc.COLOR_RGBA2BGR)
            for (side in sides) {
                val zoom = side / max(picture.width, picture.height).toDouble()
                val size = Size((picture.width * zoom).toInt().toDouble(), (picture.height * zoom).toInt().toDouble())
                Imgproc.resize(color, scaled, size, 0.0, 0.0, if (zoom < 1) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
                for (face in look(scaled, found)) {
                    val person = Face((face.x / zoom).toFloat(), (face.y / zoom).toFloat(), (face.eyes / zoom).toFloat(), face.score)
                    val known = people.indexOfFirst { same(it, person) }
                    if (known < 0) people += person else if (person.score > people[known].score) people[known] = person
                }
            }
            people.removeAll { it.score < SURE && (sides == QUICK || !CLOSER.all { wide -> closeLook(color, it, wide, scaled) { part -> look(part, found) } }) }
        } finally {
            color.release()
            scaled.release()
            found.release()
        }
        return people
    }

    private fun look(detector: FaceDetectorYN, picture: Mat, found: Mat): List<Face> {
        detector.detect(picture, found)
        return List(found.rows()) { row ->
            // x, y, width, height, then x and y of right eye, left eye, nose and mouth corners, then the score.
            val v = FloatArray(15).also { found.get(row, 0, it) }
            Face((v[4] + v[6]) / 2, (v[5] + v[7]) / 2, v[2] * 0.45f, v[14])
        }
    }

    /** Looks again at the place around a doubtful [face], enlarged, and once more in the mirror: a real face is still there. */
    private fun closeLook(picture: Mat, face: Face, wide: Double, part: Mat, look: (Mat) -> List<Face>): Boolean {
        val side = face.eyes * wide
        val zoom = CLOSE / side
        val middle = face.y + face.eyes * 0.3
        val map = Mat(2, 3, CvType.CV_64F)
        map.put(0, 0, zoom, 0.0, (side / 2 - face.x) * zoom, 0.0, zoom, (side / 2 - middle) * zoom)
        Imgproc.warpAffine(picture, part, map, Size(CLOSE, CLOSE), if (zoom < 1) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
        map.release()
        val eyes = (face.eyes * zoom).toFloat()
        val wanted = Face((CLOSE / 2).toFloat(), (CLOSE / 2).toFloat() - eyes * 0.3f, eyes)
        fun there() = look(part).any { abs(it.x - wanted.x) < eyes * 0.9f && abs(it.y - wanted.y) < eyes * 0.9f && it.eyes > eyes / 2 && it.eyes < eyes * 2 }
        if (!there()) return false
        Core.flip(part, part, 1)
        return there()
    }

    private fun same(a: Face, b: Face) = hypot(a.x - b.x, a.y - b.y) < max(a.eyes, b.eyes)

    private fun load(context: Context, size: Size): FaceDetectorYN {
        val model = context.assets.open("face_detection_yunet_2023mar.onnx").use { it.readBytes() }
        return FaceDetectorYN.create("onnx", MatOfByte(*model), MatOfByte(), size, 0.3f, 0.3f, 5000)
    }

    /** Back row first, left to right in each row. A face joins a row when it is less than about a head higher or lower. */
    fun inOrder(faces: List<Face>): List<Face> {
        val rows = mutableListOf<MutableList<Face>>()
        for (face in faces.sortedBy { it.y }) {
            val row = rows.lastOrNull()?.takeIf { abs(face.y - it.map(Face::y).average()) < face.eyes * 2 }
            if (row != null) row += face else rows += mutableListOf(face)
        }
        return rows.flatMap { row -> row.sortedBy { it.x } }
    }

    /** How many [faces] a box would cover, at least in part. A face reaches about this far around the point between the eyes. */
    fun covered(faces: List<Face>, left: Float, top: Float, right: Float, bottom: Float) = faces.count {
        it.x + it.eyes * 1.1f > left && it.x - it.eyes * 1.1f < right && it.y + it.eyes * 1.8f > top && it.y - it.eyes * 1.2f < bottom
    }

    /** Steadies the live numbers: a doubtful face shows once seen twice, and every face stays through two missed or blurred pictures while panning. */
    class Tracker {
        private class Track(var face: Face, var seen: Int = 1, var missed: Int = 0)

        private var tracks = listOf<Track>()

        fun update(found: List<Face>): List<Face> {
            val free = found.toMutableList()
            val moves = mutableListOf<Pair<Float, Float>>()
            for (track in tracks) {
                val old = track.face
                val match = free.minByOrNull { hypot(it.x - old.x, it.y - old.y) }?.takeIf { hypot(it.x - old.x, it.y - old.y) < old.eyes * 2.5f }
                if (match == null) { track.missed++; continue }
                free -= match
                moves += match.x - old.x to match.y - old.y
                track.face = match
                track.seen++
                track.missed = 0
            }
            // Faces lost in the blur move along with the ones we still see.
            val dx = moves.map { it.first }.sorted().getOrElse(moves.size / 2) { 0f }
            val dy = moves.map { it.second }.sorted().getOrElse(moves.size / 2) { 0f }
            for (track in tracks) if (track.missed > 0) track.face = track.face.copy(x = track.face.x + dx, y = track.face.y + dy)
            tracks = tracks.filter { it.missed <= if (it.seen > 1) 2 else 1 } + free.map { Track(it) }
            return tracks.filter { it.seen > 1 || it.face.score >= SURE }.map { it.face }
        }
    }

    fun drawNumbers(canvas: Canvas, faces: List<Face>) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0B6E4F.toInt() }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        inOrder(faces).forEachIndexed { i, face ->
            val radius = max(face.eyes * 0.6f, min(canvas.width, canvas.height) * 0.0075f)
            var x = face.x.coerceIn(radius, canvas.width - radius)
            val y = (face.y - face.eyes * 1.5f - radius).coerceAtLeast(radius * 1.1f)
            if (y + radius > face.y - face.eyes * 0.6f) { // no room above the head: beside it, not on the eyes
                val aside = face.eyes * 1.5f + radius
                x = if (face.x + aside + radius < canvas.width) face.x + aside else (face.x - aside).coerceAtLeast(radius)
            }
            canvas.drawCircle(x, y, radius, fill)
            canvas.drawCircle(x, y, radius, edge.apply { strokeWidth = radius * 0.12f })
            text.textSize = radius * if (i < 99) 1.2f else 0.9f
            canvas.drawText("${i + 1}", x, y - (text.ascent() + text.descent()) / 2, text)
        }
    }
}
