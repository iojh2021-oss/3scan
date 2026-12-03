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
import org.opencv.android.OpenCVLoader
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

class MainActivity : ComponentActivity(), SensorEventListener {
    private lateinit var previewView: PreviewView
    private lateinit var overlay: FeatureOverlayView
    private lateinit var mapView: Map3DView
    private lateinit var statusText: TextView
    private lateinit var metricsText: TextView
    private lateinit var scanButton: Button
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var sensorManager: SensorManager
    private val scanning = AtomicBoolean(false)
    private val latestFeatures = AtomicReference<List<Pair<Float, Float>>>(emptyList())
    private val scanFrames = JSONArray()
    private lateinit var vo: VisualOdometryEngine
    private var frameCount = 0
    private var cameraStarted = false
    private var scanFinalized = false
    private var openCvReady = false
    private var yaw = 0f
    private var pitch = 0f
    private var roll = 0f
    private var lastVoResult: VisualOdometryEngine.Result? = null
    private var analysisCounter = 0

    companion object { private const val CAMERA_PERMISSION = 41 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 8, 12)
        window.navigationBarColor = Color.rgb(5, 8, 12)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cameraExecutor = Executors.newSingleThreadExecutor()
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        openCvReady = try {
            OpenCVLoader.initLocal()
        } catch (error: Throwable) {
            android.util.Log.e("3Scan", "OpenCV native initialization failed", error)
            false
        }
        if (openCvReady) {
            try {
                // ORB/BFMatcher call native JNI methods: create them only AFTER OpenCV loads.
                vo = VisualOdometryEngine()
            } catch (error: Throwable) {
                android.util.Log.e("3Scan", "Vision engine construction failed", error)
                openCvReady = false
            }
        }
        buildUi()
        if (!openCvReady) statusText.text = "OpenCV native engine failed to load. Camera preview remains available."
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION)
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(10, 10, 10, 8)
            setBackgroundColor(Color.rgb(5, 8, 12))
        }
        val title = TextView(this).apply {
            text = "3SCAN  /  ROOM TRACE"
            textSize = 19f
            letterSpacing = .12f
            setTextColor(Color.WHITE)
        }
        root.addView(title)
        statusText = TextView(this).apply {
            text = "Starting camera and visual reconstruction…"
            textSize = 11f
            setTextColor(Color.rgb(130, 220, 190))
            setPadding(0, 5, 0, 6)
        }
        root.addView(statusText)

        val cameraFrame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        cameraFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        overlay = FeatureOverlayView(this)
        cameraFrame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(cameraFrame, LinearLayout.LayoutParams(-1, 0, 0.43f))

        val mapTitle = TextView(this).apply {
            text = "LIVE 3D RECONSTRUCTION  •  MONOCULAR / RELATIVE SCALE"
            textSize = 10f
            setTextColor(Color.rgb(140, 190, 205))
            setPadding(2, 5, 2, 3)
        }
        root.addView(mapTitle)
        mapView = Map3DView(this)
        root.addView(mapView, LinearLayout.LayoutParams(-1, 0, 0.34f))

        metricsText = TextView(this).apply {
            text = "POSE: WAITING     INLIERS: --     3D POINTS: 0\nX --  Y --  Z --  (RELATIVE UNITS)"
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            setPadding(0, 6, 0, 5)
        }
        root.addView(metricsText)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scanButton = makeButton("START SCAN") { toggleScan() }
        row1.addView(scanButton, LinearLayout.LayoutParams(0, -2, 1f))
        row1.addView(makeButton("STOP") { stopScan() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(row1)
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(makeButton("RESTART") { restartScan() }, LinearLayout.LayoutParams(0, -2, 1f))
        row2.addView(makeButton("SAVE MAP") { saveMap() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(row2)
        val note = TextView(this).apply {
            text = "LOCAL PROCESSING • NO PHOTO/VIDEO SAVED • SCALE IS NOT METRIC\nSweep slowly with overlapping views. Low texture or fast motion may lose tracking."
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(125, 140, 155))
            setPadding(0, 4, 0, 0)
        }
        root.addView(note)
        setContentView(root)
    }

    private fun makeButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 11f
            setPadding(2, 0, 2, 0)
            setOnClickListener { action() }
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
                        analysisCounter++
                        if (scanning.get() && openCvReady && analysisCounter % 2 == 0) {
                            val luma = compactLuma(image)
                            val result = vo.processLuma(luma, image.width, image.height)
                            lastVoResult = result
                            synchronized(scanFrames) {
                                scanFrames.put(JSONObject()
                                    .put("frame", frameCount++)
                                    .put("pose_relative", JSONArray().put(result.x).put(result.y).put(result.z))
                                    .put("tracked", result.tracking)
                                    .put("inliers", result.inliers)
                                    .put("point_count", result.mapPoints.size))
                            }
                            runOnUiThread {
                                mapView.update(result)
                                metricsText.text = String.format(
                                    java.util.Locale.US,
                                    "POSE: %s  INLIERS: %d  3D POINTS: %d\nX %+.3f  Y %+.3f  Z %+.3f (RELATIVE)",
                                    if (result.tracking) "TRACKING" else "SEARCHING",
                                    result.inliers, result.mapPoints.size, result.x, result.y, result.z
                                )
                                statusText.text = result.message
                            }
                        } else {
                            runOnUiThread {
                                overlay.setPoints(points)
                                if (!scanning.get() && cameraStarted) statusText.text =
                                    if (openCvReady) "Camera ready. Start scan and slowly sweep the room." else "Camera ready; OpenCV unavailable."
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread { statusText.text = "Frame processing: ${e.javaClass.simpleName}" }
                    } finally {
                        image.close()
                    }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                cameraStarted = true
                statusText.text = if (openCvReady) "Live camera ready. Start scan to build a sparse 3D map." else "Camera ready; OpenCV failed to initialize."
            } catch (e: Exception) {
                statusText.text = "Camera error: ${e.message ?: e.javaClass.simpleName}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun compactLuma(image: androidx.camera.core.ImageProxy): ByteArray {
        val plane = image.planes[0]
        val src = plane.buffer.duplicate()
        val out = ByteArray(image.width * image.height)
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val index = y * rowStride + x * pixelStride
                out[y * image.width + x] = if (index < src.limit()) src.get(index) else 0
            }
        }
        return out
    }

    private fun detectCorners(image: androidx.camera.core.ImageProxy): List<Pair<Float, Float>> {
        val plane = image.planes[0]
        val src = plane.buffer.duplicate()
        val w = image.width; val h = image.height
        val points = ArrayList<Pair<Float, Float>>()
        for (y in 4 until h - 4 step 24) {
            for (x in 4 until w - 4 step 24) {
                fun lum(px: Int, py: Int): Int {
                    val i = py * plane.rowStride + px * plane.pixelStride
                    return if (i < src.limit()) src.get(i).toInt() and 255 else 0
                }
                val score = abs(lum(x+2,y)-lum(x-2,y)) + abs(lum(x,y+2)-lum(x,y-2))
                if (score > 95) points.add(Pair(x.toFloat()/w, y.toFloat()/h))
            }
        }
        return points.take(120)
    }

    private fun toggleScan() {
        if (!openCvReady) {
            statusText.text = "3D engine unavailable. OpenCV did not initialize."
            return
        }
        if (scanFinalized) {
            statusText.text = "Scan finished. Press RESTART to capture a new room."
            return
        }
        val next = !scanning.get()
        scanning.set(next)
        scanButton.text = if (next) "PAUSE" else "RESUME"
        statusText.text = if (next) "Scanning. Sweep slowly; overlap each camera view." else "Paused. Press RESUME or STOP."
    }

    private fun stopScan() {
        scanning.set(false)
        scanFinalized = true
        scanButton.text = "FINISHED"
        statusText.text = "Capture stopped: $frameCount analysis frames. Save or restart."
    }

    private fun restartScan() {
        scanning.set(false)
        if (openCvReady && ::vo.isInitialized) vo.reset()
        synchronized(scanFrames) { while (scanFrames.length() > 0) scanFrames.remove(scanFrames.length()-1) }
        frameCount = 0
        scanFinalized = false
        lastVoResult = null
        mapView.update(VisualOdometryEngine.Result(false,0f,0f,0f,0, emptyList(), emptyList(),"Starting new scan"))
        scanButton.text = "PAUSE"
        scanning.set(true)
        statusText.text = "New scan started. Move slowly and keep surfaces in view."
    }

    private fun saveMap() {
        val pose = lastVoResult
        if (frameCount == 0 || pose == null) {
            statusText.text = "No scan data yet. Start scanning and move the camera."
            return
        }
        try {
            val cloud = JSONArray()
            pose.mapPoints.forEach { cloud.put(JSONArray().put(it[0]).put(it[1]).put(it[2])) }
            val path = JSONArray()
            pose.trajectory.forEach { path.put(JSONArray().put(it[0]).put(it[1]).put(it[2])) }
            val frames = JSONArray()
            synchronized(scanFrames) { for (i in 0 until scanFrames.length()) frames.put(scanFrames.getJSONObject(i)) }
            val root = JSONObject()
                .put("format", "3SCAN_SPARSE_MAP")
                .put("version", 2)
                .put("scale", "relative_up_to_scale")
                .put("camera_pose", JSONArray().put(pose.x).put(pose.y).put(pose.z))
                .put("points_xyz", cloud)
                .put("trajectory_xyz", path)
                .put("frame_log", frames)
                .put("limitations", "Monocular sparse reconstruction; no metric scale, complete wall planes, or guaranteed room dimensions.")
            val file = File(filesDir, "room_${System.currentTimeMillis()}.rt3d")
            file.writeText(root.toString())
            statusText.text = "Saved sparse map: ${cloud.length()} points, ${file.length()/1024} KB."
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
            yaw = orientation[0]; pitch = orientation[1]; roll = orientation[2]
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    override fun onResume() {
        super.onResume()
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.also {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        if (::previewView.isInitialized && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
    }
    override fun onPause() { sensorManager.unregisterListener(this); super.onPause() }
    override fun onDestroy() { if (::cameraExecutor.isInitialized) cameraExecutor.shutdown(); super.onDestroy() }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
            else statusText.text = "Camera permission is required."
        }
    }
}
