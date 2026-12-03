package app.scan3d

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: RoomWireframeRenderer
    private lateinit var statusText: TextView
    private lateinit var positionText: TextView
    private var session: Session? = null
    private var installRequested = false
    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        private const val CAMERA_PERMISSION_REQUEST = 41
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 8, 12)
        window.navigationBarColor = Color.rgb(5, 8, 12)
        buildInterface()
        checkCameraPermission()
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(5, 8, 12))
            setPadding(20, 22, 20, 18)
        }

        val title = TextView(this).apply {
            text = "3SCAN  /  ROOM TRACE"
            textSize = 19f
            setTextColor(Color.WHITE)
            letterSpacing = 0.12f
        }
        root.addView(title)

        statusText = TextView(this).apply {
            text = "Preparing camera and motion tracking…"
            textSize = 12f
            setTextColor(Color.rgb(130, 220, 190))
            setPadding(0, 10, 0, 12)
        }
        root.addView(statusText)

        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            renderer = RoomWireframeRenderer { pose ->
                mainHandler.post {
                    positionText.text = pose
                }
            }
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        root.addView(
            glView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        positionText = TextView(this).apply {
            text = "X  --   Y  --   Z  --\nROTATION  --"
            textSize = 13f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, 14, 0, 10)
        }
        root.addView(positionText)

        val scanButton = Button(this).apply {
            text = "RESET TRACKING ORIGIN"
            setOnClickListener {
                renderer.resetOrigin()
                statusText.text = "Tracking origin reset. Move slowly to map the room."
            }
        }
        root.addView(scanButton)

        val note = TextView(this).apply {
            text = "LOCAL PROCESSING  •  NO PHOTO STORAGE\nPrototype: live pose + wireframe preview"
            textSize = 10f
            setTextColor(Color.rgb(125, 140, 155))
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 0)
        }
        root.addView(note)

        setContentView(root)
    }

    private fun checkCameraPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startArSession()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CAMERA),
                CAMERA_PERMISSION_REQUEST
            )
        }
    }

    private fun startArSession() {
        try {
            val availability = ArCoreApk.getInstance().checkAvailability(this)
            if (!availability.isSupported) {
                statusText.text = "ARCore is not supported on this device. Tracking is unavailable."
                return
            }

            val installStatus = ArCoreApk.getInstance().requestInstall(this, !installRequested)
            if (installStatus == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                installRequested = true
                statusText.text = "Install Google Play Services for AR, then reopen 3Scan."
                return
            }

            val newSession = Session(this)
            val config = Config(newSession).apply {
                planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            }
            newSession.configure(config)
            session = newSession
            renderer.setSession(newSession)
            statusText.text = "ARCore ready. Move the phone slowly around the room."
            glView.onResume()
            newSession.resume()
        } catch (e: Exception) {
            statusText.text = "AR initialization: ${e.javaClass.simpleName} — ${e.message ?: "unavailable"}"
        }
    }

    override fun onResume() {
        super.onResume()
        if (::glView.isInitialized && session != null) {
            try {
                session?.resume()
                glView.onResume()
            } catch (e: Exception) {
                statusText.text = "Resume failed: ${e.message ?: "unknown error"}"
            }
        } else if (::glView.isInitialized &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            startArSession()
        }
    }

    override fun onPause() {
        if (::glView.isInitialized) glView.onPause()
        session?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        session?.close()
        session = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startArSession()
            } else {
                statusText.text = "Camera permission is required for room tracking."
            }
        }
    }
}
