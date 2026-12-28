package app.geostamp.camera

import android.graphics.Bitmap
import android.view.Surface
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Makes photos better on the phone itself, with OpenCV: several shots become one, dark rooms get lighter. All pictures are RGB, 8 bit. */
object Pictures {
    /** [lift]: how much dark parts are raised (0 is not at all), [most]: never brighter than this many times, [sharpen]: edge strength. */
    data class Look(val lift: Double, val most: Double, val sharpen: Double)

    val PLAIN = Look(1.0, 2.4, 0.25)
    val NIGHT = Look(1.3, 3.4, 0.45)
    val HDR = Look(0.6, 2.0, 0.35)

    /** Merging keeps every shot in memory, so very big ones are made this long at most. */
    private const val LONGEST = 4096
    private const val ROWS = 256 // work with decimals in strips, not on the whole photo: that needs far less memory

    /** The [Surface] rotation for a phone turned by [degrees], as the orientation sensor counts them. */
    fun held(degrees: Int) = when (degrees) {
        in 45 until 135 -> Surface.ROTATION_270
        in 135 until 225 -> Surface.ROTATION_180
        in 225 until 315 -> Surface.ROTATION_90
        else -> Surface.ROTATION_0
    }

    /**
     * How far a photo of [width] x [height] still has to be turned. Sensors are wide, so a tall photo was already turned by the phone,
     * as some do, often only with the front camera. [reported] is what CameraX says is left; alone it is not enough, it can be out of date after a change of mode.
     */
    fun turn(wanted: Int?, reported: Int, width: Int, height: Int) = when {
        wanted == null -> reported
        height > width || (reported == 0 && wanted == 180) -> 0
        else -> wanted
    }

    fun toMat(bitmap: Bitmap, crop: android.graphics.Rect): Mat {
        check(OpenCVLoader.initLocal()) { "OpenCV did not load" }
        val rgba = Mat()
        val rgb = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        val cut = rgba.submat(Rect(crop.left, crop.top, crop.width(), crop.height()))
        Imgproc.cvtColor(cut, rgb, Imgproc.COLOR_RGBA2RGB)
        cut.release()
        rgba.release()
        val zoom = LONGEST / max(rgb.cols(), rgb.rows()).toDouble()
        if (zoom < 1) Imgproc.resize(rgb, rgb, Size(), zoom, zoom, Imgproc.INTER_AREA)
        return rgb
    }

    fun toBitmap(rgb: Mat): Bitmap = Bitmap.createBitmap(rgb.cols(), rgb.rows(), Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(rgb, it) }

    fun finish(photo: Bitmap, look: Look) {
        check(OpenCVLoader.initLocal()) { "OpenCV did not load" }
        val rgba = Mat()
        val rgb = Mat()
        Utils.bitmapToMat(photo, rgba)
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        rgba.release()
        finish(rgb, look)
        Utils.matToBitmap(rgb, photo)
        rgb.release()
    }

    /** Raises the dark parts and leaves windows and lamps alone, takes out coloured specks, sharpens a little. Changes [img] itself. */
    fun finish(img: Mat, look: Look) {
        val planes = ArrayList<Mat>()
        Mat().let { Imgproc.cvtColor(img, it, Imgproc.COLOR_RGB2YCrCb); Core.split(it, planes); it.release() }
        val light = planes[0]
        val low = small(light)
        low.convertTo(low, CvType.CV_32F, 1 / 255.0)
        val dark = ((0.46 - Core.mean(low).`val`[0]) / 0.30).coerceIn(0.0, 1.0) * look.lift

        // Guided filter: how bright the surroundings of each point are, without bleeding over edges.
        val mean = box(low)
        val spread = low.mul(low).let { square -> box(square).also { Core.subtract(it, mean.mul(mean), it); square.release() } }
        val a = Mat()
        Mat().let { Core.add(spread, Scalar(0.004), it); Core.divide(spread, it, a); it.release() }
        val b = Mat().also { Core.subtract(mean, a.mul(mean), it) }
        val slope = box(a)
        val offset = box(b)
        listOf(low, mean, spread, a, b).forEach(Mat::release)

        for (i in 1..2) smoothColour(planes[i], dark > 0.15)
        if (dark > 0.3) Mat().let { Imgproc.bilateralFilter(light, it, 5, 6 + 10 * dark, 2.0); it.copyTo(light); it.release() }
        val soft = Mat().also { Imgproc.GaussianBlur(light, it, Size(), 1.3) }

        strips(img.rows()) { from, to ->
            val size = Size(img.cols().toDouble(), (to - from).toDouble())
            val y = Mat().also { light.rowRange(from, to).convertTo(it, CvType.CV_32F) }
            val base = stretch(slope, img, from, size)
            Core.multiply(base, y, base, 1 / 255.0)
            stretch(offset, img, from, size).let { Core.add(base, it, base); it.release() }
            Core.max(base, Scalar(0.02), base)
            Core.min(base, Scalar(1.0), base)
            // gain = 1 + (base^(lift-1) - 1) * (1 - base)^0.6
            val gain = Mat()
            Core.pow(base, -0.5 * dark, gain)
            Core.min(gain, Scalar(look.most), gain)
            Core.subtract(gain, Scalar(1.0), gain)
            Core.subtract(Mat.ones(size, CvType.CV_32F), base, base)
            Core.pow(base, 0.6, base)
            Core.multiply(gain, base, gain)

            val edges = Mat().also { soft.rowRange(from, to).convertTo(it, CvType.CV_32F) }
            Core.subtract(y, edges, edges)
            Core.max(edges, Scalar(-14.0), edges)
            Core.min(edges, Scalar(14.0), edges)
            Core.scaleAdd(edges, look.sharpen, y, y)
            Core.multiply(y, gain, edges)
            Core.add(y, edges, y)
            y.convertTo(light.rowRange(from, to), CvType.CV_8U)

            // Colour grows a bit less than light, or dark parts turn garish. c + (c - 128) * 0.75 * gain
            for (i in 1..2) {
                val part = planes[i].rowRange(from, to)
                part.convertTo(y, CvType.CV_32F, 1.0, -128.0)
                Core.multiply(y, gain, edges, 0.75)
                Core.add(y, edges, y)
                y.convertTo(part, CvType.CV_8U, 1.0, 128.0)
            }
            listOf(y, base, gain, edges).forEach(Mat::release)
        }
        Mat().let { Core.merge(planes, it); Imgproc.cvtColor(it, img, Imgproc.COLOR_YCrCb2RGB); it.release() }
        (planes + listOf(soft, slope, offset)).forEach(Mat::release)
    }

    private fun smoothColour(plane: Mat, strong: Boolean) {
        if (!strong) return
        val half = Mat()
        val calm = Mat()
        Imgproc.resize(plane, half, Size(plane.cols() / 2.0, plane.rows() / 2.0), 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.medianBlur(half, half, 5)
        Imgproc.bilateralFilter(half, calm, 7, 14.0, 5.0)
        Imgproc.resize(calm, plane, plane.size())
        half.release()
        calm.release()
    }

    /**
     * Lays the shots over each other. Night: the average, so the noise goes. HDR: from each shot the parts that are neither
     * black nor white. Where somebody moved, only the leading shot counts, so there are no ghosts. Frees [shots].
     */
    fun merge(shots: List<Mat>, hdr: Boolean): Mat {
        // At night the sharpest one leads: with a shaking hand that is often not the first.
        val lead = if (hdr) shots.first() else shots.maxBy(::sharpness)
        val calm = smallRgb(lead)
        val used = mutableListOf<Mat>()
        val weights = mutableListOf<Mat>()
        for (shot in shots) {
            val fitted = if (shot === lead) shot else align(lead, shot).also { shot.release() } ?: continue
            used += fitted
            weights += weight(calm, fitted, fitted === lead, hdr)
        }
        val total = weights.first().clone()
        weights.drop(1).forEach { Core.add(total, it, total) }
        weights.forEach { Core.divide(it, total, it) }

        val out = Mat(lead.size(), CvType.CV_8UC3)
        strips(out.rows()) { from, to ->
            val size = Size(out.cols().toDouble(), (to - from).toDouble())
            val sum = Mat.zeros(size, CvType.CV_32FC3)
            for ((shot, weight) in used zip weights) {
                val part = Mat().also { shot.rowRange(from, to).convertTo(it, CvType.CV_32F) }
                val share = stretch(weight, out, from, size)
                Imgproc.cvtColor(share, share, Imgproc.COLOR_GRAY2RGB)
                Core.multiply(part, share, part)
                Core.add(sum, part, sum)
                part.release()
                share.release()
            }
            sum.convertTo(out.rowRange(from, to), CvType.CV_8U)
            sum.release()
        }
        (used + weights + listOf(calm, total)).forEach(Mat::release)
        if (hdr) brightenWhites(out)
        return out
    }

    /** Mixing shots leaves white a bit grey; puts it back. */
    private fun brightenWhites(img: Mat) {
        val low = small(img)
        val values = bytes(low).map { it.toInt() and 255 }.sorted()
        low.release()
        val white = values[(values.size * 0.995).toInt().coerceAtMost(values.size - 1)]
        val gain = (245.0 / max(white, 1)).coerceIn(1.0, 1.2)
        if (gain > 1.01) img.convertTo(img, -1, gain)
    }

    private fun sharpness(img: Mat): Double {
        val low = Mat()
        val edges = Mat()
        val spread = MatOfDouble()
        Imgproc.resize(img, low, Size(), 0.25, 0.25, Imgproc.INTER_AREA)
        Imgproc.cvtColor(low, low, Imgproc.COLOR_RGB2GRAY)
        Imgproc.Laplacian(low, edges, CvType.CV_32F)
        Core.meanStdDev(edges, MatOfDouble(), spread)
        low.release()
        edges.release()
        return spread.toArray()[0]
    }

    /** [shot] moved and turned to lie on [lead]; null when they do not fit together. */
    private fun align(lead: Mat, shot: Mat): Mat? {
        val k = 4
        fun view(m: Mat) = Mat().also {
            Imgproc.resize(m, it, Size((m.cols() / k).toDouble(), (m.rows() / k).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.cvtColor(it, it, Imgproc.COLOR_RGB2GRAY)
            Imgproc.equalizeHist(it, it) // shots of different brightness look alike
        }
        if (lead.size() != shot.size()) return null
        val a = view(lead)
        val b = view(shot)
        try {
            val corners = MatOfPoint()
            Imgproc.goodFeaturesToTrack(a, corners, 400, 0.01, 12.0)
            if (corners.rows() < 12) return null
            val here = MatOfPoint2f(*corners.toArray())
            val there = MatOfPoint2f()
            val found = MatOfByte()
            Video.calcOpticalFlowPyrLK(a, b, here, there, found, MatOfFloat(), Size(31.0, 31.0), 4)
            val ok = found.toArray()
            val from = here.toArray().filterIndexed { i, _ -> ok[i].toInt() == 1 }
            val to = there.toArray().filterIndexed { i, _ -> ok[i].toInt() == 1 }
            if (from.size < 12) return null
            val fits = Mat()
            val move = Calib3d.estimateAffinePartial2D(MatOfPoint2f(*from.toTypedArray()), MatOfPoint2f(*to.toTypedArray()), fits, Calib3d.RANSAC, 1.5)
            if (move.empty() || Core.countNonZero(fits) < 10) return null
            // From the small view back to the full size.
            for (row in 0..1) {
                val turn = move.get(row, 0)[0] + move.get(row, 1)[0]
                move.put(row, 2, move.get(row, 2)[0] * k + (k - 1) / 2.0 * (1 - turn))
            }
            return Mat().also { Imgproc.warpAffine(shot, it, move, shot.size(), Imgproc.INTER_LINEAR or Imgproc.WARP_INVERSE_MAP, Core.BORDER_REFLECT) }
        } finally {
            a.release()
            b.release()
        }
    }

    /** How much each part of [shot] counts, as a small picture. */
    private fun weight(lead: Mat, shot: Mat, isLead: Boolean, hdr: Boolean): Mat {
        val low = smallRgb(shot)
        val mine = bytes(low)
        val its = bytes(lead)
        val far = farOff(its, mine)
        val grey = Mat().also { Imgproc.cvtColor(low, it, Imgproc.COLOR_RGB2GRAY) }
        val bright = bytes(grey)
        grey.release()
        val off = Mat(low.size(), CvType.CV_32F)
        off.put(0, 0, far)
        Imgproc.blur(off, off, Size(5.0, 5.0))
        val same = FloatArray(far.size).also { off.get(0, 0, it) }
        val limit = if (hdr) 40 else 26
        val soft = if (hdr) 20f else 12f
        off.put(0, 0, FloatArray(far.size) { if (isLead) 1f else ((limit - same[it]) / soft).coerceIn(0f, 1f) })
        val hole = if (hdr) 9.0 else 5.0
        Imgproc.erode(off, off, Mat.ones(Size(hole, hole), CvType.CV_8U))
        val still = FloatArray(far.size).also { off.get(0, 0, it) }
        off.put(0, 0, FloatArray(far.size) {
            val good = if (hdr) exp(-((bright[it].toInt() and 255) / 255.0 - 0.5).pow(2) / 0.08).toFloat() + 1e-3f else 1f
            good * still[it]
        })
        Imgproc.GaussianBlur(off, off, Size(), if (hdr) 3.0 else 2.0)
        if (isLead) Core.add(off, Scalar(1e-3), off)
        low.release()
        return off
    }

    /**
     * How far each point of [shot] is from what its colour in [lead] says it should be; far off means something moved there.
     * Both are RGB bytes. A darker or lighter shot also mixes the colours differently, so all three count for each one.
     */
    fun farOff(lead: ByteArray, shot: ByteArray): FloatArray {
        val terms = 13
        val x = DoubleArray(terms)
        fun look(point: Int) {
            x[0] = 1.0
            for (c in 0..2) { val v = (lead[point * 3 + c].toInt() and 255) / 255.0; x[1 + c] = v; x[4 + c] = v * v; x[7 + c] = sqrt(v) }
            x[10] = x[1] * x[2]; x[11] = x[2] * x[3]; x[12] = x[1] * x[3]
        }
        val rule = Array(3) { DoubleArray(terms) }
        fun off(point: Int): Double = (0..2).maxOf { c -> var e = -(shot[point * 3 + c].toInt() and 255).toDouble(); for (i in 0 until terms) e += rule[c][i] * x[i]; abs(e) }

        // Find the rule, trust the points less that do not follow it, find it again.
        repeat(4) { round ->
            val table = Array(terms) { row -> DoubleArray(terms + 3).also { it[row] = 1e-3 } }
            for (point in 0 until lead.size / 3 step 3) {
                look(point)
                val trust = if (round == 0) 1.0 else 1 / (1 + (off(point) / 8).pow(2))
                for (i in 0 until terms) {
                    val t = trust * x[i]
                    for (j in 0 until terms) table[i][j] += t * x[j]
                    for (c in 0..2) table[i][terms + c] += t * (shot[point * 3 + c].toInt() and 255)
                }
            }
            solve(table)
            for (c in 0..2) for (i in 0 until terms) rule[c][i] = table[i][terms + c]
        }
        return FloatArray(lead.size / 3) { look(it); off(it).toFloat() }
    }

    /** Solves the equations in the rows of [table] in place; the answers end up in the columns after the square. */
    private fun solve(table: Array<DoubleArray>) {
        for (i in table.indices) {
            val best = (i until table.size).maxByOrNull { abs(table[it][i]) }!!
            table[i] = table[best].also { table[best] = table[i] }
            val by = table[i][i]
            for (j in i until table[i].size) table[i][j] /= by
            for (row in table.indices) if (row != i) {
                val times = table[row][i]
                if (times != 0.0) for (j in i until table[row].size) table[row][j] -= times * table[i][j]
            }
        }
    }

    /** Grey and about 512 points long. */
    private fun small(img: Mat) = smallRgb(img).also { if (it.channels() == 3) Imgproc.cvtColor(it, it, Imgproc.COLOR_RGB2GRAY) }

    private fun smallRgb(img: Mat): Mat {
        val k = max(1, max(img.cols(), img.rows()) / 512)
        val out = Mat()
        Imgproc.resize(img, out, Size((img.cols() / k).toDouble(), (img.rows() / k).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        return out
    }

    private fun bytes(m: Mat) = ByteArray(m.rows() * m.cols() * m.channels()).also { m.get(0, 0, it) }

    private fun box(m: Mat) = Mat().also { Imgproc.blur(m, it, Size(33.0, 33.0)) }

    private fun strips(rows: Int, work: (Int, Int) -> Unit) {
        for (from in 0 until rows step ROWS) work(from, min(rows, from + ROWS))
    }

    /** The strip of [size] that starts at row [from], out of [low] blown up to the size of [full]. */
    private fun stretch(low: Mat, full: Mat, from: Int, size: Size): Mat {
        val x = low.cols() / full.cols().toDouble()
        val y = low.rows() / full.rows().toDouble()
        val map = Mat(2, 3, CvType.CV_64F)
        map.put(0, 0, x, 0.0, x / 2 - 0.5, 0.0, y, (from + 0.5) * y - 0.5)
        return Mat().also {
            Imgproc.warpAffine(low, it, map, size, Imgproc.INTER_LINEAR or Imgproc.WARP_INVERSE_MAP, Core.BORDER_REPLICATE)
            map.release()
        }
    }
}
