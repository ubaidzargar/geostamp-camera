package app.geostamp.camera

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/** Rings that spread from the middle, like a GPS signal. Used on the loading screen. */
class PulseView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2 * resources.displayMetrics.density
    }
    private val moving = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()

    override fun onDraw(canvas: Canvas) {
        val time = if (moving) SystemClock.uptimeMillis() % 2400 / 2400f else 0f
        for (i in 0 until 3) {
            val grown = (time + i / 3f) % 1f
            ring.alpha = ((1 - grown) * 150).toInt()
            canvas.drawCircle(width / 2f, height / 2f, width / 2f * (0.4f + 0.58f * grown), ring)
        }
        if (moving) postInvalidateOnAnimation()
    }
}
