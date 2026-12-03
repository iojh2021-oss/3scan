package app.scan3d

import android.Manifest
import androidx.activity.ComponentActivity
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

class MainActivity : ComponentActivity(), SensorEventListener {
    private lateinit var previewView: PreviewView
    private lateinit var overlay: FeatureOverlayView
    private lateinit var statusText: TextView
    private lateinit var metricsText: TextView
    private lateinit var scanButton: Button
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var sensorManager: SensorManager
    private val scanning = AtomicBoolean(false)
    private val latestFeatures = AtomicReference<List<Pair<Float, Float>>>(emptyList())
    private val scanFrames = JSONArray()
    private var frameCount = 0
    private var featureTotal = 0
    private var yaw = 0f
    private var pitch = 0f
    private var roll = 0f
    private var cameraStarted = false
    @Volatile private var scanFinalized = false

    companion object { private const val CAMERA_PERMISSION = 41 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 8, 12)
        window.navigationBarColor = Color.rgb(5, 8, 12)
        cameraExecutor = Executors.newSingleThreadExecutor()
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        buildUi()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION)
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 18, 14, 12)
            setBackgroundColor(Color.rgb(5, 8, 12))
        }
        val title = TextView(this).apply {
            text = "3SCAN  /  ROOM TRACE"
            textSize = 20f
            letterSpacing = .12f
            setTextColor(Color.WHITE)
        }
        root.addView(title)
        statusText = TextView(this).apply {
            text = "Starting live camera…"
            textSize = 12f
            setTextColor(Color.rgb(130, 220, 190))
            setPadding(0, 7, 0, 10)
        }
        root.addView(statusText)

        val cameraFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        cameraFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        overlay = FeatureOverlayView(this)
        cameraFrame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(cameraFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        metricsText = TextView(this).apply {
            text = "FEATURES  --     FRAMES  0\nYAW  --   PITCH  --   ROLL  --"
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            setPadding(0, 12, 0, 8)
        }
        root.addView(metricsText)

        scanButton = Button(this).apply {
            text = "START ROOM SCAN"
            setOnClickListener { toggleScan() }
        }
        root.addView(scanButton, LinearLayout.LayoutParams(-1, -2))

        val stopButton = Button(this).apply {
            text = "STOP AND FINISH SCAN"
            setOnClickListener { stopScan() }
        }
        root.addView(stopButton, LinearLayout.LayoutParams(-1, -2))

        val restartButton = Button(this).apply {
            text = "RESTART SCAN"
            setOnClickListener { restartScan() }
        }
        root.addView(restartButton, LinearLayout.LayoutParams(-1, -2))

        val saveButton = Button(this).apply {
            text = "SAVE LIGHTWEIGHT MAP"
            setOnClickListener { saveMap() }
        }
        root.addView(saveButton, LinearLayout.LayoutParams(-1, -2))

        val resetButton = Button(this).apply {
            text = "CLEAR SCAN DATA"
            setOnClickListener { clearScanData("Scan data cleared. Ready for a new scan.") }
        }
        root.addView(resetButton, LinearLayout.LayoutParams(-1, -2))
        val note = TextView(this).apply {
            text = "ON-DEVICE CAMERA ANALYSIS • NO PHOTO/VIDEO SAVED\nCurrent mode records 2D image features and phone orientation only. Room geometry and phone XYZ tracking are not implemented yet."
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(125, 140, 155))
            setPadding(0, 7, 0, 0)
        }
        root.addView(note)
        setContentView(root)
    }

    private fun startCamera() {
        if (cameraStarted) return
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setTargetResolution(android.util.Size(640, 480))
                    .build()
                analysis.setAnalyzer(cameraExecutor) { image ->
                    try {
                        val points = detectCorners(image)
                        latestFeatures.set(points)
                        runOnUiThread {
                            overlay.setPoints(points)
                            updateMetrics(points.size)
                            if (!cameraStarted) statusText.text = "Camera live. Move slowly across the room."
                        }
                        if (scanning.get()) {
                            val orientation = JSONArray().put(yaw).put(pitch).put(roll)
                            val frame = JSONObject()
                                .put("index", frameCount)
                                .put("width", image.width)
                                .put("height", image.height)
                                .put("orientation_rad", orientation)
                                .put("features", JSONArray().also { a ->
                                    points.forEach { p -> a.put(JSONArray().put(p.first.toDouble()).put(p.second.toDouble())) }
                                })
                            synchronized(scanFrames) { scanFrames.put(frame) }
                            frameCount++
                            featureTotal += points.size
                        }
                    } catch (_: Exception) {
                    } finally {
                        image.close()
                    }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                cameraStarted = true
                statusText.text = "Live camera ready. Press START ROOM SCAN."
            } catch (e: Exception) {
                statusText.text = "Camera error: ${e.message ?: e.javaClass.simpleName}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // Lightweight corner/texture detector over the luminance plane. Camera frames stay in RAM.
    private fun detectCorners(image: androidx.camera.core.ImageProxy): List<Pair<Float, Float>> {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val data = ByteArray(buffer.remaining())
        buffer.get(data)
        val w = image.width
        val h = image.height
        val row = plane.rowStride
        val pixel = plane.pixelStride
        val points = ArrayList<Pair<Float, Float>>()
        val step = 18
        for (y in 4 until h - 4 step step) {
            for (x in 4 until w - 4 step step) {
                fun lum(px: Int, py: Int): Int {
                    val index = py * row + px * pixel
                    return if (index in data.indices) data[index].toInt() and 0xff else 0
                }
                val gx = abs(lum(x + 2, y) - lum(x - 2, y))
                val gy = abs(lum(x, y + 2) - lum(x, y - 2))
                val d1 = abs(lum(x + 2, y + 2) - lum(x - 2, y - 2))
                val d2 = abs(lum(x + 2, y - 2) - lum(x - 2, y + 2))
                val score = gx + gy + (d1 + d2) / 2
                if (score > 95) points.add(Pair(x.toFloat() / w, y.toFloat() / h))
            }
        }
        return points.take(180)
    }

    private fun toggleScan() {
        if (scanFinalized) {
            statusText.text = "This scan is finished. Press RESTART SCAN to begin a new capture."
            return
        }
        if (scanning.get()) {
            scanning.set(false)
            scanButton.text = "RESUME SCAN"
            statusText.text = "Paused. $frameCount frames captured. Press RESUME or STOP."
        } else {
            scanning.set(true)
            scanButton.text = "PAUSE SCAN"
            statusText.text = "Recording frames… move slowly and keep views overlapping."
        }
    }

    private fun stopScan() {
        scanning.set(false)
        scanFinalized = true
        scanButton.text = "SCAN FINISHED"
        statusText.text = "Scan finished: $frameCount frames. Save the feature map or restart."
        updateMetrics(latestFeatures.get().size)
    }

    private fun restartScan() {
        clearScanData("New scan started. Slowly sweep the camera around the room.")
        scanFinalized = false
        scanning.set(true)
        scanButton.text = "PAUSE SCAN"
    }

    private fun clearScanData(message: String) {
        scanning.set(false)
        scanFinalized = false
        synchronized(scanFrames) {
            while (scanFrames.length() > 0) scanFrames.remove(scanFrames.length() - 1)
        }
        frameCount = 0
        featureTotal = 0
        scanButton.text = "START ROOM SCAN"
        statusText.text = message
        updateMetrics(latestFeatures.get().size)
    }

    private fun updateMetrics(count: Int) {
        metricsText.text = String.format(
            java.util.Locale.US,
            "FEATURES  %d     FRAMES  %d\nYAW %+.0f°  PITCH %+.0f°  ROLL %+.0f°",
            count, frameCount, Math.toDegrees(yaw.toDouble()),
            Math.toDegrees(pitch.toDouble()), Math.toDegrees(roll.toDouble())
        )
    }

    private fun saveMap() {
        val frames = JSONArray()
        synchronized(scanFrames) {
            for (i in 0 until scanFrames.length()) frames.put(scanFrames.getJSONObject(i))
        }
        if (frames.length() == 0) {
            statusText.text = "Nothing to save. Start a scan and move the camera first."
            return
        }
        try {
            val map = JSONObject()
                .put("format", "3SCAN_FEATURE_MAP")
                .put("version", 1)
                .put("created_at_ms", System.currentTimeMillis())
                .put("coordinate_note", "2D normalized image features plus device orientation only; no camera translation, depth, metric 3D geometry, or room dimensions")
                .put("frames", frames)
            val file = File(filesDir, "room_${System.currentTimeMillis()}.rt3d")
            file.writeText(map.toString())
            statusText.text = "Saved ${frames.length()} frames • ${file.length() / 1024.0} KB in app storage."
        } catch (e: Exception) {
            statusText.text = "Save failed: ${e.message ?: "storage error"}"
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            val matrix = FloatArray(9)
            SensorManager.getRotationMatrixFromVector(matrix, event.values)
            val orientation = FloatArray(3)
            SensorManager.getOrientation(matrix, orientation)
            azimuth = orientation[0]
            yaw = azimuth
            pitch = orientation[1]
            roll = orientation[2]
            runOnUiThread { updateMetrics(latestFeatures.get().size) }
        }
    }

    private var azimuth = 0f

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onResume() {
        super.onResume()
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.also {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        if (::previewView.isInitialized && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
    }

    override fun onPause() {
        sensorManager.unregisterListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
            else statusText.text = "Camera permission is required."
        }
    }
}
