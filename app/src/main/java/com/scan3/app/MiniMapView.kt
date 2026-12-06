package com.scan3.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Top-down radar: scanned obstacles (north-up), your trail and an arrow for phone position/heading. */
class MiniMapView(ctx: Context) : View(ctx) {
    @Volatile private var state: SceneRenderer.MapState? = null
    private val bg = Paint().apply { color = Color.argb(170, 0, 0, 0) }
    private val ring = Paint().apply {
        color = Color.argb(90, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 1.5f; isAntiAlias = true
    }
    private val cellPaint = Paint().apply { color = Color.argb(255, 210, 210, 210); strokeCap = Paint.Cap.SQUARE }
    private val trailPaint = Paint().apply {
        color = Color.argb(200, 80, 200, 255); style = Paint.Style.STROKE; strokeWidth = 3f; isAntiAlias = true
    }
    private val arrow = Paint().apply { color = Color.rgb(255, 60, 60); isAntiAlias = true }
    private val text = Paint().apply { color = Color.WHITE; textSize = 26f; isAntiAlias = true }

    var radiusM = 6f
    var northLabel = "N"

    fun update(s: SceneRenderer.MapState) { state = s; postInvalidate() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRoundRect(0f, 0f, w, h, 24f, 24f, bg)
        val st = state
        val cx = w / 2f
        val cy = h / 2f
        val scale = (min(w, h) / 2f - 6f) / radiusM
        c.drawCircle(cx, cy, radiusM * scale, ring)
        c.drawCircle(cx, cy, radiusM * scale / 2f, ring)
        if (st != null) {
            val n = st.cells.size / 2
            if (n > 0) {
                val pts = FloatArray(n * 2)
                for (i in 0 until n) {
                    pts[2 * i] = cx + (st.cells[2 * i] - st.px) * scale
                    pts[2 * i + 1] = cy + (st.cells[2 * i + 1] - st.pz) * scale
                }
                cellPaint.strokeWidth = maxOf(2f, Cfg.GRID * scale + 0.5f)
                c.drawPoints(pts, cellPaint)
            }
            val tn = st.trail.size / 2
            if (tn > 1) {
                val p = Path()
                for (i in 0 until tn) {
                    val x = cx + (st.trail[2 * i] - st.px) * scale
                    val y = cy + (st.trail[2 * i + 1] - st.pz) * scale
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                c.drawPath(p, trailPaint)
            }
            val dx = cos(st.heading)
            val dy = sin(st.heading)
            val len = 22f
            val tip = floatArrayOf(cx + dx * len, cy + dy * len)
            val l = floatArrayOf(cx - dx * 9f - dy * 10f, cy - dy * 9f + dx * 10f)
            val r = floatArrayOf(cx - dx * 9f + dy * 10f, cy - dy * 9f - dx * 10f)
            val a = Path()
            a.moveTo(tip[0], tip[1]); a.lineTo(l[0], l[1]); a.lineTo(r[0], r[1]); a.close()
            c.drawPath(a, arrow)
        }
        c.drawText(northLabel, cx - 8f, 28f, text)
        c.drawText("${radiusM.toInt()}m", 10f, h - 10f, text)
    }
}
