package com.scan3.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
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

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(32), dp(16), dp(16))
        }
        col.addView(text("سونار-متر (اندازه‌گیری فاصله با صدا)", 18f, Color.BLACK))
        col.addView(text(
            "لبه‌ی پایین گوشی (محل شارژر) را رو به دیوار و عمود بر آن بگیرید، گوشی را ثابت نگه دارید و صدای رسانه را حدود ۷۰٪ بگذارید. " +
                "هر اندازه‌گیری ۸ صدای کوتاه می‌فرستد. برد مؤثر حدود ۴ تا ۵ متر.", 13f, Color.DKGRAY))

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
            hint = "برای کالیبره: فاصله‌ی واقعی تا دیوار (cm)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        col.addView(tempEt)
        col.addView(knownEt)

        col.addView(button("اندازه‌گیری") { measure(false) })
        col.addView(button("کالیبره (با فاصله‌ی واقعی بالا)") { measure(true) })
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
        if (forCal && (known == null || known <= 0f)) {
            Toast.makeText(this, "فاصله‌ی واقعی را بر حسب سانتی‌متر وارد کنید", Toast.LENGTH_LONG).show()
            return
        }
        busy = true
        resTv.text = "…"
        detTv.text = "در حال ارسال صدا و پردازش (حدود ۳ ثانیه)"
        Thread {
            val r = try { Sonar.measure(this, temp) } catch (e: Exception) { Sonar.failed("خطا: ${e.javaClass.simpleName}") }
            runOnUiThread { show(r, forCal, known, temp); busy = false }
        }.start()
    }

    private fun show(r: Sonar.Result, forCal: Boolean, known: Float?, temp: Float) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        if (!r.ok) {
            resTv.text = "—"
            detTv.text = r.msg
            logBuf.append("$stamp [FAIL] ${r.msg} (منبع: ${r.source})\n")
            Diag.log("SONAR", r.msg)
            return
        }
        var offset = prefs.getFloat("offset", 0f)
        if (forCal && known != null) {
            offset = known / 100f - r.rawM
            prefs.edit().putFloat("offset", offset).apply()
        }
        val dist = r.rawM + offset
        resTv.text = "%.1f cm".format(dist * 100f)
        val sb = StringBuilder()
        if (forCal) sb.append("کالیبره شد؛ جبران = ${"%.1f".format(offset * 100f)} cm\n")
        sb.append("نزدیک‌ترین بازتاب؛ فاصله‌ی خام: ${"%.1f".format(r.rawM * 100f)} cm\n")
        sb.append("قوی‌ترین بازتاب: ${"%.1f".format((r.strongestRawM + offset) * 100f)} cm\n")
        sb.append("کیفیت (SNR): ${"%.1f".format(r.snr)} ، pingهای معتبر: ${r.pingsUsed}/8\n")
        if (r.snr < 10f) sb.append("⚠ کیفیت پایین است؛ نزدیک‌تر یا عمودتر روی دیوار بگیرید.\n")
        if (r.clipped) sb.append("⚠ صدای ضبط‌شده اشباع شده؛ صدای رسانه را کم کنید.\n")
        if (known == null || !forCal) {
            if (offset == 0f) sb.append("هنوز کالیبره نشده؛ برای دقت سانتی‌متری یک بار کالیبره کنید.\n")
        }
        detTv.text = sb.toString()
        logBuf.append("$stamp raw=${"%.2f".format(r.rawM * 100f)}cm offset=${"%.2f".format(offset * 100f)}cm snr=${"%.1f".format(r.snr)} " +
            "pings=${r.pingsUsed} clip=${r.clipped} T=${temp}C src=${r.source}${if (forCal) " [کالیبره]" else ""}\n")
        Diag.log("SONAR", "dist=${"%.1f".format(dist * 100f)}cm snr=${"%.1f".format(r.snr)}")
    }

    private fun buildReport(): String =
        "=== گزارش سونار 3scan ===\n" +
            "جبران کالیبراسیون ذخیره‌شده: ${"%.1f".format(prefs.getFloat("offset", 0f) * 100f)} cm\n\n" +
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
