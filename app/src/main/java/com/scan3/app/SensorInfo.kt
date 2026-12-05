package com.scan3.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.MicrophoneInfo
import android.os.Build

/** Honest inventory of what the phone really has (the Android "sensor count" includes many virtual sensors). */
object SensorInfo {

    private fun typeName(s: Sensor) = s.stringType.substringAfterLast('.')

    fun brief(ctx: Context): String {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val all = sm.getSensorList(Sensor.TYPE_ALL)
        val types = all.map { it.type }.distinct()
        fun has(t: Int) = all.any { it.type == t }
        fun yn(b: Boolean) = if (b) "دارد" else "ندارد"
        val sb = StringBuilder()
        sb.append("سنسورهای ثبت‌شده در اندروید: ${all.size} (نوع متمایز: ${types.size})\n")
        sb.append("شتاب‌سنج: ${yn(has(Sensor.TYPE_ACCELEROMETER))} ، ژیروسکوپ: ${yn(has(Sensor.TYPE_GYROSCOPE))} ، قطب‌نما: ${yn(has(Sensor.TYPE_MAGNETIC_FIELD))}\n")
        sb.append("فشارسنج: ${yn(has(Sensor.TYPE_PRESSURE))} ، نور: ${yn(has(Sensor.TYPE_LIGHT))} ، مجاورت: ${yn(has(Sensor.TYPE_PROXIMITY))}\n")
        val prox = all.firstOrNull { it.type == Sensor.TYPE_PROXIMITY }
        if (prox != null) sb.append("برد سنسور مجاورت: ${prox.maximumRange} cm (فقط نزدیک/دور، نه فاصله‌سنج)\n")
        sb.append("سنسور فاصله‌سنج واقعی (ToF/لیدار): ندارد (در فهرست سنسورهای اندروید نیست)\n")
        return sb.toString()
    }

    fun mics(ctx: Context): String {
        val sb = StringBuilder()
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val list = am.microphones
                sb.append("میکروفون‌ها: ${list.size}\n")
                for (m in list) {
                    val loc = when (m.location) {
                        MicrophoneInfo.LOCATION_MAINBODY -> "بدنه"
                        MicrophoneInfo.LOCATION_MAINBODY_MOVABLE -> "بدنه (متحرک)"
                        MicrophoneInfo.LOCATION_PERIPHERAL -> "خارجی"
                        else -> "نامشخص"
                    }
                    var fr = ""
                    try {
                        val resp = m.frequencyResponse
                        if (resp.isNotEmpty()) {
                            var lo = Float.MAX_VALUE
                            var hi = 0f
                            for (p in resp) { if (p.first < lo) lo = p.first; if (p.first > hi) hi = p.first }
                            fr = " | پاسخ فرکانسی ${lo.toInt()}–${hi.toInt()} Hz"
                        }
                    } catch (e: Exception) { }
                    sb.append("- ${m.description} | $loc$fr\n")
                }
            } catch (e: Exception) {
                sb.append("میکروفون‌ها: اطلاعات در دسترس نیست (${e.javaClass.simpleName})\n")
            }
        } else {
            sb.append("میکروفون‌ها: اطلاعات در این نسخه‌ی اندروید در دسترس نیست\n")
        }
        return sb.toString()
    }

    fun full(ctx: Context): String {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sb = StringBuilder(brief(ctx))
        sb.append('\n').append(mics(ctx)).append("\n--- فهرست کامل سنسورها ---\n")
        for (s in sm.getSensorList(Sensor.TYPE_ALL)) {
            sb.append("- ${s.name} | ${typeName(s)} | ${s.vendor}${if (s.isWakeUpSensor) " | wake-up" else ""}\n")
        }
        return sb.toString()
    }
}
