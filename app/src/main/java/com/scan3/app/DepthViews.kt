package com.scan3.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import java.util.ArrayList

/** FrameLayout that keeps a fixed aspect ratio (rw : rh) and is as big as possible inside its parent. */
class AspectLayout(ctx: Context) : FrameLayout(ctx) {
    private var rw = 3
    private var rh = 4

    fun setAspect(w: Int, h: Int) { rw = w; rh = h; requestLayout() }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val width = MeasureSpec.getSize(wSpec)
        val height = MeasureSpec.getSize(hSpec)
        var w = width
        var h = w * rh / rw
        if (h > height) { h = height; w = h * rw / rh }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
    }
}

/** A measurement drawn on the frozen picture. */
class Annot(val u1: Float, val v1: Float, val u2: Float, val v2: Float, val twoPoints: Boolean, val text: String)

/** Draws crosshair / frozen picture / AI depth colours / measurements on top of the camera preview. */
class OverlayView(ctx: Context) : View(ctx) {
    interface TapListener { fun onTap(u: Float, v: Float) }

    @Volatile var frozen: Bitmap? = null
    @Volatile var depthBmp: Bitmap? = null
    /** 0 = picture, 1 = picture + depth colours, 2 = depth colours only */
    @Volatile var viewMode = 0
    @Volatile var annots: List<Annot> = ArrayList()
    @Volatile var pending: FloatArray? = null
    @Volatile var liveText = ""
    var tapListener: TapListener? = null

    private val dn = resources.displayMetrics.density
    private val bmpPaint = Paint().apply { isFilterBitmap = true }
    private val blendPaint = Paint().apply { isFilterBitmap = true; alpha = 150 }
    private val cross = Paint().apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2f * dn; isAntiAlias = true }
    private val crossShadow = Paint().apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 4f * dn; isAntiAlias = true }
    private val dot = Paint().apply { color = Color.rgb(255, 235, 59); style = Paint.Style.FILL; isAntiAlias = true }
    private val dotRing = Paint().apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2f * dn; isAntiAlias = true }
    private val line = Paint().apply { color = Color.rgb(255, 235, 59); strokeWidth = 2.5f * dn; isAntiAlias = true }
    private val tx = Paint().apply { color = Color.WHITE; textSize = 13f * dn; isAntiAlias = true }
    private val txBg = Paint().apply { color = Color.argb(190, 0, 0, 0) }
    private val dst = RectF()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        dst.set(0f, 0f, w, h)
        val fz = frozen
        val db = depthBmp
        if (fz != null) {
            when (viewMode) {
                2 -> if (db != null) c.drawBitmap(db, null, dst, bmpPaint) else c.drawBitmap(fz, null, dst, bmpPaint)
                1 -> {
                    c.drawBitmap(fz, null, dst, bmpPaint)
                    if (db != null) c.drawBitmap(db, null, dst, blendPaint)
                }
                else -> c.drawBitmap(fz, null, dst, bmpPaint)
            }
        } else {
            val cx = w / 2f
            val cy = h / 2f
            val r = 14f * dn
            c.drawCircle(cx, cy, r, crossShadow); c.drawCircle(cx, cy, r, cross)
            c.drawLine(cx - 2 * r, cy, cx - r * 0.4f, cy, crossShadow); c.drawLine(cx - 2 * r, cy, cx - r * 0.4f, cy, cross)
            c.drawLine(cx + r * 0.4f, cy, cx + 2 * r, cy, crossShadow); c.drawLine(cx + r * 0.4f, cy, cx + 2 * r, cy, cross)
            c.drawLine(cx, cy - 2 * r, cx, cy - r * 0.4f, crossShadow); c.drawLine(cx, cy - 2 * r, cx, cy - r * 0.4f, cross)
            c.drawLine(cx, cy + r * 0.4f, cx, cy + 2 * r, crossShadow); c.drawLine(cx, cy + r * 0.4f, cx, cy + 2 * r, cross)
            val lt = liveText
            if (lt.isNotEmpty()) label(c, lt, cx, cy + 3.2f * r)
        }
        if (fz != null) {
            for (a in annots) {
                val x1 = a.u1 * w
                val y1 = a.v1 * h
                if (a.twoPoints) {
                    val x2 = a.u2 * w
                    val y2 = a.v2 * h
                    c.drawLine(x1, y1, x2, y2, line)
                    point(c, x2, y2)
                    point(c, x1, y1)
                    label(c, a.text, (x1 + x2) / 2f, (y1 + y2) / 2f - 10f * dn)
                } else {
                    point(c, x1, y1)
                    label(c, a.text, x1, y1 - 12f * dn)
                }
            }
            val p = pending
            if (p != null) point(c, p[0] * w, p[1] * h)
        }
    }

    private fun point(c: Canvas, x: Float, y: Float) {
        c.drawCircle(x, y, 5f * dn, dot)
        c.drawCircle(x, y, 5f * dn, dotRing)
    }

    /** Multi-line label centred horizontally at x, bottom line at y; kept inside the view. */
    private fun label(c: Canvas, text: String, x: Float, yBottom: Float) {
        val lines = text.split('\n')
        val lh = tx.textSize * 1.25f
        var maxW = 0f
        for (l in lines) maxW = maxOf(maxW, tx.measureText(l))
        val pad = 4f * dn
        val bw = maxW + 2 * pad
        val bh = lh * lines.size + 2 * pad
        var left = x - bw / 2f
        var top = yBottom - bh
        left = left.coerceIn(2f, maxOf(2f, width - bw - 2f))
        top = top.coerceIn(2f, maxOf(2f, height - bh - 2f))
        c.drawRoundRect(left, top, left + bw, top + bh, 6f * dn, 6f * dn, txBg)
        var yy = top + pad + tx.textSize
        for (l in lines) {
            c.drawText(l, left + pad, yy, tx)
            yy += lh
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> return frozen != null
            MotionEvent.ACTION_UP -> {
                if (frozen != null && width > 0 && height > 0) {
                    performClick()
                    tapListener?.onTap((e.x / width).coerceIn(0f, 1f), (e.y / height).coerceIn(0f, 1f))
                }
                return true
            }
        }
        return frozen != null
    }

    override fun performClick(): Boolean = super.performClick()
}
