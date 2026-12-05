package com.scan3.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Acoustic ranging with the phone's own speaker + microphone.
 * Sends N linear chirps, matched-filters the recording, takes the direct speaker->mic arrival as time zero
 * and measures the delay of the nearest reliable echo (wall). Distance = c * delay / 2 (+ calibration offset).
 */
object Sonar {
    const val FS = 48000
    private const val F0 = 6000.0
    private const val F1 = 18000.0
    private const val DUR = 0.010
    private const val PING_SAMPLES = 4800
    private const val N_PINGS = 8
    private const val MAX_RANGE_M = 6.0
    private const val MIN_GAP = 60          // ignore echoes closer than ~10 cm (phone body / hand)

    class Result(
        val ok: Boolean,
        val rawM: Float,
        val strongestRawM: Float,
        val snr: Float,
        val directAmp: Float,
        val clipped: Boolean,
        val pingsUsed: Int,
        val source: String,
        val msg: String
    )

    private val M = (DUR * FS).toInt()
    private val refI = FloatArray(M)
    private val refQ = FloatArray(M)
    private val tx = ShortArray(M)

    init {
        val k = (F1 - F0) / DUR
        for (i in 0 until M) {
            val t = i.toDouble() / FS
            val ph = 2 * PI * (F0 * t + 0.5 * k * t * t)
            val w = 0.5 * (1 - cos(2 * PI * i / (M - 1)))
            refI[i] = (w * cos(ph)).toFloat()
            refQ[i] = (w * sin(ph)).toFloat()
            tx[i] = (w * cos(ph) * 0.85 * 32767).toInt().toShort()
        }
    }

    fun soundSpeed(tempC: Float) = 331.3f + 0.606f * tempC

    fun failed(msg: String) = fail(msg, "؟")

    private fun fail(msg: String, src: String) = Result(false, 0f, 0f, 0f, 0f, false, 0, src, msg)

    /** Blocking (~3 s). Call from a background thread. Needs RECORD_AUDIO permission. */
    fun measure(ctx: Context, tempC: Float): Result {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val unproc = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val src = if (unproc) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val srcName = if (unproc) "UNPROCESSED" else "VOICE_RECOGNITION"

        val recLen = (FS * 1.6).toInt()
        val minBuf = AudioRecord.getMinBufferSize(FS, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(src, FS, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, FS * 2))
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return fail("میکروفون باز نشد (مجوز داده نشده یا برنامه‌ی دیگری از آن استفاده می‌کند)", srcName)
        }

        val lead = 4800
        val buf = ShortArray(lead + N_PINGS * PING_SAMPLES + 4800)
        for (p in 0 until N_PINGS) System.arraycopy(tx, 0, buf, lead + p * PING_SAMPLES, M)

        val data = ShortArray(recLen)
        var track: AudioTrack? = null
        try {
            rec.startRecording()
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(FS)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(buf.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(buf, 0, buf.size)
            track.play()
            var got = 0
            while (got < recLen) {
                val n = rec.read(data, got, min(4096, recLen - got))
                if (n <= 0) break
                got += n
            }
            if (got < recLen) return fail("ضبط صدا ناقص ماند", srcName)
        } catch (e: Exception) {
            return fail("خطای صوتی: ${e.javaClass.simpleName}", srcName)
        } finally {
            try { rec.stop() } catch (e: Exception) { }
            rec.release()
            try { track?.stop() } catch (e: Exception) { }
            track?.release()
        }
        return analyze(data, tempC, srcName)
    }

    private fun analyze(d: ShortArray, tempC: Float, src: String): Result {
        val n = d.size
        var clip = false
        for (s in d) if (abs(s.toInt()) > 32000) { clip = true; break }
        val x = FloatArray(n) { d[it] / 32768f }
        var mean = 0f
        for (v in x) mean += v
        mean /= n
        for (i in 0 until n) x[i] -= mean

        val ne = n - M
        val env = FloatArray(ne)
        for (k in 0 until ne) {
            var a = 0f
            var b = 0f
            for (i in 0 until M) {
                val v = x[k + i]
                a += v * refI[i]
                b += v * refQ[i]
            }
            env[k] = sqrt(a * a + b * b)
        }

        var maxEnv = 0f
        for (v in env) if (v > maxEnv) maxEnv = v
        val med = env.copyOf().also { it.sort() }[ne / 2]
        if (maxEnv < 8f * med || maxEnv < 1e-4f) {
            return fail("صدای ارسالی شنیده نشد. صدای رسانه را زیاد کنید و جلوی بلندگو/میکروفون را نگیرید.", src)
        }

        var first = 0
        for (k in 0 until ne) if (env[k] > 0.5f * maxEnv) { first = k; break }
        var p = first
        for (k in first until min(ne, first + 40)) if (env[k] > env[p]) p = k

        val cs = soundSpeed(tempC)
        val w = (MAX_RANGE_M * 2 / cs * FS).toInt() + 20
        val sum = FloatArray(w)
        var used = 0
        var directSum = 0f
        for (pg in 0 until N_PINGS) {
            val c = p + pg * PING_SAMPLES
            val lo = max(0, c - 24)
            val hi = min(ne - 1, c + 24)
            if (hi <= lo) break
            var q = lo
            for (k in lo..hi) if (env[k] > env[q]) q = k
            if (q + w >= ne) break
            if (env[q] < 0.4f * env[p]) continue
            for (j in 0 until w) sum[j] += env[q + j]
            directSum += env[q]
            used++
        }
        if (used < 3) return fail("پژواک ثابت و تکرارشونده پیدا نشد (فقط $used ping معتبر).", src)

        val avg = FloatArray(w) { sum[it] / used }
        val directAmp = directSum / used

        val region = avg.copyOfRange(MIN_GAP, w)
        val noise = max(region.copyOf().also { it.sort() }[region.size / 2], 1e-9f)

        val cand = ArrayList<Int>()
        for (j in MIN_GAP + 6 until w - 7) {
            val v = avg[j]
            var isMax = true
            for (u in j - 6..j + 6) if (avg[u] > v) { isMax = false; break }
            if (isMax) cand.add(j)
        }
        if (cand.isEmpty()) return fail("اکوی قابل‌اعتماد پیدا نشد.", src)
        var emax = 0f
        for (j in cand) emax = max(emax, avg[j])
        val thr = max(6f * noise, 0.25f * emax)
        val nearJ = cand.firstOrNull { avg[it] >= thr } ?: return fail("اکوی قوی‌تر از نویز پیدا نشد؛ به دیوار نزدیک‌تر شوید یا صدا را بیشتر کنید.", src)
        val strongJ = cand.maxByOrNull { avg[it] } ?: nearJ

        fun refine(j: Int): Float {
            val a = avg[j - 1]
            val b = avg[j]
            val c = avg[j + 1]
            val den = a - 2 * b + c
            val dl = if (den != 0f) 0.5f * (a - c) / den else 0f
            return j + dl.coerceIn(-1f, 1f)
        }
        val rawNear = cs * (refine(nearJ) / FS) / 2f
        val rawStrong = cs * (refine(strongJ) / FS) / 2f
        return Result(true, rawNear, rawStrong, avg[nearJ] / noise, directAmp, clip, used, src, "")
    }
}
