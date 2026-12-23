package app.geostamp.camera

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.abs

/** The strip of modes. It slides under the finger; the mode that comes to rest in the middle is chosen. */
class ModeWheel(private val scroll: FrameLayout, private val strip: LinearLayout, private val choose: (Int) -> Unit) {
    private val sideways = scroll is HorizontalScrollView
    private var chosen = 0
    private var held = false
    private var last = -1

    private val settle = object : Runnable {
        override fun run() {
            if (held) return
            val now = if (sideways) scroll.scrollX else scroll.scrollY
            if (now != last) { last = now; scroll.postDelayed(this, 60); return } // still rolling
            last = -1
            val nearest = (0 until strip.childCount).minByOrNull { abs(target(it) - now) } ?: return
            if (nearest != chosen) choose(nearest)
            centre(true) // also takes it back when the change was refused
        }
    }

    init {
        scroll.clipToOutline = true
        @SuppressLint("ClickableViewAccessibility") // the view still gets every touch, and every mode can be tapped
        scroll.setOnTouchListener { _, event ->
            held = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
            scroll.removeCallbacks(settle)
            if (!held) scroll.post(settle)
            false
        }
        scroll.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) scroll.post { centre(false) }
        }
    }

    fun show(modes: List<View>, now: Int) {
        val moved = now != chosen
        chosen = now
        strip.removeAllViews()
        modes.forEach(strip::addView)
        scroll.post { centre(moved) }
    }

    private fun length(v: View) = if (sideways) v.width else v.height
    private fun start(v: View) = if (sideways) v.left else v.top
    private fun target(i: Int) = strip.getChildAt(i).let { start(it) + length(it) / 2 - length(scroll) / 2 }

    private fun centre(smooth: Boolean) {
        if (held || strip.childCount == 0 || length(strip) == 0) return
        // Room at both ends, so the first and the last mode can stand in the middle too.
        val before = (length(scroll) - length(strip.getChildAt(0))) / 2
        val after = (length(scroll) - length(strip.getChildAt(strip.childCount - 1))) / 2
        if (before != (if (sideways) strip.paddingLeft else strip.paddingTop) || after != (if (sideways) strip.paddingRight else strip.paddingBottom)) {
            if (sideways) strip.setPadding(before, 0, after, 0) else strip.setPadding(0, before, 0, after)
            scroll.post { centre(false) }
            return
        }
        val to = target(chosen)
        when (scroll) {
            is HorizontalScrollView -> if (smooth) scroll.smoothScrollTo(to, 0) else scroll.scrollTo(to, 0)
            is ScrollView -> if (smooth) scroll.smoothScrollTo(0, to) else scroll.scrollTo(0, to)
        }
    }
}
