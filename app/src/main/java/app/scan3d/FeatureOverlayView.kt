package app.scan3d

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

class FeatureOverlayView(context: Context) : View(context) {
    @Volatile private var points: List<Pair<Float, Float>> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFC857.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
    }
    fun setPoints(value: List<Pair<Float, Float>>) {
        points = value
        postInvalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        points.forEach { p ->
            val x = p.first * w
            val y = p.second * h
            canvas.drawCircle(x, y, 4.5f, paint)
            canvas.drawLine(x - 7f, y, x + 7f, y, paint)
            canvas.drawLine(x, y - 7f, x, y + 7f, paint)
        }
    }
}
