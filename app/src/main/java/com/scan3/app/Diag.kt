package com.scan3.app

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Collects everything needed for the troubleshooting report. */
object Diag {
    private val events = ArrayList<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val reasons = HashMap<String, Int>()

    @Volatile var depthModeName = "؟"
    @Volatile var arcoreVersion = "؟"

    private var framesScan = 0L
    private var framesScanTracking = 0L
    private var lossCount = 0
    private var depthOk = 0L
    private var depthMiss = 0L
    private var procAvgMs = 0f
    private var procMaxMs = 0f
    private var fpsMin = 999
    private var fpsSum = 0L
    private var fpsN = 0L
    private var closureErrM = -1f
    private var closurePathM = 0f
    private var points = 0
    private var mapFull = false
    private var pathM = 0f

    @Synchronized fun log(level: String, msg: String) {
        if (events.size >= 400) events.removeAt(0)
        events.add("${fmt.format(Date())} [$level] $msg")
    }

    @Synchronized fun onFrame(scanning: Boolean, tracking: Boolean) {
        if (scanning) { framesScan++; if (tracking) framesScanTracking++ }
    }

    @Synchronized fun onLoss(reasonFa: String) {
        lossCount++
        reasons[reasonFa] = (reasons[reasonFa] ?: 0) + 1
        log("WARN", "ردیابی قطع شد: $reasonFa")
    }

    @Synchronized fun onDepth(ok: Boolean) { if (ok) depthOk++ else depthMiss++ }

    @Synchronized fun onProc(ms: Float) {
        procAvgMs = if (procAvgMs == 0f) ms else procAvgMs * 0.95f + ms * 0.05f
        if (ms > procMaxMs) procMaxMs = ms
    }

    @Synchronized fun onFps(fps: Int, scanning: Boolean) {
        if (scanning) { fpsSum += fps; fpsN++; if (fps < fpsMin) fpsMin = fps }
    }

    @Synchronized fun setClosure(err: Float, path: Float) { closureErrM = err; closurePathM = path }

    @Synchronized fun setMapState(p: Int, full: Boolean, path: Float) {
        if (full && !mapFull) log("WARN", "ظرفیت نقشه پر شد ($p نقطه)")
        points = p; mapFull = full; pathM = path
    }

    @Synchronized fun resetScan() {
        framesScan = 0; framesScanTracking = 0; lossCount = 0; reasons.clear()
        depthOk = 0; depthMiss = 0; procAvgMs = 0f; procMaxMs = 0f
        fpsMin = 999; fpsSum = 0; fpsN = 0; closureErrM = -1f; closurePathM = 0f
        points = 0; mapFull = false; pathM = 0f
        log("INFO", "اسکن پاک شد / شمارنده‌ها صفر شد")
    }

    fun reasonFa(r: com.google.ar.core.TrackingFailureReason?): String = when (r?.name) {
        "INSUFFICIENT_LIGHT" -> "نور کم است"
        "EXCESSIVE_MOTION" -> "حرکت گوشی بیش از حد سریع است"
        "INSUFFICIENT_FEATURES" -> "سطح بدون جزئیات کافی (دیوار ساده یا تاریک)"
        "CAMERA_UNAVAILABLE" -> "دوربین در دسترس نیست"
        "BAD_STATE" -> "خطای داخلی ردیابی"
        else -> "در حال آماده‌سازی ردیابی؛ گوشی را آرام حرکت دهید"
    }

    @Synchronized fun report(ctx: Context, nPoints: Int): String {
        val sb = StringBuilder()
        fun line(s: String = "") { sb.append(s).append('\n') }
        line("=== گزارش عیب‌یابی 3scan ===")
        line("زمان: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        line()
        line("--- دستگاه ---")
        line("مدل: ${Build.MANUFACTURER} ${Build.MODEL}")
        line("اندروید: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        line("ARCore: $arcoreVersion")
        line("حالت عمق: $depthModeName")
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        line("کلاس حافظه: ${am.memoryClass} MB (بزرگ: ${am.largeMemoryClass} MB)")
        line("سقف heap: ${Runtime.getRuntime().maxMemory() / 1048576} MB")
        if (Build.VERSION.SDK_INT >= 29) {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            line("وضعیت حرارتی (0=عادی ... 6=اضطراری): ${pm.currentThermalStatus}")
        }
        line()
        line("--- سنسورها ---")
        sb.append(SensorInfo.brief(ctx))
        line()
        line("--- تنظیمات اسکن ---")
        line("اندازه شبکه نقاط: ${"%.1f".format(Cfg.VOXEL * 100)} cm")
        line("بازه عمق: ${Cfg.MIN_DEPTH} تا ${Cfg.MAX_DEPTH} m ، آستانه اطمینان: ${Cfg.MIN_CONF}/255")
        line("سقف نقاط: ${Cfg.MAX_POINTS}")
        line()
        line("--- نتیجه ---")
        line("تعداد نقاط: $nPoints  (حجم فایل PLY ≈ ${"%.1f".format(nPoints * 15f / 1048576f)} MB)")
        line("طول مسیر: ${"%.1f".format(pathM)} m")
        val trackPct = if (framesScan > 0) framesScanTracking * 100f / framesScan else 0f
        line("درصد زمان ردیابی سالم حین اسکن: ${"%.1f".format(trackPct)}%")
        line("تعداد قطع ردیابی: $lossCount")
        for ((k, v) in reasons) line("   - $k: $v بار")
        val fpsAvg = if (fpsN > 0) fpsSum.toFloat() / fpsN else 0f
        line("FPS میانگین/کمینه: ${"%.0f".format(fpsAvg)} / ${if (fpsMin == 999) 0 else fpsMin}")
        val dTot = depthOk + depthMiss
        val missPct = if (dTot > 0) depthMiss * 100f / dTot else 0f
        line("فریم عمق موفق/ناموفق: $depthOk / $depthMiss (${"%.0f".format(missPct)}% ناموفق)")
        line("زمان پردازش هر دور عمق: میانگین ${"%.0f".format(procAvgMs)} ms ، بیشینه ${"%.0f".format(procMaxMs)} ms")
        if (closureErrM >= 0f) {
            val pct = if (closurePathM > 0.5f) closureErrM / closurePathM * 100f else 0f
            line("خطای بستن حلقه: ${"%.1f".format(closureErrM * 100)} cm روی مسیر ${"%.1f".format(closurePathM)} m (${"%.2f".format(pct)}%)")
        } else {
            line("خطای بستن حلقه: اندازه‌گیری نشده (به نقطه شروع برگردید و «بستن حلقه» را بزنید)")
        }
        line()
        line("--- تحلیل خودکار ---")
        var any = false
        fun note(s: String) { line("• $s"); any = true }
        if (framesScan > 30 && trackPct < 90f) note("ردیابی ضعیف بوده؛ نور بیشتر، حرکت آهسته‌تر و سطوح دارای جزئیات کمک می‌کند.")
        if (lossCount > 0) note("ردیابی $lossCount بار قطع شده؛ بعد از قطع، موقعیت‌ها ممکن است جابه‌جا شده باشند و آن بخش نقشه قابل اعتماد نیست.")
        if (fpsN > 5 && fpsAvg < 20f) note("FPS پایین است؛ گوشی برای این اسکن ضعیف یا داغ است.")
        if (dTot > 20 && missPct > 30f) note("دوربین/سنسور عمق ناپایدار است؛ دقت و تراکم نقاط کم می‌شود.")
        if (mapFull) note("ظرفیت نقشه پر شد؛ اسکن را ذخیره کنید و اسکن جدید شروع کنید.")
        if (closureErrM >= 0f && closurePathM > 0.5f && closureErrM / closurePathM > 0.01f) note("انحراف بیش از ۱٪ مسیر است؛ اسکن را در حلقه‌های کوتاه‌تر انجام دهید.")
        if (!any) note("مشکل مشخصی ثبت نشد.")
        line()
        line("--- هشدار دقت ---")
        line("خطای کوانتیزه‌کردن نقاط حدود ±${"%.1f".format(Cfg.VOXEL * 50)} cm است و خطای ردیابی ARCore روی آن اضافه می‌شود.")
        line("این اپ ابزار نقشه‌برداری کالیبره‌شده نیست. برای تصمیم‌های حیاتی، ابعاد مهم را با متر یا لیزر کنترل کنید.")
        line()
        line("--- رویدادها ---")
        for (e in events) line(e)
        return sb.toString()
    }
}
