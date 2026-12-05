package com.scan3.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity(), SceneRenderer.Listener {

    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: SceneRenderer
    private lateinit var mini: MiniMapView
    private lateinit var trackTv: TextView
    private lateinit var infoTv: TextView
    private lateinit var btnScan: Button
    private lateinit var btnView: Button
    private var session: Session? = null
    private var installRequested = false
    private var lastPoints = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        renderer = SceneRenderer(this)

        val root = FrameLayout(this)
        glView = GLSurfaceView(this)
        glView.setEGLContextClientVersion(2)
        glView.preserveEGLContextOnPause = true
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        root.addView(glView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                renderer.freeMove((d.scaleFactor - 1f) * 4f); return true
            }
        })
        val scroll = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                renderer.freeLook(dx, dy); return true
            }
        })
        glView.setOnTouchListener { _, ev ->
            if (renderer.viewMode == ViewMode.FREE) {
                scale.onTouchEvent(ev)
                if (!scale.isInProgress) scroll.onTouchEvent(ev)
            }
            true
        }

        mini = MiniMapView(this)
        mini.setOnClickListener {
            mini.radiusM = when (mini.radiusM) { 4f -> 8f; 8f -> 16f; else -> 4f }
            renderer.mapRadius = mini.radiusM
        }
        root.addView(mini, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.TOP or Gravity.END).apply {
            setMargins(dp(8), dp(36), dp(8), 0)
        })

        val top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        trackTv = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f; setBackgroundColor(Color.argb(150, 0, 0, 0)); setPadding(dp(6), dp(3), dp(6), dp(3)) }
        infoTv = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12f; setBackgroundColor(Color.argb(150, 0, 0, 0)); setPadding(dp(6), dp(3), dp(6), dp(3)) }
        top.addView(trackTv); top.addView(infoTv)
        root.addView(top, FrameLayout.LayoutParams(resources.displayMetrics.widthPixels - dp(170), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            setMargins(dp(8), dp(36), 0, 0)
        })

        btnScan = button("شروع اسکن") { toggleScan() }
        btnView = button("نما: دوربین") { renderer.cycleView(); updateViewBtn() }
        val row1 = row(btnScan, button("ذخیره") { doSave() }, btnView)
        val row2 = row(
            button("بستن حلقه") { renderer.requestClosure() },
            button("گزارش") { showReport() },
            button("پاک‌کردن") { confirmClear() }
        )
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            addView(row1); addView(row2)
        }
        root.addView(bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; textSize = 13f; isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun row(vararg b: Button): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for (x in b) addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    // ---------------- lifecycle / ARCore ----------------
    override fun onResume() {
        super.onResume()
        if (session == null) {
            try {
                when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> { installRequested = true; return }
                    else -> {}
                }
                if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
                    return
                }
                val s = createSession() ?: return
                session = s
                renderer.attach(s)
            } catch (e: Exception) {
                fatal("ARCore در دسترس نیست: ${e.javaClass.simpleName}")
                return
            }
        }
        try {
            session!!.resume()
        } catch (e: Exception) {
            fatal("دوربین در دسترس نیست: ${e.javaClass.simpleName}")
            session = null
            return
        }
        glView.onResume()
    }

    override fun onPause() {
        super.onPause()
        if (renderer.scanning) {
            renderer.scanning = false
            Diag.log("WARN", "برنامه به پس‌زمینه رفت؛ اسکن متوقف شد (ممکن است بعد از بازگشت دستگاه مختصات جدید بسازد)")
            updateScanBtn()
        }
        glView.onPause()
        session?.pause()
    }

    override fun onDestroy() {
        session?.close()
        session = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (grantResults.isEmpty() || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
            fatal("بدون مجوز دوربین اسکن ممکن نیست.")
        }
    }

    private fun createSession(): Session? {
        return try {
            val s = Session(this)
            val cfg = Config(s)
            cfg.planeFindingMode = Config.PlaneFindingMode.DISABLED
            cfg.lightEstimationMode = Config.LightEstimationMode.DISABLED
            when {
                s.isDepthModeSupported(Config.DepthMode.RAW_DEPTH_ONLY) -> {
                    cfg.depthMode = Config.DepthMode.RAW_DEPTH_ONLY
                    renderer.rawDepth = true; renderer.hasDepth = true
                    Diag.depthModeName = "RAW_DEPTH_ONLY (با اطمینان)"
                }
                s.isDepthModeSupported(Config.DepthMode.AUTOMATIC) -> {
                    cfg.depthMode = Config.DepthMode.AUTOMATIC
                    renderer.rawDepth = false; renderer.hasDepth = true
                    Diag.depthModeName = "AUTOMATIC (هموار؛ دقت کمتر)"
                }
                else -> {
                    renderer.hasDepth = false
                    Diag.depthModeName = "پشتیبانی نمی‌شود"
                    Diag.log("ERROR", "این گوشی عمق (Depth) پشتیبانی نمی‌کند؛ فقط ردیابی موقعیت ممکن است")
                }
            }
            s.configure(cfg)
            Diag.arcoreVersion = try {
                packageManager.getPackageInfo("com.google.ar.core", 0).versionName ?: "؟"
            } catch (e: Exception) { "؟" }
            Diag.log("INFO", "نشست ARCore ساخته شد؛ عمق: ${Diag.depthModeName}")
            s
        } catch (e: Exception) {
            Diag.log("ERROR", "ساخت نشست ARCore: ${e.javaClass.simpleName}")
            fatal("ARCore روی این گوشی راه‌اندازی نشد: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun fatal(msg: String) {
        Diag.log("ERROR", msg)
        runOnUiThread {
            AlertDialog.Builder(this).setMessage(msg).setPositiveButton("باشه", null).show()
        }
    }

    // ---------------- actions ----------------
    private fun toggleScan() {
        if (!renderer.hasDepth) {
            toast("این گوشی عمق (Depth) پشتیبانی نمی‌کند؛ اسکن ممکن نیست.")
            return
        }
        renderer.scanning = !renderer.scanning
        Diag.log("INFO", if (renderer.scanning) "اسکن شروع شد" else "اسکن متوقف شد")
        updateScanBtn()
    }

    private fun updateScanBtn() = runOnUiThread { btnScan.text = if (renderer.scanning) "توقف" else "شروع اسکن" }

    private fun updateViewBtn() {
        btnView.text = when (renderer.viewMode) {
            ViewMode.CAMERA -> "نما: دوربین"
            ViewMode.CLOUD -> "نما: ابر نقاط"
            ViewMode.FREE -> "نما: آزاد"
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage("اسکن فعلی پاک شود؟ (ذخیره‌نشده‌ها از بین می‌روند)")
            .setPositiveButton("پاک کن") { _, _ -> renderer.scanning = false; updateScanBtn(); renderer.requestClear() }
            .setNegativeButton("انصراف", null)
            .show()
    }

    private fun doSave() {
        renderer.scanning = false
        updateScanBtn()
        toast("در حال ذخیره…")
        renderer.requestSnapshot { snap ->
            Thread {
                try {
                    if (snap.count == 0) {
                        runOnUiThread { toast("نقطه‌ای برای ذخیره نیست") }
                        return@Thread
                    }
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val p1 = Storage.writePly(this, snap, "scan_$stamp.ply")
                    val p2 = Storage.writeText(this, "report_$stamp.txt", Diag.report(this, snap.count))
                    Diag.log("INFO", "ذخیره شد: $p1 (${snap.count} نقطه)")
                    runOnUiThread {
                        AlertDialog.Builder(this)
                            .setTitle("ذخیره شد")
                            .setMessage("$p1\n$p2\n\nنقاط: ${snap.count}")
                            .setPositiveButton("باشه", null).show()
                    }
                } catch (e: Exception) {
                    Diag.log("ERROR", "ذخیره: ${e.message}")
                    runOnUiThread { toast("خطا در ذخیره: ${e.message}") }
                }
            }.start()
        }
    }

    private fun showReport() {
        val text = Diag.report(this, lastPoints)
        val tv = TextView(this).apply { this.text = text; textSize = 12f; setPadding(dp(12), dp(8), dp(12), dp(8)); setTextIsSelectable(true) }
        val sv = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle("گزارش عیب‌یابی")
            .setView(sv)
            .setPositiveButton("اشتراک") { _, _ ->
                val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
                startActivity(Intent.createChooser(i, "اشتراک گزارش"))
            }
            .setNegativeButton("بستن", null)
            .show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---------------- renderer callbacks (GL thread) ----------------
    override fun onStatus(s: SceneRenderer.Status) {
        lastPoints = s.points
        runOnUiThread {
            if (s.trackingOk) {
                trackTv.text = "ردیابی: خوب"
                trackTv.setTextColor(Color.rgb(120, 255, 140))
            } else {
                trackTv.text = "⚠ ${s.text}"
                trackTv.setTextColor(Color.rgb(255, 140, 120))
            }
            infoTv.text = "نقاط: ${s.points}  |  FPS: ${s.fps}\nمسیر: ${"%.1f".format(s.pathM)} m" +
                if (s.full) "\nحافظه نقشه پر است!" else ""
        }
    }

    override fun onMap(m: SceneRenderer.MapState) { mini.update(m) }

    override fun onMessage(text: String) {
        runOnUiThread { AlertDialog.Builder(this).setMessage(text).setPositiveButton("باشه", null).show() }
    }
}
