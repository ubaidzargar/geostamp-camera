package app.geostamp.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/** Lies over the preview: grid lines, the focus ring, and big words such as the self-timer. None of it gets on the photo. */
class GuidesView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp; color = 0x80FFFFFF.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * dp; setShadowLayer(3 * dp, 0f, 0f, Color.BLACK) }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD; setShadowLayer(6 * dp, 0f, 0f, Color.BLACK)
    }
    private var focusX = 0f
    private var focusY = 0f
    private var focus: Int? = null
    private val clearFocus = Runnable { focus = null; invalidate() }

    var grid = false
        set(value) { field = value; invalidate() }
    /** Long side by short side of the picture; null when it fills this view. */
    var shape: Float? = null
        set(value) { field = value; invalidate() }
    var message = ""
        set(value) { field = value; invalidate() }

    fun focusing(x: Float, y: Float) = showFocus(x, y, Color.WHITE, 5_000)
    fun focused(locked: Boolean) { if (focus != null) showFocus(focusX, focusY, if (locked) 0xFFFFC107.toInt() else 0xFF19C796.toInt(), if (locked) null else 1_500) }
    fun hideFocus() { removeCallbacks(clearFocus); clearFocus.run() }

    private fun showFocus(x: Float, y: Float, color: Int, forMs: Long?) {
        focusX = x; focusY = y; focus = color
        removeCallbacks(clearFocus)
        if (forMs != null) postDelayed(clearFocus, forMs)
        invalidate()
    }

    /** Where the picture lies in this view. */
    fun picture(): RectF {
        val shape = shape ?: return RectF(0f, 0f, width.toFloat(), height.toFloat())
        val wanted = if (height > width) 1 / shape else shape
        val w = min(width.toFloat(), height * wanted)
        val h = w / wanted
        return RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }

    override fun onDraw(canvas: Canvas) {
        val p = picture()
        if (grid) for (i in 1..2) {
            canvas.drawLine(p.left + p.width() * i / 3, p.top, p.left + p.width() * i / 3, p.bottom, line)
            canvas.drawLine(p.left, p.top + p.height() * i / 3, p.right, p.top + p.height() * i / 3, line)
        }
        focus?.let { canvas.drawCircle(focusX, focusY, 34 * dp, ring.apply { color = it }) }
        if (message.isNotEmpty()) {
            words.textSize = (if (message.length < 3) 96 else 24) * dp
            canvas.drawText(message, p.centerX(), p.centerY(), words)
        }
    }
}
