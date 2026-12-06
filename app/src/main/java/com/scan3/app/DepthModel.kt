package com.scan3.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Raw network output. metric = values are metres (z-depth); otherwise relative inverse depth (bigger = nearer). */
class DepthMap(val w: Int, val h: Int, val v: FloatArray, val metric: Boolean) {
    /** 3x3 median around normalised image position (u,v). */
    fun sample(u: Float, vv: Float): Float {
        val cx = (u * w).toInt().coerceIn(0, w - 1)
        val cy = (vv * h).toInt().coerceIn(0, h - 1)
        val t = FloatArray(9)
        var n = 0
        for (dy in -1..1) for (dx in -1..1) {
            val x = (cx + dx).coerceIn(0, w - 1)
            val y = (cy + dy).coerceIn(0, h - 1)
            t[n++] = v[y * w + x]
        }
        t.sort()
        return t[4]
    }
}

/**
 * On-device monocular depth (Depth Anything V2 Small as ONNX). The model file is NOT inside the source tree:
 * it comes from assets/models/depth.onnx (downloaded by CI) or from a file the user picks (copied to filesDir/depth.onnx).
 */
object DepthModel {
    private const val FILE = "depth.onnx"
    private const val ASSET = "models/depth.onnx"
    private const val PREFS = "depth"

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inName = "pixel_values"
    private var fixedH = -1
    private var fixedW = -1

    @Volatile var lastError = ""
    @Volatile var lastMs = 0f
    @Volatile var lastInput = ""

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    private fun assetExists(ctx: Context): Boolean =
        try { ctx.assets.list("models")?.contains("depth.onnx") == true } catch (e: Exception) { false }

    fun hasModel(ctx: Context): Boolean = file(ctx).exists() || assetExists(ctx)

    fun isMetric(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("model_metric", false)
    fun setMetric(ctx: Context, b: Boolean) { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("model_metric", b).apply() }

    fun status(ctx: Context): String {
        val f = file(ctx)
        val name = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("model_name", "") ?: ""
        return when {
            f.exists() -> "مدل: ${if (name.isEmpty()) "depth.onnx" else name} (${f.length() / 1048576} MB) — ${if (isMetric(ctx)) "خروجی متری" else "خروجی نسبی"}"
            assetExists(ctx) -> "مدل: داخل برنامه (depth.onnx) — ${if (isMetric(ctx)) "خروجی متری" else "خروجی نسبی"}"
            else -> "مدل عمق نصب نیست"
        }
    }

    @Synchronized
    fun release() {
        try { session?.close() } catch (e: Exception) { }
        session = null
    }

    /** Copy a user-picked .onnx into the app. Blocking. */
    @Synchronized
    fun install(ctx: Context, uri: Uri): String {
        release()
        val tmp = File(ctx.filesDir, "depth.onnx.tmp")
        var shown = "depth.onnx"
        try {
            val c = ctx.contentResolver.query(uri, null, null, null, null)
            c?.use { if (it.moveToFirst()) { val i = it.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0) shown = it.getString(i) ?: shown } }
            val ins = ctx.contentResolver.openInputStream(uri) ?: return "فایل باز نشد"
            ins.use { input -> FileOutputStream(tmp).use { out -> input.copyTo(out) } }
            if (tmp.length() < 1_000_000L) { tmp.delete(); return "فایل خیلی کوچک است؛ مدل ONNX معتبر نیست" }
            val dst = file(ctx)
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) return "ذخیره‌ی مدل ناموفق بود"
            val metric = shown.lowercase().contains("metric")
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("model_name", shown).putBoolean("model_metric", metric).apply()
            Diag.log("DEPTH", "مدل نصب شد: $shown")
            return "نصب شد: $shown (${dst.length() / 1048576} MB)\nنوع خروجی به‌صورت ${if (metric) "متری" else "نسبی"} حدس زده شد؛ در صورت نیاز از تنظیمات عوض کنید."
        } catch (e: Exception) {
            tmp.delete()
            return "خطا در نصب مدل: ${e.javaClass.simpleName}"
        }
    }

    fun delete(ctx: Context) {
        release()
        file(ctx).delete()
    }

    private fun ensureFile(ctx: Context): File? {
        val f = file(ctx)
        if (f.exists()) return f
        if (!assetExists(ctx)) return null
        ctx.assets.open(ASSET).use { input -> FileOutputStream(f).use { out -> input.copyTo(out) } }
        return f
    }

    @Synchronized
    private fun load(ctx: Context): Boolean {
        if (session != null) return true
        val f = ensureFile(ctx)
        if (f == null) { lastError = "فایل مدل پیدا نشد"; return false }
        return try {
            val e = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions()
            opts.setIntraOpNumThreads(4)
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            val s = e.createSession(f.absolutePath, opts)
            inName = s.inputNames.iterator().next()
            val info = s.inputInfo[inName]?.info as? TensorInfo
            val shp = info?.shape
            fixedH = -1; fixedW = -1
            if (shp != null && shp.size == 4) {
                if (shp[2] > 0) fixedH = shp[2].toInt()
                if (shp[3] > 0) fixedW = shp[3].toInt()
            }
            env = e
            session = s
            lastError = ""
            Diag.log("DEPTH", "مدل بارگذاری شد؛ ورودی=$inName ثابت=${fixedW}x$fixedH")
            true
        } catch (t: Throwable) {
            lastError = "بارگذاری مدل: ${t.javaClass.simpleName} ${t.message ?: ""}"
            Diag.log("ERROR", lastError)
            false
        }
    }

    /** quality 0/1/2 -> 168x224 / 252x336 / 336x448 (multiples of 14, portrait 3:4). Blocking; call from a worker thread. */
    fun run(ctx: Context, bmp: Bitmap, quality: Int): DepthMap? {
        if (!load(ctx)) return null
        val e = env ?: return null
        val s = session ?: return null
        var w = when (quality) { 0 -> 168; 2 -> 336; else -> 252 }
        var h = when (quality) { 0 -> 224; 2 -> 448; else -> 336 }
        if (fixedW > 0) w = fixedW
        if (fixedH > 0) h = fixedH
        lastInput = "${w}x$h"
        return try {
            val t0 = System.nanoTime()
            val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
            val px = IntArray(w * h)
            scaled.getPixels(px, 0, w, 0, 0, w, h)
            if (scaled !== bmp) scaled.recycle()
            val hw = w * h
            val bb = ByteBuffer.allocateDirect(3 * hw * 4).order(ByteOrder.nativeOrder())
            val fb = bb.asFloatBuffer()
            val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
            val std = floatArrayOf(0.229f, 0.224f, 0.225f)
            val arr = FloatArray(3 * hw)
            for (i in 0 until hw) {
                val p = px[i]
                arr[i] = (((p shr 16) and 0xFF) / 255f - mean[0]) / std[0]
                arr[hw + i] = (((p shr 8) and 0xFF) / 255f - mean[1]) / std[1]
                arr[2 * hw + i] = ((p and 0xFF) / 255f - mean[2]) / std[2]
            }
            fb.put(arr)
            fb.rewind()
            val tensor = OnnxTensor.createTensor(e, fb, longArrayOf(1, 3, h.toLong(), w.toLong()))
            var out: DepthMap? = null
            try {
                val res = s.run(mapOf(inName to tensor))
                try {
                    val ot = res.get(0) as OnnxTensor
                    val shp = ot.info.shape
                    val oh = shp[shp.size - 2].toInt()
                    val ow = shp[shp.size - 1].toInt()
                    val ofb = ot.floatBuffer
                    val n = oh * ow
                    if (ofb.remaining() < n) {
                        lastError = "اندازه‌ی خروجی مدل غیرمنتظره است"
                    } else {
                        val v = FloatArray(n)
                        ofb.get(v, 0, n)
                        out = DepthMap(ow, oh, v, isMetric(ctx))
                    }
                } finally {
                    res.close()
                }
            } finally {
                tensor.close()
            }
            lastMs = (System.nanoTime() - t0) / 1e6f
            if (out != null) lastError = ""
            Diag.log("DEPTH", "استنتاج ${"%.0f".format(lastMs)} ms ورودی $w×$h")
            out
        } catch (t: Throwable) {
            lastError = "اجرای مدل: ${t.javaClass.simpleName} ${t.message ?: ""}"
            Diag.log("ERROR", lastError)
            null
        }
    }
}
