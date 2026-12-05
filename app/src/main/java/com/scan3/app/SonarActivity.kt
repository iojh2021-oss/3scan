package com.scan3.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class SonarActivity : Activity() {
    private lateinit var resTv: TextView
    private lateinit var detTv: TextView
    private lateinit var tempEt: EditText
    private lateinit var knownEt: EditText
    private lateinit var prefs: SharedPreferences
    private val logBuf = StringBuilder()
    @Volatile private var busy = false
    private var pendingCal = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("sonar", MODE_PRIVATE)
        val storedOffset = prefs.getFloat("offset", 0f)
        if (storedOffset < -0.10f || storedOffset > 0.25f) {
            prefs.edit().putFloat("offset", 0f).putBoolean("calibrated", false).apply()
            logBuf.append("کالیبراسیون نامعتبر قبلی (${"%.1f".format(storedOffset * 100f)} cm) پاک شد\n")
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(32), dp(16), dp(16))
        }
        col.addView(text("سونار-متر هوشمند", 18f, Color.BLACK))
        col.addView(text(
            "لبه‌ی پایین گوشی (محل شارژر) را رو به یک دیوار صاف و عمود بر آن، با فاصله‌ی بیش از ۴۰ سانتی‌متر، روی سطح ثابت بگذارید. " +
                "اپ خودش صدا را تنظیم می‌کند، ۳ بار اندازه می‌گیرد، پراکندگی را می‌سنجد و مشکلات را تشخیص می‌دهد (حدود ۱۰ ثانیه).", 13f, Color.DKGRAY))

        resTv = text("—", 40f, Color.rgb(0, 100, 0))
        detTv = text("", 13f, Color.DKGRAY)
        col.addView(resTv)
        col.addView(detTv)

        tempEt = EditText(this).apply {
            hint = "دمای هوا (°C)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(prefs.getFloat("temp", 20f).toString())
        }
        knownEt = EditText(this).apply {
            hint = "برای کالیبره: فاصله‌ی واقعی تا دیوار به سانتی‌متر (۱ متر = ۱۰۰)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        col.addView(tempEt)
        col.addView(knownEt)

        col.addView(button("اندازه‌گیری") { measure(false) })
        col.addView(button("کالیبره (با فاصله‌ی واقعی بالا)") { measure(true) })
        col.addView(button("ریست کالیبراسیون") {
            prefs.edit().putFloat("offset", 0f).putBoolean("calibrated", false).apply()
            logBuf.append("کالیبراسیون ریست شد\n")
            Toast.makeText(this, "کالیبراسیون پاک شد", Toast.LENGTH_SHORT).show()
        })
        col.addView(button("فهرست سنسورها و میکروفون‌ها") { showText("سنسورها", SensorInfo.full(this)) })
        col.addView(button("گزارش عیب‌یابی سونار") { showText("گزارش سونار", buildReport()) })

        setContentView(ScrollView(this).apply { addView(col) })
    }

    private fun text(t: String, size: Float, color: Int) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); setPadding(0, dp(6), 0, dp(6))
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setOnClickListener { onClick() }
    }

    private fun headphonesConnected(): Boolean {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val bad = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET
        )
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in bad }
    }

    private fun measure(forCal: Boolean) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingCal = forCal
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return
        }
        if (busy) return
        val temp = tempEt.text.toString().toFloatOrNull() ?: 20f
        prefs.edit().putFloat("temp", temp).apply()
        val known = knownEt.text.toString().toFloatOrNull()
        if (forCal && (known == null || known < 40f || known > 500f)) {
            Toast.makeText(this, "فاصله‌ی کالیبراسیون باید بین ۴۰ تا ۵۰۰ سانتی‌متر باشد (مثلاً ۱۰۰ برای یک متر)", Toast.LENGTH_LONG).show()
            return
        }
        if (headphonesConnected()) {
            resTv.text = "—"
            detTv.text = "هدفون یا بلوتوث وصل است؛ صدا از بلندگوی گوشی پخش نمی‌شود. آن را جدا کنید."
            return
        }
        busy = true
        resTv.text = "…"
        resTv.setTextColor(Color.DKGRAY)
        Thread {
            val results = ArrayList<Sonar.Result>()
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            val maxV = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val oldV = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            var frac = 0.75f
            var lastFrac = frac
            try {
                for (i in 1..3) {
                    runOnUiThread { detTv.text = "اندازه‌گیری $i از ۳ … (صدا خودکار تنظیم می‌شود)" }
                    try {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, (maxV * frac).roundToInt().coerceIn(1, maxV), 0)
                    } catch (e: Exception) { }
                    lastFrac = frac
                    val r = try { Sonar.measure(this, temp) } catch (e: Exception) { Sonar.failed("خطا: ${e.javaClass.simpleName}") }
                    results.add(r)
                    if (r.ok) {
                        if (r.clipped) frac = max(0.3f, frac - 0.2f)
                        else if (r.snr < 10f) frac = min(1f, frac + 0.15f)
                    } else if (r.msg.startsWith("صدای ارسالی")) {
                        frac = min(1f, frac + 0.2f)
                    }
                }
            } finally {
                try { am.setStreamVolume(AudioManager.STREAM_MUSIC, oldV, 0) } catch (e: Exception) { }
            }
            runOnUiThread { show(results, forCal, known, temp, lastFrac); busy = false }
        }.start()
    }

    private fun show(results: List<Sonar.Result>, forCal: Boolean, known: Float?, temp: Float, vol: Float) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val oks = results.filter { it.ok }
        if (oks.isEmpty()) {
            val m = results.lastOrNull()?.msg ?: "نتیجه‌ای نیست"
            resTv.text = "—"
            resTv.setTextColor(Color.rgb(180, 0, 0))
            detTv.text = "❌ $m"
            logBuf.append("$stamp [FAIL] $m\n")
            Diag.log("SONAR", m)
            return
        }
        val raws = oks.map { it.rawM }.sorted()
        val n = raws.size
        val med = if (n % 2 == 1) raws[n / 2] else (raws[n / 2 - 1] + raws[n / 2]) / 2f
        val spread = raws.last() - raws.first()
        val minSnr = oks.minOf { it.snr }
        val anyClip = oks.any { it.clipped }
        val first = oks[0]
        var offset = prefs.getFloat("offset", 0f)
        var calibrated = prefs.getBoolean("calibrated", false)
        val sb = StringBuilder()

        if (forCal && known != null) {
            val newOff = known / 100f - med
            if (newOff < -0.10f || newOff > 0.25f) {
                resTv.text = "—"
                resTv.setTextColor(Color.rgb(180, 0, 0))
                detTv.text = "❌ کالیبراسیون رد شد: مقدار خام ${"%.1f".format(med * 100f)} cm با فاصله‌ی واردشده (${known.toInt()} cm) جور نیست. " +
                    "فاصله را به سانتی‌متر وارد کنید، لبه‌ی پایین گوشی را عمود روبه‌روی دیوار صاف بگیرید و جلوی بلندگو و میکروفون را نپوشانید."
                logBuf.append("$stamp [CAL-REJECT] raw=${"%.2f".format(med * 100f)}cm known=${known}cm\n")
                return
            }
            if (spread > 0.03f) {
                resTv.text = "—"
                resTv.setTextColor(Color.rgb(180, 0, 0))
                detTv.text = "❌ کالیبراسیون رد شد: اندازه‌گیری‌ها پایدار نبودند (پراکندگی ${"%.1f".format(spread * 100f)} cm). گوشی را روی سطح ثابت بگذارید و دوباره امتحان کنید."
                logBuf.append("$stamp [CAL-REJECT] spread=${"%.2f".format(spread * 100f)}cm\n")
                return
            }
            offset = newOff
            calibrated = true
            prefs.edit().putFloat("offset", offset).putBoolean("calibrated", true).apply()
            sb.append("✅ کالیبره شد؛ جبران = ${"%.1f".format(offset * 100f)} cm\n")
        }

        val dist = med + offset
        val verdict: String
        val color: Int
        if (n >= 2 && spread <= 0.01f && minSnr >= 15f) {
            verdict = "✅ قابل‌اعتماد"; color = Color.rgb(0, 120, 0)
        } else if (spread <= 0.03f && minSnr >= 8f) {
            verdict = "⚠ متوسط"; color = Color.rgb(200, 120, 0)
        } else {
            verdict = "❌ نامطمئن"; color = Color.rgb(180, 0, 0)
        }
        resTv.text = "%.1f cm".format(dist * 100f)
        resTv.setTextColor(color)
        sb.append("وضعیت: $verdict\n")
        sb.append("پراکندگی $n اندازه‌گیری: ${"%.1f".format(spread * 100f)} cm ، کمترین SNR: ${"%.0f".format(minSnr)} ، صدای خودکار: ${(vol * 100).toInt()}٪\n")

        if (first.peaks.size >= 2) {
            sb.append("پژواک‌های دیده‌شده (فاصله × قدرت نسبت به نویز): ")
            var k = 0
            while (k + 1 < first.peaks.size) {
                sb.append("${"%.0f".format((first.peaks[k] + offset) * 100f)}cm×${"%.0f".format(first.peaks[k + 1])}  ")
                k += 2
            }
            sb.append("\n")
        }
        if (!calibrated) sb.append("• هنوز کالیبره نشده؛ برای دقت، یک بار با فاصله‌ی واقعی (۴۰ تا ۵۰۰ cm) کالیبره کنید.\n")
        if (n < 3) sb.append("• فقط $n از ۳ اندازه‌گیری موفق بود.\n")
        if (spread > 0.03f) sb.append("• نتیجه‌ها با هم فرق دارند: گوشی را روی سطح ثابت بگذارید و محیط را ساکت کنید.\n")
        if (minSnr < 8f) sb.append("• سیگنال ضعیف است: نزدیک‌تر شوید، دیوار صاف‌تر انتخاب کنید و جلوی بلندگو و میکروفون باز باشد.\n")
        if (anyClip) sb.append("• صدا اشباع شد؛ اپ صدا را کم کرد، دوباره اندازه بگیرید.\n")
        if (med < 0.15f) sb.append("• پژواک خیلی نزدیک است؛ حداقل ۴۰ cm از دیوار فاصله بگیرید.\n")
        if (first.strongestRawM - first.rawM > 0.05f) {
            sb.append("• چند بازتاب هست؛ نزدیک‌ترین جسم نشان داده شد و قوی‌ترین بازتاب ${"%.1f".format((first.strongestRawM + offset) * 100f)} cm است.\n")
        }
        if (temp < 0f || temp > 40f) sb.append("• دمای واردشده غیرعادی است؛ دمای واقعی اتاق را وارد کنید.\n")
        detTv.text = sb.toString()

        logBuf.append(
            "$stamp raws=${raws.joinToString { "%.2f".format(it * 100f) }}cm offset=${"%.2f".format(offset * 100f)}cm " +
                "spread=${"%.2f".format(spread * 100f)}cm minSnr=${"%.1f".format(minSnr)} vol=${(vol * 100).toInt()}% " +
                "peaks=${first.peaks.toList().chunked(2).joinToString(" ") { "%.1fcm×%.0f".format(it[0] * 100f, it[1]) }} " +
                "clip=$anyClip T=${temp}C src=${first.source} verdict=$verdict${if (forCal) " [کالیبره]" else ""}\n"
        )
        Diag.log("SONAR", "dist=${"%.1f".format(dist * 100f)}cm spread=${"%.1f".format(spread * 100f)}cm $verdict")
    }

    private fun buildReport(): String =
        "=== گزارش سونار 3scan ===\n" +
            "جبران کالیبراسیون ذخیره‌شده: ${"%.1f".format(prefs.getFloat("offset", 0f) * 100f)} cm " +
            "(کالیبره: ${prefs.getBoolean("calibrated", false)})\n\n" +
            SensorInfo.full(this) + "\n--- اندازه‌گیری‌ها ---\n" + logBuf.toString()

    private fun showText(title: String, body: String) {
        val tv = TextView(this).apply { text = body; textSize = 12f; setPadding(dp(12), dp(8), dp(12), dp(8)); setTextIsSelectable(true) }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("اشتراک") { _, _ ->
                val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, body) }
                startActivity(Intent.createChooser(i, "اشتراک"))
            }
            .setNegativeButton("بستن", null)
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            measure(pendingCal)
        } else {
            Toast.makeText(this, "بدون مجوز میکروفون سونار کار نمی‌کند", Toast.LENGTH_LONG).show()
        }
    }
}
