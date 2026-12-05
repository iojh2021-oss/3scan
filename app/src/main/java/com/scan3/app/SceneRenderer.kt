package com.scan3.app

import android.media.Image
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import com.google.ar.core.Camera
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class SceneRenderer(private val ui: Listener) : GLSurfaceView.Renderer {

    interface Listener {
        fun onStatus(s: Status)
        fun onMap(m: MapState)
        fun onMessage(text: String)
    }

    class Status(val trackingOk: Boolean, val text: String, val points: Int, val fps: Int, val pathM: Float, val full: Boolean)
    class MapState(val px: Float, val pz: Float, val heading: Float, val cells: FloatArray, val trail: FloatArray)
    class Snapshot(val xyz: FloatArray, val gray: ByteArray, val count: Int)

    // ---- controls (written from UI thread) ----
    @Volatile var viewMode = ViewMode.CAMERA
    @Volatile var scanning = false
    @Volatile var rawDepth = true
    @Volatile var hasDepth = true
    @Volatile var mapRadius = 6f
    @Volatile private var session: Session? = null
    @Volatile private var texSet = false
    @Volatile private var freeInitPending = false
    private val reqClear = AtomicBoolean(false)
    private val reqClosure = AtomicBoolean(false)
    private val snapCb = AtomicReference<((Snapshot) -> Unit)?>(null)

    fun attach(s: Session) { session = s; texSet = false }
    fun requestClear() = reqClear.set(true)
    fun requestClosure() = reqClosure.set(true)
    fun requestSnapshot(cb: (Snapshot) -> Unit) = snapCb.set(cb)
    fun cycleView() {
        viewMode = when (viewMode) {
            ViewMode.CAMERA -> ViewMode.CLOUD
            ViewMode.CLOUD -> { freeInitPending = true; ViewMode.FREE }
            ViewMode.FREE -> ViewMode.CAMERA
        }
    }
    fun freeLook(dx: Float, dy: Float) {
        freeYaw += dx * 0.005f
        freePitch = (freePitch + dy * 0.005f).coerceIn(-1.5f, 1.5f)
    }
    fun freeMove(d: Float) {
        freePos[0] += fx(freeYaw, freePitch) * d
        freePos[1] += fy(freePitch) * d
        freePos[2] += fz(freeYaw, freePitch) * d
    }

    // ---- map data (GL thread only) ----
    private val cloud = VoxelMap(Cfg.MAX_POINTS)
    private val grid = VoxelMap(1_000_000)
    private var cpuN = 0
    private var ptsBuf: FloatBuffer = newFloatBuf(65536 * 4)
    private var uploaded = 0
    private var vboCapPts = 0

    private var trail = FloatArray(4096)
    private var trailN = 0
    private var pathM = 0f
    private var startSet = false
    private var startX = 0f; private var startY = 0f; private var startZ = 0f
    private var curX = 0f; private var curY = 0f; private var curZ = 0f
    private var prevValid = false
    private var prevX = 0f; private var prevY = 0f; private var prevZ = 0f
    private var heading = 0f
    private var fwdX = 0f; private var fwdY = 0f; private var fwdZ = -1f

    private var freeYaw = 0f
    private var freePitch = 0f
    private val freePos = floatArrayOf(0f, 0f, 0f)

    // ---- GL state ----
    private var vw = 0; private var vh = 0
    private var viewportChanged = false
    private var camTex = 0
    private var bgProg = 0; private var bgPos = 0; private var bgUv = 0; private var bgTex = 0
    private var ptsProg = 0; private var ptsPos = 0; private var ptsMvp = 0; private var ptsSize = 0; private var ptsTint = 0
    private var vbo = 0
    private val quadNdc = newFloatBuf(8).apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); rewind() }
    private val quadUv = newFloatBuf(8)
    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)
    private val pm = FloatArray(16)

    // ---- timing / diag ----
    private var lastProc = 0L
    private var lastPub = 0L
    private var lastErr = 0L
    private var fpsFrames = 0; private var fpsT0 = 0L; private var fps = 0
    private var lastTracking = false
    private var lastReason: TrackingFailureReason? = null
    private var statusMsg = ""

    // =============== GL lifecycle ===============
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        camTex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

        bgProg = program(BG_VS, BG_FS)
        bgPos = GLES20.glGetAttribLocation(bgProg, "a_Position")
        bgUv = GLES20.glGetAttribLocation(bgProg, "a_TexCoord")
        bgTex = GLES20.glGetUniformLocation(bgProg, "sTexture")

        ptsProg = program(PT_VS, PT_FS)
        ptsPos = GLES20.glGetAttribLocation(ptsProg, "a_Pos")
        ptsMvp = GLES20.glGetUniformLocation(ptsProg, "u_MVP")
        ptsSize = GLES20.glGetUniformLocation(ptsProg, "u_Size")
        ptsTint = GLES20.glGetUniformLocation(ptsProg, "u_Tint")

        val b = IntArray(1)
        GLES20.glGenBuffers(1, b, 0)
        vbo = b[0]
        vboCapPts = 0
        uploaded = 0          // after a context loss everything must be re-uploaded
        texSet = false
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        vw = width; vh = height
        GLES20.glViewport(0, 0, width, height)
        viewportChanged = true
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        try {
            if (!texSet) { s.setCameraTextureName(camTex); texSet = true }
            if (viewportChanged && vw > 0) { s.setDisplayGeometry(0, vw, vh); viewportChanged = false }
            val frame = s.update()
            step(frame)
        } catch (t: Throwable) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastErr > 2000) {
                lastErr = now
                Diag.log("ERROR", "${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    // =============== per frame ===============
    private fun step(frame: Frame) {
        val now = SystemClock.elapsedRealtime()
        val cam = frame.camera
        val tracking = cam.trackingState == TrackingState.TRACKING

        trackDiag(cam, tracking)
        Diag.onFrame(scanning, tracking)
        fpsFrames++
        if (now - fpsT0 >= 1000) {
            fps = fpsFrames; fpsFrames = 0; fpsT0 = now
            Diag.onFps(fps, scanning)
        }

        handleRequests(tracking)
        if (viewMode == ViewMode.CAMERA) drawBackground(frame)

        if (!scanning) prevValid = false
        if (tracking) {
            updatePose(cam)
            if (scanning && hasDepth && now - lastProc >= Cfg.INTERVAL_MS) {
                lastProc = now
                val t0 = SystemClock.elapsedRealtime()
                integrate(frame, cam)
                Diag.onProc((SystemClock.elapsedRealtime() - t0).toFloat())
            }
        }
        uploadPoints()
        drawPoints(cam, tracking)

        if (now - lastPub >= 250) {
            lastPub = now
            Diag.setMapState(cloud.size, cloud.full, pathM)
            ui.onStatus(Status(tracking, statusMsg, cloud.size, fps, pathM, cloud.full))
            ui.onMap(buildMap())
        }
    }

    private fun trackDiag(cam: Camera, tracking: Boolean) {
        val reason = if (tracking) TrackingFailureReason.NONE else cam.trackingFailureReason
        if (tracking != lastTracking || reason != lastReason) {
            if (lastTracking && !tracking) Diag.onLoss(Diag.reasonFa(reason))
            else if (!lastTracking && tracking) Diag.log("INFO", "ردیابی برقرار شد")
            lastTracking = tracking
            lastReason = reason
        }
        statusMsg = if (tracking) "" else Diag.reasonFa(reason)
    }

    private fun updatePose(cam: Camera) {
        val p = cam.pose
        curX = p.tx(); curY = p.ty(); curZ = p.tz()

        val dp = cam.displayOrientedPose
        val z = dp.zAxis
        val y = dp.yAxis
        fwdX = -z[0]; fwdY = -z[1]; fwdZ = -z[2]
        var hx = fwdX
        var hz = fwdZ
        if (fwdY < -0.85f) { hx = y[0]; hz = y[2] }          // looking down: top of phone points forward
        else if (fwdY > 0.85f) { hx = -y[0]; hz = -y[2] }    // looking up
        heading = atan2(hz, hx)

        if (scanning) {
            if (!startSet) {
                startSet = true; startX = curX; startY = curY; startZ = curZ
                Diag.log("INFO", "نقطه شروع ثبت شد")
            }
            if (prevValid) {
                val d = dist(curX - prevX, curY - prevY, curZ - prevZ)
                if (d > 0.01f) { pathM += d; prevX = curX; prevY = curY; prevZ = curZ }
            } else {
                prevValid = true; prevX = curX; prevY = curY; prevZ = curZ
            }
            val n = trailN
            val moved = n < 2 || dist(curX - trail[n - 2], 0f, curZ - trail[n - 1]) > 0.05f
            if (moved && n < 40000) {
                if (n + 2 > trail.size) trail = trail.copyOf(trail.size * 2)
                trail[n] = curX; trail[n + 1] = curZ; trailN = n + 2
            }
        }
    }

    private fun handleRequests(tracking: Boolean) {
        if (reqClear.getAndSet(false)) clearAll()
        if (reqClosure.getAndSet(false)) {
            if (!startSet || !tracking) {
                ui.onMessage("برای بستن حلقه، اسکن باید شروع شده و ردیابی سالم باشد.")
            } else {
                val d = dist(curX - startX, curY - startY, curZ - startZ)
                Diag.setClosure(d, pathM)
                val pct = if (pathM > 0.5f) d / pathM * 100f else 0f
                Diag.log("INFO", "بستن حلقه: ${"%.1f".format(d * 100)} cm")
                ui.onMessage(
                    "فاصله تا نقطه شروع: ${"%.1f".format(d * 100)} سانتی‌متر\n" +
                        "طول مسیر: ${"%.1f".format(pathM)} متر\n" +
                        "انحراف: ${"%.2f".format(pct)}٪\n\n" +
                        "(فقط وقتی معنی دارد که گوشی را دقیقاً روی نقطه شروع گذاشته باشید)"
                )
            }
        }
        val cb = snapCb.getAndSet(null)
        if (cb != null) cb(buildSnapshot())
    }

    private fun clearAll() {
        cloud.clear(); grid.clear()
        cpuN = 0; uploaded = 0
        trailN = 0; pathM = 0f; startSet = false; prevValid = false
        Diag.resetScan()
    }

    private fun buildSnapshot(): Snapshot {
        val n = cloud.size
        val xyz = FloatArray(n * 3)
        val g = ByteArray(n)
        var i = 0
        cloud.forEach { k, v ->
            if (i < n) {
                xyz[i * 3] = (VoxelMap.kx(k) + 0.5f) * Cfg.VOXEL
                xyz[i * 3 + 1] = (VoxelMap.ky(k) + 0.5f) * Cfg.VOXEL
                xyz[i * 3 + 2] = (VoxelMap.kz(k) + 0.5f) * Cfg.VOXEL
                g[i] = VoxelMap.gray(v).toByte()
                i++
            }
        }
        return Snapshot(xyz, g, i)
    }

    // =============== depth -> world points ===============
    private fun integrate(frame: Frame, cam: Camera) {
        var depthImg: Image? = null
        var confImg: Image? = null
        var cpuImg: Image? = null
        try {
            depthImg = try {
                if (rawDepth) frame.acquireRawDepthImage16Bits() else frame.acquireDepthImage16Bits()
            } catch (e: Exception) { null }
            if (depthImg == null) { Diag.onDepth(false); return }
            Diag.onDepth(true)
            if (rawDepth) confImg = try { frame.acquireRawDepthConfidenceImage() } catch (e: Exception) { null }
            cpuImg = try { frame.acquireCameraImage() } catch (e: Exception) { null }

            val dw = depthImg.width
            val dh = depthImg.height
            val db = depthImg.planes[0].buffer.order(ByteOrder.nativeOrder())
            val dStride = depthImg.planes[0].rowStride
            val cb: ByteBuffer? = confImg?.planes?.get(0)?.buffer
            val cStride = confImg?.planes?.get(0)?.rowStride ?: 0
            val yb: ByteBuffer? = cpuImg?.planes?.get(0)?.buffer
            val yStride = cpuImg?.planes?.get(0)?.rowStride ?: 0
            val imgW = cpuImg?.width ?: dw
            val imgH = cpuImg?.height ?: dh

            val intr = cam.imageIntrinsics
            val dims = intr.imageDimensions
            val sc = imgW.toFloat() / dims[0]
            val fxp = intr.focalLength[0] * sc
            val fyp = intr.focalLength[1] * sc
            val cxp = intr.principalPoint[0] * sc
            val cyp = intr.principalPoint[1] * sc

            cam.pose.toMatrix(pm, 0)
            val yLo = curY - Cfg.BAND_DOWN
            val yHi = curY + Cfg.BAND_UP

            for (y in 0 until dh step Cfg.STEP) {
                for (x in 0 until dw step Cfg.STEP) {
                    val raw = db.getShort(y * dStride + x * 2).toInt() and 0xFFFF
                    val mm = raw and 0x1FFF
                    if (mm == 0) continue
                    val z = mm / 1000f
                    if (z < Cfg.MIN_DEPTH || z > Cfg.MAX_DEPTH) continue
                    if (cb != null && (cb.get(y * cStride + x).toInt() and 0xFF) < Cfg.MIN_CONF) continue

                    val u = (x + 0.5f) * imgW / dw
                    val v = (y + 0.5f) * imgH / dh
                    val px = (u - cxp) / fxp * z
                    val py = -(v - cyp) / fyp * z
                    val pz = -z
                    val wx = pm[0] * px + pm[4] * py + pm[8] * pz + pm[12]
                    val wy = pm[1] * px + pm[5] * py + pm[9] * pz + pm[13]
                    val wz = pm[2] * px + pm[6] * py + pm[10] * pz + pm[14]

                    var gray = 128
                    if (yb != null) {
                        val ui2 = u.toInt().coerceIn(0, imgW - 1)
                        val vi2 = v.toInt().coerceIn(0, imgH - 1)
                        gray = yb.get(vi2 * yStride + ui2).toInt() and 0xFF
                    }

                    val ix = floor(wx / Cfg.VOXEL).toInt()
                    val iy = floor(wy / Cfg.VOXEL).toInt()
                    val iz = floor(wz / Cfg.VOXEL).toInt()
                    if (cloud.add(VoxelMap.key(ix, iy, iz), gray)) {
                        appendPoint((ix + 0.5f) * Cfg.VOXEL, (iy + 0.5f) * Cfg.VOXEL, (iz + 0.5f) * Cfg.VOXEL, gray / 255f)
                    }
                    if (wy in yLo..yHi) {
                        grid.add(VoxelMap.key(floor(wx / Cfg.GRID).toInt(), 0, floor(wz / Cfg.GRID).toInt()), 255)
                    }
                }
            }
        } finally {
            depthImg?.close(); confImg?.close(); cpuImg?.close()
        }
    }

    private fun appendPoint(x: Float, y: Float, z: Float, g: Float) {
        if ((cpuN + 1) * 4 > ptsBuf.capacity()) {
            val nb = newFloatBuf(ptsBuf.capacity() * 2)
            ptsBuf.limit(cpuN * 4); ptsBuf.position(0)
            nb.put(ptsBuf)
            ptsBuf = nb
        }
        val i = cpuN * 4
        ptsBuf.put(i, x); ptsBuf.put(i + 1, y); ptsBuf.put(i + 2, z); ptsBuf.put(i + 3, g)
        cpuN++
    }

    // =============== drawing ===============
    private fun uploadPoints() {
        if (cpuN == uploaded) return
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        if (cpuN > vboCapPts || vboCapPts == 0) {
            vboCapPts = ptsBuf.capacity() / 4
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vboCapPts * 16, null, GLES20.GL_DYNAMIC_DRAW)
            uploaded = 0
        }
        ptsBuf.limit(cpuN * 4); ptsBuf.position(uploaded * 4)
        GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, uploaded * 16, (cpuN - uploaded) * 16, ptsBuf)
        ptsBuf.clear()
        uploaded = cpuN
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun drawBackground(frame: Frame) {
        if (frame.timestamp == 0L) return
        quadNdc.rewind(); quadUv.rewind()
        frame.transformCoordinates2d(
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quadNdc,
            Coordinates2d.TEXTURE_NORMALIZED, quadUv
        )
        quadNdc.rewind(); quadUv.rewind()
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(bgProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
        GLES20.glUniform1i(bgTex, 0)
        GLES20.glVertexAttribPointer(bgPos, 2, GLES20.GL_FLOAT, false, 0, quadNdc)
        GLES20.glVertexAttribPointer(bgUv, 2, GLES20.GL_FLOAT, false, 0, quadUv)
        GLES20.glEnableVertexAttribArray(bgPos)
        GLES20.glEnableVertexAttribArray(bgUv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(bgPos)
        GLES20.glDisableVertexAttribArray(bgUv)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private fun drawPoints(cam: Camera, tracking: Boolean) {
        if (cpuN == 0) return
        val mode = viewMode
        if (mode != ViewMode.FREE && !tracking) return
        cam.getProjectionMatrix(proj, 0, 0.05f, 60f)
        if (mode == ViewMode.FREE) {
            if (freeInitPending) {
                freeInitPending = false
                freePos[0] = curX; freePos[1] = curY; freePos[2] = curZ
                freeYaw = atan2(fwdX, -fwdZ)
                freePitch = -asin(fwdY.coerceIn(-1f, 1f))
            }
            val ex = fx(freeYaw, freePitch); val ey = fy(freePitch); val ez = fz(freeYaw, freePitch)
            Matrix.setLookAtM(
                view, 0, freePos[0], freePos[1], freePos[2],
                freePos[0] + ex, freePos[1] + ey, freePos[2] + ez, 0f, 1f, 0f
            )
        } else {
            cam.getViewMatrix(view, 0)
        }
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)

        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(ptsProg)
        GLES20.glUniformMatrix4fv(ptsMvp, 1, false, mvp, 0)
        if (mode == ViewMode.CAMERA) {
            GLES20.glUniform1f(ptsSize, 20f)
            GLES20.glUniform3f(ptsTint, 0.2f, 1f, 0.4f)
        } else {
            GLES20.glUniform1f(ptsSize, 40f)
            GLES20.glUniform3f(ptsTint, 1f, 1f, 1f)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glEnableVertexAttribArray(ptsPos)
        GLES20.glVertexAttribPointer(ptsPos, 4, GLES20.GL_FLOAT, false, 16, 0)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, cpuN)
        GLES20.glDisableVertexAttribArray(ptsPos)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun buildMap(): MapState {
        val r = mapRadius
        val r2 = r * r
        var arr = FloatArray(2048)
        var n = 0
        grid.forEach { k, v ->
            if (VoxelMap.count(v) >= 3) {
                val x = (VoxelMap.kx(k) + 0.5f) * Cfg.GRID
                val z = (VoxelMap.kz(k) + 0.5f) * Cfg.GRID
                val dx = x - curX
                val dz = z - curZ
                if (dx * dx + dz * dz <= r2 && n < 60000) {
                    if (n + 2 > arr.size) arr = arr.copyOf(arr.size * 2)
                    arr[n++] = x; arr[n++] = z
                }
            }
        }
        val from = max(0, trailN - 3000)
        return MapState(curX, curZ, heading, arr.copyOf(n), trail.copyOfRange(from, trailN))
    }

    // =============== helpers ===============
    private fun dist(a: Float, b: Float, c: Float) = sqrt(a * a + b * b + c * c)
    private fun fx(yaw: Float, pitch: Float) = sin(yaw) * cos(pitch)
    private fun fy(pitch: Float) = -sin(pitch)
    private fun fz(yaw: Float, pitch: Float) = -cos(yaw) * cos(pitch)

    private fun newFloatBuf(n: Int): FloatBuffer =
        ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun program(vs: String, fs: String): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(s)
                Diag.log("ERROR", "shader: $log")
                throw RuntimeException("shader compile failed: $log")
            }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, sh(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, sh(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    companion object {
        private const val BG_VS = """
            attribute vec4 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            void main() { gl_Position = a_Position; v_TexCoord = a_TexCoord; }
        """
        private const val BG_FS = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 v_TexCoord;
            uniform samplerExternalOES sTexture;
            void main() { gl_FragColor = texture2D(sTexture, v_TexCoord); }
        """
        private const val PT_VS = """
            uniform mat4 u_MVP;
            uniform float u_Size;
            attribute vec4 a_Pos;
            varying float v_Gray;
            void main() {
                gl_Position = u_MVP * vec4(a_Pos.xyz, 1.0);
                gl_PointSize = clamp(u_Size / max(gl_Position.w, 0.1), 2.0, 16.0);
                v_Gray = a_Pos.w;
            }
        """
        private const val PT_FS = """
            precision mediump float;
            varying float v_Gray;
            uniform vec3 u_Tint;
            void main() { gl_FragColor = vec4(v_Gray * u_Tint, 1.0); }
        """
    }
}
