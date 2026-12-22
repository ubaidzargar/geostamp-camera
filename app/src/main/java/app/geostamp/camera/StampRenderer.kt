package app.geostamp.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.max
import kotlin.math.min

/** Draws a [Stamp] on an upright picture. One instance per thread: it keeps the last stamp to reuse on video frames. */
class StampRenderer {
    private var cached: Triple<Stamp, Int, Bitmap>? = null

    fun draw(canvas: Canvas, width: Int, height: Int, stamp: Stamp) {
        val margin = min(width, height) * 0.02f
        val boxWidth = (min(width.toFloat(), height * 1.2f) - 2 * margin).toInt()
        val box = cached?.takeIf { it.first == stamp && it.second == boxWidth }?.third
            ?: render(stamp, boxWidth).also { cached = Triple(stamp, boxWidth, it) }
        canvas.drawBitmap(box, margin, if (stamp.top) margin else height - margin - box.height, null)
    }

    private fun render(stamp: Stamp, width: Int): Bitmap {
        val unit = width / 100f
        val pad = unit * 2
        val picture = unit * 26
        val logoSize = if (stamp.logo != null) unit * 13 else 0f
        val textLeft = if (stamp.map != null) picture + 2 * pad else pad
        val textWidth = (width - textLeft - pad - if (stamp.logo != null) logoSize + pad else 0f).toInt()

        val dark = stamp.style != "light"
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = if (dark) Color.WHITE else 0xFF111111.toInt()
            if (stamp.style == "text") setShadowLayer(unit * 0.6f, 0f, 0f, Color.BLACK)
        }
        fun block(text: String, size: Float, bold: Boolean) = StaticLayout.Builder
            .obtain(text, 0, text.length, TextPaint(paint).apply {
                textSize = size
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()

        val blocks = listOfNotNull(stamp.title.takeIf { it.isNotEmpty() }?.let { block(it, unit * 3.8f, true) }) +
            stamp.lines.map { block(it, unit * 2.7f, false) }
        val gap = unit * 0.7f
        val textHeight = blocks.sumOf { it.height } + gap * (blocks.size - 1)
        val height = max(textHeight, max(if (stamp.map != null) picture else 0f, logoSize)) + 2 * pad

        val tag = if (stamp.label.isNotEmpty()) unit * 5 else 0f
        val out = Bitmap.createBitmap(width, (height + tag).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0xA6000000.toInt() else 0xD9FFFFFF.toInt() }
        if (stamp.label.isNotEmpty()) drawTag(canvas, stamp, width.toFloat(), tag, unit, paint, fill)
        canvas.translate(0f, tag)
        if (stamp.style != "text") canvas.drawRoundRect(0f, 0f, width.toFloat(), height, pad, pad, fill)
        stamp.map?.let { map ->
            val at = RectF(pad, pad, pad + picture, pad + picture)
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(at, unit, unit, Path.Direction.CW) })
            canvas.drawBitmap(map, null, at, paint)
            val credit = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = unit * 1.5f; color = Color.WHITE }
            canvas.drawRect(at.left, at.bottom - unit * 2.2f, at.right, at.bottom, Paint().apply { color = 0x99000000.toInt() })
            canvas.drawText(stamp.mapCredit, at.left + unit * 0.5f, at.bottom - unit * 0.6f, credit)
            canvas.restore()
        }
        var y = pad
        for (b in blocks) {
            canvas.save()
            canvas.translate(textLeft, y)
            b.draw(canvas)
            canvas.restore()
            y += b.height + gap
        }
        stamp.logo?.let { logo ->
            val scale = logoSize / max(logo.width, logo.height)
            val w = logo.width * scale
            canvas.drawBitmap(logo, null, RectF(width - pad - w, pad, width - pad, pad + logo.height * scale), paint)
        }
        return out
    }

    /** Small tab with a pin and the label, sitting on the top right edge of the box. */
    private fun drawTag(canvas: Canvas, stamp: Stamp, width: Float, height: Float, unit: Float, base: TextPaint, fill: Paint) {
        val paint = TextPaint(base).apply { textSize = unit * 2.6f; typeface = Typeface.DEFAULT_BOLD }
        val text = TextUtils.ellipsize(stamp.label, paint, width * 0.6f, TextUtils.TruncateAt.END).toString()
        val right = width - unit * 3
        val left = right - paint.measureText(text) - unit * 6
        if (stamp.style != "text") {
            val top = floatArrayOf(unit, unit, unit, unit, 0f, 0f, 0f, 0f)
            canvas.drawPath(Path().apply { addRoundRect(left, 0f, right, height, top, Path.Direction.CW) }, fill)
        }
        val x = left + unit * 2.5f
        val y = height * 0.42f
        val r = unit * 1.1f
        val pin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE53935.toInt() }
        canvas.drawPath(Path().apply { moveTo(x - r * 0.9f, y + r * 0.45f); lineTo(x + r * 0.9f, y + r * 0.45f); lineTo(x, y + r * 2.2f); close() }, pin)
        canvas.drawCircle(x, y, r, pin)
        canvas.drawCircle(x, y, r * 0.4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        canvas.drawText(text, left + unit * 4.5f, height / 2 - (paint.ascent() + paint.descent()) / 2, paint)
    }

    /** Draws on a camera buffer that is still in sensor orientation, so the stamp ends up upright and readable. */
    fun drawOnBuffer(canvas: Canvas, crop: Rect, rotation: Int, mirrored: Boolean, stamp: Stamp) {
        val upright = RectF(crop)
        val toUpright = Matrix().apply { postRotate(rotation.toFloat()); mapRect(upright) }
        toUpright.postTranslate(-upright.left, -upright.top)
        if (mirrored) toUpright.postScale(-1f, 1f, upright.width() / 2, 0f)
        val toBuffer = Matrix().also { toUpright.invert(it) }
        canvas.save()
        canvas.concat(toBuffer)
        draw(canvas, upright.width().toInt(), upright.height().toInt(), stamp)
        canvas.restore()
    }
}
