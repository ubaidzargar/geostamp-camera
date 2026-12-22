package app.geostamp.camera

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View

/** Lies over the preview and shows the numbers the photo will get. */
class NumbersView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    var faces: List<People.Face> = emptyList()
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) = People.drawNumbers(canvas, faces)
}
