package app.scan3d

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import com.google.ar.core.Camera
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import java.util.Locale
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

class RoomWireframeRenderer(
    private val onPose: (String) -> Unit
) : GLSurfaceView.Renderer {
    @Volatile private var session: Session? = null
    @Volatile private var originX = Float.NaN
    @Volatile private var originZ = Float.NaN

    private var cameraTextureId = -1
    private var program = 0
    private var positionHandle = 0
    private var colorHandle = 0
    private var width = 1
    private var height = 1
    private val mainHandlerThrottle = 0

    fun setSession(value: Session) {
        session = value
    }

    fun resetOrigin() {
        originX = Float.NaN
        originZ = Float.NaN
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.018f, 0.025f, 0.035f, 1f)
        program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        colorHandle = GLES20.glGetUniformLocation(program, "uColor")

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        cameraTextureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

        session?.setCameraTextureName(cameraTextureId)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val activeSession = session ?: run {
            drawRoom(null)
            return
        }

        try {
            activeSession.setCameraTextureName(cameraTextureId)
            val frame = activeSession.update()
            val camera = frame.camera
            if (camera.trackingState == TrackingState.TRACKING) {
                val pose = camera.pose
                val t = pose.translation
                if (originX.isNaN()) {
                    originX = t[0]
                    originZ = t[2]
                }
                val yaw = cameraYaw(camera)
                val relativeX = t[0] - originX
                val relativeZ = t[2] - originZ
                val state = String.format(
                    Locale.US,
                    "X %+.2f m   Y %+.2f m   Z %+.2f m\nYAW %+.1f°   PITCH/ROLL tracked",
                    relativeX, t[1], relativeZ, Math.toDegrees(yaw.toDouble())
                )
                onPose(state)
                drawRoom(floatArrayOf(relativeX, t[1], relativeZ, yaw))
            } else {
                onPose("TRACKING: ${camera.trackingState}\nMove slowly and keep textured surfaces in view.")
                drawRoom(null)
            }
        } catch (e: Exception) {
            onPose("TRACKING PAUSED\n${e.javaClass.simpleName}")
            drawRoom(null)
        }
    }

    private fun cameraYaw(camera: Camera): Float {
        val q = camera.pose.rotationQuaternion
        return 2f * kotlin.math.atan2(q[1], q[3])
    }

    private fun drawRoom(pose: FloatArray?) {
        if (program == 0) return
        GLES20.glUseProgram(program)
        GLES20.glLineWidth(1.7f)

        // Isometric projection of a 4.2 x 5.1 x 2.8 metre room.
        val w = 4.2f
        val d = 5.1f
        val h = 2.8f
        val corners = arrayOf(
            floatArrayOf(-w / 2, 0f, -d / 2),
            floatArrayOf(w / 2, 0f, -d / 2),
            floatArrayOf(w / 2, 0f, d / 2),
            floatArrayOf(-w / 2, 0f, d / 2),
            floatArrayOf(-w / 2, h, -d / 2),
            floatArrayOf(w / 2, h, -d / 2),
            floatArrayOf(w / 2, h, d / 2),
            floatArrayOf(-w / 2, h, d / 2)
        )
        val edges = intArrayOf(
            0,1, 1,2, 2,3, 3,0,
            4,5, 5,6, 6,7, 7,4,
            0,4, 1,5, 2,6, 3,7
        )
        val roomLines = ArrayList<Float>()
        for (i in edges.indices step 2) {
            addProjectedLine(roomLines, corners[edges[i]], corners[edges[i + 1]])
        }
        drawLines(roomLines.toFloatArray(), floatArrayOf(0.58f, 0.82f, 0.91f, 1f))

        // Subtle floor cross-lines give the wireframe a spatial reference.
        val floorLines = ArrayList<Float>()
        for (x in -1..1) {
            val px = x * w / 4f
            addProjectedLine(floorLines, floatArrayOf(px, 0f, -d / 2), floatArrayOf(px, 0f, d / 2))
        }
        for (z in -1..1) {
            val pz = z * d / 4f
            addProjectedLine(floorLines, floatArrayOf(-w / 2, 0f, pz), floatArrayOf(w / 2, 0f, pz))
        }
        drawLines(floorLines.toFloatArray(), floatArrayOf(0.18f, 0.34f, 0.42f, 1f))

        if (pose != null) {
            val x = pose[0].coerceIn(-w / 2, w / 2)
            val z = pose[2].coerceIn(-d / 2, d / 2)
            val y = 0.06f
            val marker = floatArrayOf(x, y, z)
            val direction = pose[3]
            val arrowEnd = floatArrayOf(
                x + sin(direction) * 0.55f,
                y,
                z - cos(direction) * 0.55f
            )
            val markerLines = ArrayList<Float>()
            val r = 0.12f
            addProjectedLine(markerLines, floatArrayOf(x-r,y,z), floatArrayOf(x+r,y,z))
            addProjectedLine(markerLines, floatArrayOf(x,y,z-r), floatArrayOf(x,y,z+r))
            addProjectedLine(markerLines, marker, arrowEnd)
            drawLines(markerLines.toFloatArray(), floatArrayOf(1f, 0.78f, 0.25f, 1f))
        }
    }

    private fun addProjectedLine(out: MutableList<Float>, a: FloatArray, b: FloatArray) {
        val pa = project(a)
        val pb = project(b)
        out.add(pa[0]); out.add(pa[1])
        out.add(pb[0]); out.add(pb[1])
    }

    private fun project(p: FloatArray): FloatArray {
        val sx = (p[0] - p[2]) * 0.115f
        val sy = (p[0] + p[2]) * 0.065f - p[1] * 0.16f - 0.05f
        val aspect = width.toFloat() / height.toFloat()
        return floatArrayOf(sx / aspect.coerceAtLeast(0.55f), sy)
    }

    private fun drawLines(vertices: FloatArray, color: FloatArray) {
        if (vertices.isEmpty()) return
        val buffer = java.nio.ByteBuffer.allocateDirect(vertices.size * 4)
            .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(vertices).position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 0, buffer)
        GLES20.glUniform4fv(colorHandle, 1, color, 0)
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, vertices.size / 2)
        GLES20.glDisableVertexAttribArray(positionHandle)
    }

    private fun createProgram(vertex: String, fragment: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertex)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragment)
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        return GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, source)
            GLES20.glCompileShader(it)
        }
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec2 aPosition;
            void main() { gl_Position = vec4(aPosition, 0.0, 1.0); }
        """
        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec4 uColor;
            void main() { gl_FragColor = uColor; }
        """
    }
}
