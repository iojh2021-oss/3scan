package com.scan3.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.text.InputType
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * ARCore-free scanning for phones without gyroscope / depth sensor (e.g. Galaxy A05s):
 *  1) AI monocular depth (Depth Anything V2 via ONNX Runtime) on a frozen camera frame,
 *  2) geometric ruler: accelerometer tilt + camera height + lens focal length -> distance to floor points, object height.
 * The two are combined: floor points known from geometry give the metric scale of the AI depth map.
 */
class DepthActivity : Activity(), OverlayView.TapListener {

    private lateinit var stage: AspectLayout
    private lateinit var texture: TextureView
    private lateinit var overlay: OverlayView
    private lateinit var infoTv: TextView
    private lateinit var btnFreeze: Button
    private lateinit var btnView: Button
    private lateinit var btnMode: Button
    private lateinit var prefs: SharedPreferences
    private lateinit var sm: SensorManager

    // camera
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var camDevice: CameraDevice? = null
    private var camSession: CameraCaptureSession? = null
    @Volatile private var opening = false
    private var previewSize: Size? = null
    private var baseF = 0.75f
    private var intr = Intrinsics(0.75f, 0.75f)
    private var camInfo = ""

    // accelerometer (low-pass filtered)
    private val gF = FloatArray(3)
    private var gInit = false
    private var shake = 0f
    private var lastLive = 0L

    // frozen frame state
    private var frozen = false
    private var frameId = 0
    private var frozenBmp: Bitmap? = null
    private var frozenG = floatArrayOf(0f, 1f, 0f)
    private var frozenShake = 0f
    private var depth: DepthMap? = null
    private var scale: DepthScale? = null
    private var scaleNote = ""
    private var depthBusy = false
    private var mode = 0
    private var pending: FloatArray? = null
    private var pendingHit: Geo.Floor? = null
    private var calibrating = false
    private val annots = ArrayList<Annot>()
    private val anchors = ArrayList<FloatArray>()      // [raw model value, true z-depth in metres]
    private val log = StringBuilder()

    private val modeNames = arrayOf(
        "حالت: نقطه‌ی کف", "حالت: دو نقطه‌ی کف", "حالت: ارتفاع جسم", "حالت: دو نقطه (AI)", "حالت: مقیاس عمق"
    )
    private val modeHints = arrayOf(
        "نقطه‌ای را روی کف لمس کنید (جایی که جسم یا دیوار به کف می‌رسد).",
        "دو نقطه‌ی روی کف را به‌ترتیب لمس کنید.",
        "اول پایه‌ی جسم روی کف، بعد بالای همان جسم را لمس کنید.",
        "دو نقطه‌ی دلخواه را لمس کنید (اول «تخمین عمق» را بزنید).",
        "چند نقطه‌ی روی کف را لمس کنید تا مقیاس عمق AI اصلاح شود."
    )

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun heightM() = prefs.getFloat("height", 1.30f)

    private fun fmt(m: Float): String = if (m < 1f) "${"%.0f".format(m * 100f)} cm" else "${"%.2f".format(m)} m"
    private fun pct(e: Float) = "±${(e * 100f).roundToInt()}٪"
    private fun dist3(a: FloatArray, b: FloatArray): Float {
        val x = a[0] - b[0]; val y = a[1] - b[1]; val z = a[2] - b[2]
        return sqrt(x * x + y * y + z * z)
    }

    /** Persian/Arabic digits and separators -> ASCII so toFloatOrNull works. */
    private fun normDigits(s: String): String {
        val sb = StringBuilder()
        for (ch in s.trim()) {
            when {
                ch in '۰'..'۹' -> sb.append('0' + (ch - '۰'))
                ch in '٠'..'٩' -> sb.append('0' + (ch - '٠'))
                ch == '٫' || ch == '،' || ch == ',' -> sb.append('.')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ UI
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("depth", MODE_PRIVATE)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        infoTv = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f
            setBackgroundColor(Color.rgb(28, 28, 28))
            setPadding(dp(8), dp(6), dp(8), dp(4))
            minLines = 3
        }
        stage = AspectLayout(this)
        texture = TextureView(this)
        texture.surfaceTextureListener = texListener
        overlay = OverlayView(this)
        overlay.tapListener = this
        stage.addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stage.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val holder = FrameLayout(this)
        holder.addView(stage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))

        btnFreeze = btn("ثابت‌کردن تصویر") { toggleFreeze() }
        btnView = btn("نما: تصویر") { cycleView() }
        btnMode = btn(modeNames[0]) { cycleMode() }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(28, 28, 28))
            addView(row(btnFreeze, btn("تخمین عمق (AI)") { runDepth() }, btnView))
            addView(row(btnMode, btn("پاک‌کردن نقاط") { clearAnnots() }, btn("ذخیره") { save() }))
            addView(row(btn("نقشه از بالا") { showTopDown() }, btn("تنظیمات") { showSettings() }))
        }
        root.addView(infoTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(holder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        setInfo("در حال راه‌اندازی دوربین…")
    }

    private fun btn(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; textSize = 12f; isAllCaps = false
        minHeight = 0; minimumHeight = 0
        setPadding(dp(2), dp(8), dp(2), dp(8))
        setOnClickListener { onClick() }
    }

    private fun row(vararg b: Button): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for (x in b) addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun setInfo(s: String) = runOnUiThread { infoTv.text = s }

    // ------------------------------------------------------------------ lifecycle
    override fun onResume() {
        super.onResume()
        startThread()
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (acc == null) setInfo("این گوشی شتاب‌سنج ندارد؛ اندازه‌گیری هندسی ممکن نیست.")
        else sm.registerListener(accListener, acc, SensorManager.SENSOR_DELAY_GAME)
        if (texture.isAvailable) openCamera()
    }

    override fun onPause() {
        sm.unregisterListener(accListener)
        closeCamera()
        stopThread()
        super.onPause()
    }

    override fun onDestroy() {
        DepthModel.release()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 10) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) openCamera()
            else setInfo("بدون مجوز دوربین این بخش کار نمی‌کند.")
        }
    }

    // ------------------------------------------------------------------ Camera2 (no ARCore)
    private val texListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) { openCamera() }
        override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
        override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { closeCamera(); return true }
        override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
    }

    private fun startThread() {
        if (camThread != null) return
        val t = HandlerThread("scan3-cam")
        t.start()
        camThread = t
        camHandler = Handler(t.looper)
    }

    private fun stopThread() {
        camThread?.quitSafely()
        camThread = null
        camHandler = null
    }

    private fun pickSize(sizes: Array<Size>, ar: Float): Size {
        val cands = sizes.filter { max(it.width, it.height) <= 1280 && min(it.width, it.height) >= 240 }
        val good = cands.filter { abs(max(it.width, it.height).toFloat() / min(it.width, it.height) - ar) < 0.03f }
        val list = if (good.isNotEmpty()) good else if (cands.isNotEmpty()) cands else sizes.toList()
        return list.maxByOrNull { it.width.toLong() * it.height } ?: sizes[0]
    }

    private fun openCamera() {
        if (camDevice != null || opening) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 10)
            return
        }
        startThread()
        try {
            val mgr = getSystemService(CAMERA_SERVICE) as CameraManager
            var id: String? = null
            for (cid in mgr.cameraIdList) {
                val c = mgr.getCameraCharacteristics(cid)
                if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) { id = cid; break }
            }
            if (id == null) { setInfo("دوربین پشت پیدا نشد."); return }
            val ch = mgr.getCameraCharacteristics(id)
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java)
            if (sizes == null || sizes.isEmpty()) { setInfo("اندازه‌ی پیش‌نمایش دوربین در دسترس نیست."); return }
            val active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val ar = if (active != null) max(active.width(), active.height()).toFloat() / min(active.width(), active.height()) else 4f / 3f
            val ps = pickSize(sizes, ar)
            previewSize = ps
            val longPx = max(ps.width, ps.height)
            val shortPx = min(ps.width, ps.height)
            val aspect = shortPx.toFloat() / longPx

            val phys = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val fl = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            var src = "تخمینی (اطلاعات لنز در دسترس نیست)"
            baseF = 0.75f
            if (phys != null && fl != null && fl.isNotEmpty()) {
                val longMm = max(phys.width, phys.height)
                if (longMm > 0f && fl[0] > 0f) { baseF = fl[0] / longMm; src = "از مشخصات دوربین" }
            }
            intr = Intrinsics(baseF * prefs.getFloat("fscale", 1f), aspect)
            camInfo = "پیش‌نمایش ${ps.width}×${ps.height} | f=${"%.3f".format(intr.f)} (طول ضلع بلند) $src | زاویه‌ی دید ضلع بلند ≈ ${"%.0f".format(intr.fovLongDeg())}°"
            stage.setAspect(shortPx, longPx)

            opening = true
            mgr.openCamera(id, stateCb, camHandler)
        } catch (e: SecurityException) {
            opening = false
            setInfo("مجوز دوربین داده نشده است.")
        } catch (e: Exception) {
            opening = false
            setInfo("خطا در باز کردن دوربین: ${e.javaClass.simpleName}")
        }
    }

    private val stateCb = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) { opening = false; camDevice = camera; startPreview() }
        override fun onDisconnected(camera: CameraDevice) { opening = false; camera.close(); camDevice = null }
        override fun onError(camera: CameraDevice, error: Int) {
            opening = false; camera.close(); camDevice = null
            setInfo("خطای دوربین (کد $error)")
        }
    }

    @Suppress("DEPRECATION")
    private fun startPreview() {
        try {
            val tex = texture.surfaceTexture ?: return
            val ps = previewSize ?: return
            val dev = camDevice ?: return
            tex.setDefaultBufferSize(ps.width, ps.height)
            val surface = Surface(tex)
            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            req.addTarget(surface)
            req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            dev.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (camDevice == null) return
                    camSession = s
                    try { s.setRepeatingRequest(req.build(), null, camHandler) } catch (e: Exception) { setInfo("خطای پیش‌نمایش: ${e.javaClass.simpleName}") }
                    if (!frozen) setInfo("$camInfo\nدوربین را به سمت کف/دیوار بگیرید؛ «ثابت‌کردن تصویر» را بزنید.")
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { setInfo("راه‌اندازی پیش‌نمایش ناموفق بود.") }
            }, camHandler)
        } catch (e: Exception) {
            setInfo("خطا در پیش‌نمایش: ${e.javaClass.simpleName}")
        }
    }

    private fun closeCamera() {
        try { camSession?.close() } catch (e: Exception) { }
        camSession = null
        try { camDevice?.close() } catch (e: Exception) { }
        camDevice = null
        opening = false
    }

    // ------------------------------------------------------------------ accelerometer / live ruler
    private val accListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val a = e.values
            if (!gInit) { gF[0] = a[0]; gF[1] = a[1]; gF[2] = a[2]; gInit = true }
            else for (i in 0..2) gF[i] += 0.15f * (a[i] - gF[i])
            val m = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
            shake = shake * 0.9f + 0.1f * abs(m - 9.81f)
            val now = System.currentTimeMillis()
            if (!frozen && now - lastLive > 120) { lastLive = now; updateLive() }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun updateLive() {
        val g = Geo.norm3(gF)
        val q = FloatArray(3)
        intr.ray(0.5f, 0.5f, q)
        val s = Geo.dot(q, g) / Geo.len(q)
        val depress = Math.toDegrees(asin((-s).toDouble().coerceIn(-1.0, 1.0)))
        val h = heightM()
        val fh = Geo.floorHit(q, g, h)
        val sb = StringBuilder()
        sb.append("شیب دوربین: ${"%.0f".format(abs(depress))}° ${if (depress >= 0) "رو به پایین" else "رو به بالا"}")
        if (shake > 0.5f) sb.append("  ⚠ گوشی تکان می‌خورد")
        sb.append("\nارتفاع دوربین از کف: ${"%.0f".format(h * 100f)} cm (از تنظیمات عوض کنید)")
        sb.append("\n").append(DepthModel.status(this))
        infoTv.text = sb.toString()
        overlay.liveText = if (fh != null) "کف: افقی ${fmt(fh.horiz)}\nمستقیم ${fmt(fh.range)}  ${pct(fh.relErr)}" else "گوشی را رو به پایین بگیرید"
        overlay.postInvalidate()
    }

    // ------------------------------------------------------------------ freeze / modes
    private fun toggleFreeze() { if (frozen) unfreeze() else freeze() }

    private fun freeze(): Boolean {
        if (previewSize == null || !texture.isAvailable) { toast("دوربین هنوز آماده نیست"); return false }
        if (!gInit) { toast("شتاب‌سنج داده‌ای نداده است"); return false }
        val bw = 480
        val bh = (bw / intr.aspect).roundToInt()
        val bmp: Bitmap? = texture.getBitmap(bw, bh)
        if (bmp == null) { toast("گرفتن تصویر ناموفق بود"); return false }
        frameId++
        frozenBmp = bmp
        frozenG = Geo.norm3(gF)
        frozenShake = shake
        frozen = true
        depth = null; scale = null; scaleNote = ""
        anchors.clear(); annots.clear(); pending = null; pendingHit = null
        overlay.depthBmp = null
        overlay.viewMode = 0
        overlay.annots = ArrayList()
        overlay.pending = null
        overlay.frozen = bmp
        btnFreeze.text = "ادامه (پخش زنده)"
        btnView.text = "نما: تصویر"
        setInfo(freezeInfo())
        overlay.postInvalidate()
        return true
    }

    private fun unfreeze() {
        frameId++
        frozen = false
        frozenBmp = null; depth = null; scale = null
        anchors.clear(); annots.clear(); pending = null; pendingHit = null; calibrating = false
        overlay.frozen = null; overlay.depthBmp = null; overlay.annots = ArrayList(); overlay.pending = null; overlay.viewMode = 0
        btnFreeze.text = "ثابت‌کردن تصویر"
        btnView.text = "نما: تصویر"
        overlay.postInvalidate()
    }

    private fun freezeInfo(): String {
        val s = StringBuilder()
        val q = FloatArray(3)
        intr.ray(0.5f, 0.5f, q)
        val dep = Math.toDegrees(asin((-Geo.dot(q, frozenG) / Geo.len(q)).toDouble().coerceIn(-1.0, 1.0)))
        s.append("تصویر ثابت شد | شیب ${"%.0f".format(dep)}° | ارتفاع دوربین ${"%.0f".format(heightM() * 100f)} cm\n")
        if (frozenShake > 0.5f) s.append("⚠ هنگام ثابت‌کردن گوشی تکان می‌خورد؛ زاویه‌ی شیب ممکن است خطا داشته باشد.\n")
        s.append(modeHints[mode])
        return s.toString()
    }

    private fun cycleMode() {
        mode = (mode + 1) % modeNames.size
        btnMode.text = modeNames[mode]
        pending = null; pendingHit = null; overlay.pending = null
        overlay.postInvalidate()
        if (frozen) setInfo(freezeInfo()) else toast(modeHints[mode])
    }

    private fun cycleView() {
        if (!frozen) { toast("اول تصویر را ثابت کنید"); return }
        if (overlay.depthBmp == null) { toast("اول «تخمین عمق (AI)» را اجرا کنید"); return }
        overlay.viewMode = (overlay.viewMode + 1) % 3
        btnView.text = when (overlay.viewMode) { 1 -> "نما: تصویر+عمق"; 2 -> "نما: فقط عمق"; else -> "نما: تصویر" }
        overlay.postInvalidate()
    }

    private fun clearAnnots() {
        annots.clear(); pending = null; pendingHit = null; anchors.clear(); calibrating = false
        overlay.annots = ArrayList(); overlay.pending = null
        if (depth != null) recomputeScale()
        overlay.postInvalidate()
    }

    private fun addAnnot(a: Annot) {
        annots.add(a)
        overlay.annots = ArrayList(annots)
        overlay.postInvalidate()
    }

    // ------------------------------------------------------------------ taps -> measurements
    private fun aiZ(u: Float, v: Float): Float? {
        val dm = depth ?: return null
        val sc = scale ?: return null
        val z = sc.z(dm.sample(u, v))
        return if (z in 0.1f..40f) z else null
    }

    override fun onTap(u: Float, v: Float) {
        if (!frozen) return
        val g = frozenG
        val h = heightM()
        val q = FloatArray(3)
        intr.ray(u, v, q)

        if (calibrating) { calibrating = false; calibrateHeightAt(q, g); return }

        when (mode) {
            0 -> {
                val fh = Geo.floorHit(q, g, h)
                val sb = StringBuilder()
                if (fh != null) {
                    sb.append("افقی ${fmt(fh.horiz)}\nمستقیم ${fmt(fh.range)}  ${pct(fh.relErr)}")
                    note("کف: افقی=${fmt(fh.horiz)} مستقیم=${fmt(fh.range)} ${pct(fh.relErr)}")
                } else sb.append("این نقطه روی کف نیست\n(بالای افق یا خیلی دور)")
                val z = aiZ(u, v)
                if (z != null) { sb.append("\nAI: ${fmt(z * Geo.len(q))}"); note("AI مستقیم=${fmt(z * Geo.len(q))}") }
                addAnnot(Annot(u, v, 0f, 0f, false, sb.toString()))
            }
            1 -> {
                val p0 = pending
                if (p0 == null) {
                    pending = floatArrayOf(u, v); overlay.pending = pending; overlay.postInvalidate()
                    setInfo("نقطه‌ی دوم را لمس کنید.")
                } else {
                    val q0 = FloatArray(3)
                    intr.ray(p0[0], p0[1], q0)
                    val a = Geo.floorHit(q0, g, h)
                    val b = Geo.floorHit(q, g, h)
                    pending = null; overlay.pending = null
                    if (a == null || b == null) { toast("هر دو نقطه باید روی کف باشند"); overlay.postInvalidate(); return }
                    val d = dist3(a.p, b.p)
                    val e = max(a.relErr, b.relErr)
                    addAnnot(Annot(p0[0], p0[1], u, v, true, "${fmt(d)}  ${pct(e)}"))
                    note("فاصله‌ی دو نقطه‌ی کف=${fmt(d)} ${pct(e)}")
                    setInfo(freezeInfo())
                }
            }
            2 -> {
                val p0 = pending
                if (p0 == null) {
                    val fh = Geo.floorHit(q, g, h)
                    if (fh == null) { toast("نقطه‌ی اول (پایه‌ی جسم) باید روی کف باشد"); return }
                    pending = floatArrayOf(u, v); pendingHit = fh; overlay.pending = pending; overlay.postInvalidate()
                    setInfo("حالا بالای همان جسم را لمس کنید.")
                } else {
                    val base = pendingHit
                    pending = null; pendingHit = null; overlay.pending = null
                    val top = if (base != null) Geo.heightAbove(base.p, q, g) else null
                    if (base == null || top == null) { toast("اندازه‌گیری ارتفاع ممکن نشد"); overlay.postInvalidate(); return }
                    addAnnot(Annot(p0[0], p0[1], u, v, true, "ارتفاع ${fmt(top)}  ${pct(base.relErr)}"))
                    note("ارتفاع جسم=${fmt(top)} ${pct(base.relErr)}")
                    setInfo(freezeInfo())
                }
            }
            3 -> {
                if (depth == null) { toast("اول «تخمین عمق (AI)» را اجرا کنید"); return }
                val z = aiZ(u, v)
                if (z == null) { toast("برای این نقطه عمق متری در دسترس نیست (مقیاس عمق را تنظیم کنید)"); return }
                val p = floatArrayOf(q[0] * z, q[1] * z, q[2] * z)
                val hy = Geo.dot(p, g) + h
                val p0 = pending
                if (p0 == null) {
                    pending = floatArrayOf(u, v); pendingHit = Geo.Floor(z, p, 0f, 0f, 0f); overlay.pending = pending; overlay.postInvalidate()
                    setInfo("نقطه‌ی ۱: فاصله ${fmt(z * Geo.len(q))} ، ارتفاع از کف ${fmt(max(0f, hy))}\nنقطه‌ی دوم را لمس کنید.")
                } else {
                    val first = pendingHit
                    pending = null; pendingHit = null; overlay.pending = null
                    if (first == null) return
                    val d = dist3(first.p, p)
                    addAnnot(Annot(p0[0], p0[1], u, v, true, "AI: ${fmt(d)}"))
                    note("AI فاصله‌ی دو نقطه=${fmt(d)}")
                    setInfo(freezeInfo())
                }
            }
            else -> {
                val dm = depth
                if (dm == null) { toast("اول «تخمین عمق (AI)» را اجرا کنید"); return }
                val fh = Geo.floorHit(q, g, h)
                if (fh == null) { toast("این نقطه روی کف نیست"); return }
                anchors.add(floatArrayOf(dm.sample(u, v), fh.z))
                addAnnot(Annot(u, v, 0f, 0f, false, "مقیاس ${anchors.size}"))
                recomputeScale()
                setInfo(scaleNote)
            }
        }
    }

    private fun note(s: String) {
        log.append(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())).append(' ').append(s).append('\n')
        Diag.log("DEPTH", s)
    }

    // ------------------------------------------------------------------ AI depth
    private fun runDepth() {
        if (depthBusy) return
        if (!frozen && !freeze()) return
        if (!DepthModel.hasModel(this)) { askForModel(); return }
        val bmp = frozenBmp ?: return
        val id = frameId
        depthBusy = true
        setInfo("در حال تخمین عمق با هوش مصنوعی… (چند ثانیه؛ در اولین بار بیشتر)")
        val quality = prefs.getInt("quality", 1)
        Thread {
            val dm = DepthModel.run(this, bmp, quality)
            runOnUiThread {
                depthBusy = false
                if (id != frameId || !frozen) return@runOnUiThread
                if (dm == null) {
                    setInfo("❌ ${DepthModel.lastError}")
                    return@runOnUiThread
                }
                depth = dm
                recomputeScale()
                overlay.viewMode = 1
                btnView.text = "نما: تصویر+عمق"
                setInfo("عمق آماده شد (${"%.0f".format(DepthModel.lastMs)} ms، ورودی ${DepthModel.lastInput})\n$scaleNote")
            }
        }.start()
    }

    private fun askForModel() {
        AlertDialog.Builder(this)
            .setTitle("مدل عمق نصب نیست")
            .setMessage(
                "فایل ONNX مدل Depth Anything V2 Small را دانلود و انتخاب کنید:\n" +
                    "Hugging Face ← onnx-community/depth-anything-v2-small ← onnx/model_quantized.onnx (حدود ۲۷ MB)\n\n" +
                    "اندازه‌گیری هندسیِ کف (بدون AI) همین حالا هم کار می‌کند."
            )
            .setPositiveButton("انتخاب فایل") { _, _ -> pickModel() }
            .setNegativeButton("بعداً", null)
            .show()
    }

    private fun pickModel() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
        try { startActivityForResult(i, 21) } catch (e: Exception) { toast("برنامه‌ی انتخاب فایل پیدا نشد") }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 21 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            setInfo("در حال کپی مدل…")
            Thread {
                val msg = DepthModel.install(this, uri)
                runOnUiThread { setInfo(msg); toast(msg) }
            }.start()
        }
    }

    /** Collect floor pixels of the AI map (lower half, >= 15 degrees below the horizon) with their geometric z-depth. */
    private fun floorSamples(dm: DepthMap, g: FloatArray, h: Float, d: FloatArray, zg: FloatArray): Int {
        val q = FloatArray(3)
        var n = 0
        var y = (dm.h * 0.5f).toInt()
        while (y < dm.h) {
            var x = 0
            while (x < dm.w) {
                intr.ray((x + 0.5f) / dm.w, (y + 0.5f) / dm.h, q)
                val s = Geo.dot(q, g)
                val ql = Geo.len(q)
                if (s / ql < -0.26f && n < d.size) {
                    d[n] = dm.v[y * dm.w + x]
                    zg[n] = -h / s
                    n++
                }
                x += 3
            }
            y += 3
        }
        return n
    }

    private fun recomputeScale() {
        val dm = depth ?: return
        val h = heightM()
        scale = when {
            anchors.isNotEmpty() -> scaleFromAnchors(dm)
            prefs.getBoolean("autoscale", true) -> autoScale(dm, h)
            else -> { scaleNote = "مقیاس‌دهی خودکار خاموش است."; if (dm.metric) DepthScale(true, 1f, 0f, "خروجی مدل") else null }
        }
        if (scale == null && !dm.metric) {
            scaleNote += "\nعمق فعلاً نسبی است (رنگ‌ها فقط نزدیک/دور را نشان می‌دهند). گوشی را رو به پایین بگیرید تا کف دیده شود، یا در حالت «مقیاس عمق» چند نقطه‌ی کف را لمس کنید."
        }
        rebuildDepthBitmap()
    }

    private fun autoScale(dm: DepthMap, h: Float): DepthScale? {
        val d = FloatArray(6000)
        val zg = FloatArray(6000)
        val n = floorSamples(dm, frozenG, h, d, zg)
        if (n < 120) {
            scaleNote = "کف کافی در تصویر نیست (n=$n)؛ گوشی را بیشتر رو به پایین بگیرید."
            return if (dm.metric) DepthScale(true, 1f, 0f, "خروجی مدل (بدون اصلاح)") else null
        }
        if (dm.metric) {
            val r = FloatArray(n) { zg[it] / max(d[it], 1e-3f) }
            val k = Geo.median(r, n)
            if (k < 0.4f || k > 2.5f) {
                scaleNote = "اصلاح با کف رد شد (ضریب ${"%.2f".format(k)} غیرعادی است؛ ارتفاع دوربین یا نوع مدل را بررسی کنید)."
                return DepthScale(true, 1f, 0f, "خروجی مدل (بدون اصلاح)")
            }
            scaleNote = "مقیاس عمق با کف اصلاح شد: ضریب ${"%.2f".format(k)} (n=$n)."
            return DepthScale(true, k, 0f, "اصلاح با کف")
        }
        val inv = FloatArray(n) { 1f / zg[it] }
        val fit = Geo.fitAffine(d, inv, n)
        if (fit != null && fit[2] > 0.85f && fit[0] > 0f) {
            scaleNote = "عمق نسبی با کف متری شد: همبستگی ${"%.2f".format(fit[2])} (n=$n)."
            return DepthScale(false, fit[0], fit[1], "کف (خطی)")
        }
        val k = Geo.fitScale(d, inv, n)
        if (k == null) { scaleNote = "مقیاس‌دهی با کف ممکن نشد."; return null }
        scaleNote = "عمق نسبی با کف فقط مقیاس‌دهی شد (برازش خطی ضعیف بود، n=$n). دقت کمتر است."
        return DepthScale(false, k, 0f, "کف (مقیاس)")
    }

    private fun scaleFromAnchors(dm: DepthMap): DepthScale? {
        val n = anchors.size
        if (dm.metric) {
            val r = FloatArray(n) { anchors[it][1] / max(anchors[it][0], 1e-3f) }
            val k = Geo.median(r, n)
            scaleNote = "مقیاس با $n نقطه‌ی دستی: ضریب ${"%.2f".format(k)}."
            return DepthScale(true, k, 0f, "نقاط دستی")
        }
        val d = FloatArray(n) { anchors[it][0] }
        val inv = FloatArray(n) { 1f / anchors[it][1] }
        val fit = if (n >= 3) Geo.fitAffine(d, inv, n) else null
        if (fit != null && fit[2] > 0.9f && fit[0] > 0f) {
            scaleNote = "مقیاس با $n نقطه‌ی دستی (خطی، همبستگی ${"%.2f".format(fit[2])})."
            return DepthScale(false, fit[0], fit[1], "نقاط دستی (خطی)")
        }
        val k = Geo.fitScale(d, inv, n)
        if (k == null) { scaleNote = "نقاط دستی نامعتبرند."; return null }
        scaleNote = "مقیاس با $n نقطه‌ی دستی (فقط ضریب). برای دقت بهتر ≥۳ نقطه با فاصله‌های متفاوت بزنید."
        return DepthScale(false, k, 0f, "نقاط دستی (مقیاس)")
    }

    private fun rebuildDepthBitmap() {
        val dm = depth ?: return
        val sc = scale
        val w = dm.w
        val hh = dm.h
        val px = IntArray(w * hh)
        val lut = IntArray(256) { Color.HSVToColor(floatArrayOf(it / 255f * 240f, 1f, 1f)) }   // red = near ... blue = far
        if (sc != null) {
            val lo = ln(0.3f)
            val hi = ln(8f)
            for (i in 0 until w * hh) {
                val z = sc.z(dm.v[i])
                val t = ((ln(max(z, 0.05f)) - lo) / (hi - lo)).coerceIn(0f, 1f)
                px[i] = lut[(t * 255f).toInt()]
            }
        } else {
            val s = dm.v.copyOf()
            s.sort()
            val lo = s[(s.size * 0.02f).toInt()]
            val hi = s[min(s.size - 1, (s.size * 0.98f).toInt())]
            for (i in 0 until w * hh) {
                val t = 1f - ((dm.v[i] - lo) / max(hi - lo, 1e-6f)).coerceIn(0f, 1f)
                px[i] = lut[(t * 255f).toInt()]
            }
        }
        overlay.depthBmp = Bitmap.createBitmap(px, w, hh, Bitmap.Config.ARGB_8888)
        overlay.postInvalidate()
    }

    // ------------------------------------------------------------------ point cloud / map / save
    private class Cloud(val xyz: FloatArray, val gray: ByteArray, val count: Int)

    /** AI depth -> gravity-aligned cloud in metres (Y up, floor = 0, camera at (0,h,0) looking toward -Z). */
    private fun buildCloud(dm: DepthMap, sc: DepthScale, bmp: Bitmap, g: FloatArray, h: Float): Cloud {
        val fr = Geo.frame(g)
        val w = dm.w
        val hh = dm.h
        val z = FloatArray(w * hh) { sc.z(dm.v[it]) }
        val cap = (w / 2 + 1) * (hh / 2 + 1)
        val xyz = FloatArray(cap * 3)
        val gray = ByteArray(cap)
        var n = 0
        val q = FloatArray(3)
        val p = FloatArray(3)
        val o = FloatArray(3)
        val bw = bmp.width
        val bh = bmp.height
        var y = 0
        while (y < hh - 1) {
            var x = 0
            while (x < w - 1) {
                val zz = z[y * w + x]
                if (zz in 0.25f..12f) {
                    val zr = z[y * w + x + 1]
                    val zd = z[(y + 1) * w + x]
                    if (abs(zr - zz) < 0.08f * zz && abs(zd - zz) < 0.08f * zz) {      // drop "flying" edge pixels
                        val u = (x + 0.5f) / w
                        val v = (y + 0.5f) / hh
                        intr.ray(u, v, q)
                        p[0] = q[0] * zz; p[1] = q[1] * zz; p[2] = q[2] * zz
                        Geo.toWorld(p, fr, h, o)
                        xyz[3 * n] = o[0]; xyz[3 * n + 1] = o[1]; xyz[3 * n + 2] = o[2]
                        val c = bmp.getPixel((u * bw).toInt().coerceIn(0, bw - 1), (v * bh).toInt().coerceIn(0, bh - 1))
                        gray[n] = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)).toInt().toByte()
                        n++
                    }
                }
                x += 2
            }
            y += 2
        }
        return Cloud(xyz, gray, n)
    }

    private fun showTopDown() {
        val dm = depth
        val sc = scale
        val bmp = frozenBmp
        if (!frozen || dm == null || sc == null || bmp == null) { toast("اول «تخمین عمق (AI)» را اجرا کنید و مقیاس متری داشته باشید"); return }
        val c = buildCloud(dm, sc, bmp, frozenG, heightM())
        val seen = HashSet<Long>()
        val cells = ArrayList<Float>()
        val grid = Cfg.GRID
        for (i in 0 until c.count) {
            val y = c.xyz[3 * i + 1]
            if (y < 0.10f || y > 1.8f) continue                                   // obstacles between 10 cm and 1.8 m above the floor
            val cx = floor(c.xyz[3 * i] / grid).toInt()
            val cz = floor(c.xyz[3 * i + 2] / grid).toInt()
            val key = (cx.toLong() shl 32) xor (cz.toLong() and 0xFFFFFFFFL)
            if (seen.add(key)) { cells.add((cx + 0.5f) * grid); cells.add((cz + 0.5f) * grid) }
        }
        val map = SceneRenderer.MapState(0f, 0f, (-Math.PI / 2).toFloat(), cells.toFloatArray(), FloatArray(0))
        val mv = MiniMapView(this)
        mv.northLabel = "↑"
        mv.radiusM = 6f
        mv.update(map)
        mv.setOnClickListener {
            mv.radiusM = when (mv.radiusM) { 4f -> 8f; 8f -> 12f; else -> 4f }
            mv.update(map)
        }
        val frame = FrameLayout(this)
        frame.addView(mv, FrameLayout.LayoutParams(dp(300), dp(300), Gravity.CENTER))
        AlertDialog.Builder(this)
            .setTitle("نقشه از بالا (دوربین پایین‌ِ نقشه، جهت دید به سمت بالا)")
            .setView(frame)
            .setMessage("برای تغییر شعاع روی نقشه بزنید. فقط همین یک نما دیده می‌شود؛ پشت دیوارها و اجسام مجهول است.")
            .setPositiveButton("بستن", null)
            .show()
    }

    private fun save() {
        val bmp = frozenBmp
        if (!frozen || bmp == null) { toast("اول تصویر را ثابت کنید"); return }
        val dm = depth
        val sc = scale
        val db = overlay.depthBmp
        val g = frozenG
        val h = heightM()
        val report = buildReport()
        toast("در حال ذخیره…")
        Thread {
            try {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val sb = StringBuilder()
                sb.append(Storage.writePng(this, bmp, "depth_img_$stamp.png")).append('\n')
                if (db != null) sb.append(Storage.writePng(this, db, "depth_map_$stamp.png")).append('\n')
                var pts = 0
                if (dm != null && sc != null) {
                    val c = buildCloud(dm, sc, bmp, g, h)
                    pts = c.count
                    if (pts > 0) {
                        sb.append(Storage.writePly(
                            this, SceneRenderer.Snapshot(c.xyz, c.gray, c.count), "depth_$stamp.ply",
                            "3scan single-view AI depth; meters; Y up; floor y=0; camera at (0,h,0) looking toward -Z; scale is approximate"
                        )).append('\n')
                    }
                }
                sb.append(Storage.writeText(this, "depth_report_$stamp.txt", report))
                runOnUiThread {
                    AlertDialog.Builder(this).setTitle("ذخیره شد").setMessage("$sb\n\nنقاط ابر: $pts").setPositiveButton("باشه", null).show()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("خطا در ذخیره: ${e.message}") }
            }
        }.start()
    }

    // ------------------------------------------------------------------ settings / calibration / report
    private fun showSettings() {
        val quality = prefs.getInt("quality", 1)
        val items = arrayOf(
            "ارتفاع دوربین از کف: ${"%.0f".format(heightM() * 100f)} cm",
            "کالیبره‌ی ارتفاع با یک فاصله‌ی معلوم روی کف",
            "انتخاب فایل مدل عمق (.onnx)\n${DepthModel.status(this)}",
            "نوع خروجی مدل: ${if (DepthModel.isMetric(this)) "متری" else "نسبی"} (تغییر)",
            "کیفیت عمق: ${arrayOf("سریع", "معمولی", "دقیق")[quality.coerceIn(0, 2)]} (تغییر)",
            "مقیاس‌دهی خودکار با کف: ${if (prefs.getBoolean("autoscale", true)) "روشن" else "خاموش"} (تغییر)",
            "ضریب فاصله‌ی کانونی لنز: ${"%.0f".format(prefs.getFloat("fscale", 1f) * 100f)}٪",
            "حذف مدل نصب‌شده",
            "گزارش عیب‌یابی"
        )
        AlertDialog.Builder(this).setTitle("تنظیمات").setItems(items) { _, i ->
            when (i) {
                0 -> askNumber("ارتفاع دوربین از کف (سانتی‌متر)", "مثلاً 130", "%.0f".format(heightM() * 100f)) { v ->
                    if (v < 30f || v > 250f) toast("مقدار باید بین ۳۰ و ۲۵۰ سانتی‌متر باشد")
                    else { prefs.edit().putFloat("height", v / 100f).apply(); afterHeightChange() }
                }
                1 -> {
                    if (!frozen && !freeze()) return@setItems
                    calibrating = true
                    setInfo("یک نقطه‌ی روی کف را لمس کنید که فاصله‌ی افقی‌اش از نقطه‌ی درست زیر دوربین را می‌دانید (با متر اندازه گرفته‌اید).")
                }
                2 -> pickModel()
                3 -> { DepthModel.setMetric(this, !DepthModel.isMetric(this)); toast("نوع خروجی: ${if (DepthModel.isMetric(this)) "متری" else "نسبی"} — تخمین عمق را دوباره اجرا کنید") }
                4 -> { prefs.edit().putInt("quality", (quality + 1) % 3).apply(); toast("کیفیت عوض شد؛ تخمین عمق را دوباره اجرا کنید") }
                5 -> { prefs.edit().putBoolean("autoscale", !prefs.getBoolean("autoscale", true)).apply(); if (depth != null) recomputeScale() }
                6 -> askNumber("ضریب فاصله‌ی کانونی (٪)", "100 = مقدار گزارش‌شده‌ی دوربین", "%.0f".format(prefs.getFloat("fscale", 1f) * 100f)) { v ->
                    if (v < 60f || v > 150f) toast("مقدار باید بین ۶۰ و ۱۵۰ باشد")
                    else { prefs.edit().putFloat("fscale", v / 100f).apply(); intr = Intrinsics(baseF * v / 100f, intr.aspect) }
                }
                7 -> { DepthModel.delete(this); toast("مدل حذف شد") }
                8 -> showReport()
            }
        }.show()
    }

    private fun afterHeightChange() {
        if (frozen) {
            annots.clear(); pending = null; pendingHit = null; overlay.annots = ArrayList(); overlay.pending = null
            if (depth != null) recomputeScale()
            setInfo(freezeInfo())
        }
        toast("ارتفاع ذخیره شد")
    }

    private fun askNumber(title: String, hint: String, init: String, ok: (Float) -> Unit) {
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            this.hint = hint
            setText(init)
        }
        AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("تأیید") { _, _ ->
                val v = normDigits(et.text.toString()).toFloatOrNull()
                if (v == null) toast("عدد نامعتبر") else ok(v)
            }
            .setNegativeButton("انصراف", null).show()
    }

    /** User touched a floor point whose true horizontal distance (from the spot below the camera) is known -> solve camera height. */
    private fun calibrateHeightAt(q: FloatArray, g: FloatArray) {
        val s = Geo.dot(q, g)
        val hx = q[0] - s * g[0]
        val hy = q[1] - s * g[1]
        val hz = q[2] - s * g[2]
        val qh = sqrt(hx * hx + hy * hy + hz * hz)
        if (s > -0.15f) { toast("نقطه باید دست‌کم حدود ۹ درجه پایین‌تر از افق باشد"); return }
        askNumber("فاصله‌ی افقی واقعی تا آن نقطه (سانتی‌متر)", "مثلاً 200", "") { dcm ->
            if (dcm < 30f || dcm > 2000f) { toast("فاصله باید بین ۳۰ و ۲۰۰۰ سانتی‌متر باشد"); return@askNumber }
            val newH = (dcm / 100f) * (-s) / qh
            if (newH < 0.3f || newH > 2.5f) { toast("ارتفاع محاسبه‌شده (${"%.0f".format(newH * 100f)} cm) غیرعادی است؛ دوباره امتحان کنید"); return@askNumber }
            prefs.edit().putFloat("height", newH).apply()
            note("کالیبره‌ی ارتفاع: ${"%.0f".format(newH * 100f)} cm")
            afterHeightChange()
            toast("ارتفاع مؤثر دوربین ${"%.0f".format(newH * 100f)} cm شد")
        }
    }

    private fun buildReport(): String {
        val sb = StringBuilder()
        sb.append("=== گزارش عمق هوشمند 3scan ===\n")
        sb.append("زمان: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        sb.append("دستگاه: ${Build.MANUFACTURER} ${Build.MODEL} (اندروید ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})\n")
        sb.append(camInfo).append('\n')
        sb.append("ارتفاع دوربین: ${"%.0f".format(heightM() * 100f)} cm ، ضریب کانونی: ${"%.0f".format(prefs.getFloat("fscale", 1f) * 100f)}٪\n")
        sb.append(DepthModel.status(this)).append('\n')
        sb.append("آخرین تخمین عمق: ${"%.0f".format(DepthModel.lastMs)} ms ، ورودی ${DepthModel.lastInput}")
        if (DepthModel.lastError.isNotEmpty()) sb.append(" ، خطا: ${DepthModel.lastError}")
        sb.append('\n')
        sb.append("مقیاس عمق: ${if (scaleNote.isEmpty()) "—" else scaleNote}\n\n")
        sb.append("--- سنسورها ---\n").append(SensorInfo.brief(this)).append('\n')
        sb.append("--- اندازه‌گیری‌ها ---\n").append(log).append('\n')
        sb.append("--- هشدار دقت ---\n")
        sb.append("• فاصله‌ی کف: خطا معمولاً ۳ تا ۱۰٪ است و با نزدیک‌شدن نقطه به افق زیاد می‌شود؛ به ارتفاع دقیق دوربین و ثابت‌بودن گوشی بستگی دارد.\n")
        sb.append("• عمق AI یک تخمین است، نه اندازه‌گیری: حتی پس از مقیاس‌دهی با کف، خطای ده‌ها درصد برای اجسام دور یا سطوح شیشه‌ای/بدون بافت ممکن است.\n")
        sb.append("• این گوشی ژیروسکوپ ندارد؛ اسکن چندنمایی و ردیابی حرکت ممکن نیست و هر نمای ثابت جدا حساب می‌شود.\n")
        sb.append("• این اپ ابزار نقشه‌برداری کالیبره‌شده نیست؛ ابعاد مهم را با متر یا لیزر کنترل کنید.\n")
        return sb.toString()
    }

    private fun showReport() {
        val text = buildReport()
        val tv = TextView(this).apply { this.text = text; textSize = 12f; setPadding(dp(12), dp(8), dp(12), dp(8)); setTextIsSelectable(true) }
        AlertDialog.Builder(this)
            .setTitle("گزارش عمق هوشمند")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("اشتراک") { _, _ ->
                val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
                startActivity(Intent.createChooser(i, "اشتراک گزارش"))
            }
            .setNegativeButton("بستن", null)
            .show()
    }
}
