package app.scan3d

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.max
import kotlin.math.min

class Map3DView(context: Context) : View(context) {
    @Volatile private var points: List<FloatArray> = emptyList()
    @Volatile private var path: List<FloatArray> = emptyList()
    @Volatile private var camera = floatArrayOf(0f,0f,0f)
    @Volatile private var status = "WAITING FOR MOTION"
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.rgb(65,105,125); strokeWidth=2f; style=Paint.Style.STROKE }
    private val point = Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.rgb(255,195,70); strokeWidth=3f; style=Paint.Style.FILL }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.rgb(80,220,170); strokeWidth=3f; style=Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.WHITE; textSize=26f }
    private val cameraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.RED; style=Paint.Style.FILL }

    fun update(result: VisualOdometryEngine.Result) {
        points = result.mapPoints
        path = result.trajectory
        camera = floatArrayOf(result.x,result.y,result.z)
        status = result.message
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(4,8,13))
        val cx=width/2f; val cy=height/2f+8f
        val scale=min(width,height)*0.20f
        fun project(p: FloatArray): Pair<Float,Float> {
            val x=(p[0]-p[2])*0.72f
            val y=(p[0]+p[2])*0.38f-p[1]*0.85f
            return Pair(cx+x*scale,cy+y*scale)
        }
        // Relative coordinate cage: deliberately not presented as measured room walls.
        val cage=arrayOf(
            floatArrayOf(-1f,0f,-1f),floatArrayOf(1f,0f,-1f),floatArrayOf(1f,0f,1f),floatArrayOf(-1f,0f,1f),
            floatArrayOf(-1f,1.3f,-1f),floatArrayOf(1f,1.3f,-1f),floatArrayOf(1f,1.3f,1f),floatArrayOf(-1f,1.3f,1f)
        )
        val edges=intArrayOf(0,1,1,2,2,3,3,0,4,5,5,6,6,7,7,4,0,4,1,5,2,6,3,7)
        for(i in edges.indices step 2){
            val a=project(cage[edges[i]]); val b=project(cage[edges[i+1]])
            canvas.drawLine(a.first,a.second,b.first,b.second,line)
        }
        points.take(1800).forEach { p -> val q=project(p); canvas.drawCircle(q.first,q.second,2.1f,point) }
        val trail=path
        for(i in 1 until trail.size){
            val a=project(trail[i-1]); val b=project(trail[i])
            canvas.drawLine(a.first,a.second,b.first,b.second,track)
        }
        val cp=project(camera)
        canvas.drawCircle(cp.first,cp.second,8f,cameraPaint)
        canvas.drawText("SPARSE 3D MAP • RELATIVE SCALE",12f,28f,text)
        canvas.drawText("POINTS ${points.size}   PATH ${path.size}",12f,height-34f,text)
    }
}
