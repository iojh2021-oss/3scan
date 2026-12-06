package com.scan3.app

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pinhole camera of the PORTRAIT preview image. f = focal length measured in "long side of the image" units.
 * Device frame: x = right, y = top of the screen, z = out of the screen (the back camera looks along -z).
 */
class Intrinsics(val f: Float, val aspect: Float) {
    /** Un-normalised ray whose z-depth is exactly 1 (so point = z * ray). u,v in 0..1, v grows downward. */
    fun ray(u: Float, v: Float, out: FloatArray) {
        out[0] = (u - 0.5f) * aspect / f
        out[1] = -(v - 0.5f) / f
        out[2] = -1f
    }

    fun fovLongDeg(): Float = (2.0 * atan(0.5 / f.toDouble()) * 180.0 / Math.PI).toFloat()
}

/** Metric conversion of the AI depth map. */
class DepthScale(val metric: Boolean, val a: Float, val b: Float, val source: String) {
    /** AI value -> z-depth in metres. */
    fun z(d: Float): Float {
        if (metric) return d * a
        val v = a * d + b
        return if (v < 0.025f) 40f else 1f / v
    }
}

object Geo {
    fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    fun len(a: FloatArray) = sqrt(dot(a, a))

    fun norm3(a: FloatArray): FloatArray {
        val l = len(a)
        return if (l < 1e-6f) floatArrayOf(0f, 1f, 0f) else floatArrayOf(a[0] / l, a[1] / l, a[2] / l)
    }

    private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0]
    )

    class Floor(val z: Float, val p: FloatArray, val horiz: Float, val range: Float, val relErr: Float)

    /**
     * Intersect ray q (z-depth 1) with the floor plane h metres below the camera.
     * g = unit "up" vector in the device frame (accelerometer direction). Returns null if the ray does not hit the floor.
     */
    fun floorHit(q: FloatArray, g: FloatArray, h: Float): Floor? {
        val s = dot(q, g)
        if (s > -0.03f) return null                     // at/above the horizon
        val z = -h / s
        if (z < 0.15f || z > 40f) return null
        val p = floatArrayOf(q[0] * z, q[1] * z, q[2] * z)
        val hx = q[0] - s * g[0]
        val hy = q[1] - s * g[1]
        val hz = q[2] - s * g[2]
        val qh = sqrt(hx * hx + hy * hy + hz * hz)
        val ql = len(q)
        val sinT = -s / ql
        val cosT = qh / ql
        // error model: 1.5 % camera-height error + 1 degree tilt error
        val err = 0.015f + 0.0175f / max(0.05f, sinT * cosT)
        return Floor(z, p, z * qh, z * ql, min(err, 0.99f))
    }

    /** Height above the floor of the point where ray b (through the top of an object) meets the vertical line through floor point w. */
    fun heightAbove(w: FloatArray, b: FloatArray, a: FloatArray): Float? {
        val aa = dot(a, a)
        val ab = dot(a, b)
        val bb = dot(b, b)
        val aw = dot(a, w)
        val bw = dot(b, w)
        val det = -aa * bb + ab * ab
        if (abs(det) < 1e-6f) return null
        val lam = ((-aw) * (-bb) - (-ab) * (-bw)) / det
        val mu = (aa * (-bw) - ab * (-aw)) / det
        if (mu <= 0f) return null
        return lam
    }

    /** Gravity-aligned basis: forward = horizontal projection of the camera axis, right = forward x up. */
    class Frame(val g: FloatArray, val fwd: FloatArray, val right: FloatArray)

    fun frame(g: FloatArray): Frame {
        var f = floatArrayOf(g[2] * g[0], g[2] * g[1], g[2] * g[2] - 1f)
        var l = len(f)
        if (l < 0.05f) {                                // camera looks straight up/down: use the top edge of the phone
            f = floatArrayOf(-g[1] * g[0], 1f - g[1] * g[1], -g[1] * g[2])
            l = len(f)
        }
        if (l < 1e-6f) return Frame(g, floatArrayOf(0f, 0f, -1f), floatArrayOf(1f, 0f, 0f))
        f = floatArrayOf(f[0] / l, f[1] / l, f[2] / l)
        return Frame(g, f, cross(f, g))
    }

    /** Device-frame point -> world (x right, y up with the floor at 0, z negative = in front of the camera). */
    fun toWorld(p: FloatArray, fr: Frame, h: Float, out: FloatArray) {
        out[0] = dot(p, fr.right)
        out[1] = dot(p, fr.g) + h
        out[2] = -dot(p, fr.fwd)
    }

    /** Median ratio inv/d (scale only, b = 0). */
    fun fitScale(d: FloatArray, inv: FloatArray, n: Int): Float? {
        val r = ArrayList<Float>(n)
        for (i in 0 until n) if (d[i] > 1e-4f && inv[i] > 0f) r.add(inv[i] / d[i])
        if (r.isEmpty()) return null
        r.sort()
        return r[r.size / 2]
    }

    /** Robust least squares inv = a*d + b (drops the worst 30 % twice). Returns [a, b, correlation] or null. */
    fun fitAffine(d: FloatArray, inv: FloatArray, n: Int): FloatArray? {
        if (n < 8) return null
        var idx = IntArray(n) { it }
        var a = 0.0
        var b = 0.0
        var corr = 0.0
        for (iter in 0 until 3) {
            val cnt = idx.size
            var sd = 0.0
            var si = 0.0
            for (k in idx) { sd += d[k]; si += inv[k] }
            val md = sd / cnt
            val mi = si / cnt
            var vd = 0.0
            var cv = 0.0
            var vi = 0.0
            for (k in idx) {
                val x = d[k] - md
                val y = inv[k] - mi
                vd += x * x; cv += x * y; vi += y * y
            }
            if (vd < 1e-9 || vi < 1e-12) return null
            a = cv / vd
            b = mi - a * md
            corr = cv / sqrt(vd * vi)
            if (iter == 2) break
            val res = FloatArray(cnt) { abs(inv[idx[it]] - (a * d[idx[it]] + b).toFloat()) }
            val order = (0 until cnt).sortedBy { res[it] }
            val keep = max(8, (cnt * 0.7f).toInt())
            idx = IntArray(keep) { idx[order[it]] }
        }
        return floatArrayOf(a.toFloat(), b.toFloat(), corr.toFloat())
    }

    fun median(v: FloatArray, n: Int): Float {
        val c = v.copyOf(n)
        c.sort()
        return c[n / 2]
    }
}
