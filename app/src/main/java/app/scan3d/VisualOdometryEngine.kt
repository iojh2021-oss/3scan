package app.scan3d

import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import kotlin.math.sqrt

/**
 * Monocular visual-odometry prototype.
 * Translation is up-to-scale: the essential matrix cannot provide metric distance
 * without a known baseline/depth/scale reference.
 */
class VisualOdometryEngine {
    data class Result(
        val tracking: Boolean,
        val x: Float,
        val y: Float,
        val z: Float,
        val inliers: Int,
        val mapPoints: List<FloatArray>,
        val trajectory: List<FloatArray>,
        val message: String
    )

    private val orb = ORB.create(850)
    private val matcher = BFMatcher.create(Core.NORM_HAMMING, false)
    private var previousGray: Mat? = null
    private var previousDescriptors: Mat? = null
    private var previousKeypoints: Array<org.opencv.core.KeyPoint> = emptyArray()
    private var cameraRotation = identity3()
    private val cameraCenter = doubleArrayOf(0.0, 0.0, 0.0)
    private val cloud = ArrayList<FloatArray>()
    private val path = ArrayList<FloatArray>()
    private var frameIndex = 0

    @Synchronized
    fun processLuma(bytes: ByteArray, width: Int, height: Int): Result {
        if (width < 80 || height < 80) return result(false, 0, "Frame too small")
        val gray = Mat(height, width, CvType.CV_8UC1)
        gray.put(0, 0, bytes)
        val keypoints = MatOfKeyPoint()
        val descriptors = Mat()
        try {
            orb.detectAndCompute(gray, Mat(), keypoints, descriptors)
            val currentKeys = keypoints.toArray()
            val oldDesc = previousDescriptors
            val oldGray = previousGray
            if (oldDesc == null || oldGray == null || oldDesc.empty() || descriptors.empty()) {
                replacePrevious(gray, descriptors, currentKeys)
                frameIndex++
                return result(false, 0, "Finding stable features…")
            }

            val pairs = ArrayList<org.opencv.core.DMatch>()
            val knn = ArrayList<MatOfDMatch>()
            matcher.knnMatch(oldDesc, descriptors, knn, 2)
            for (m in knn) {
                val a = m.toArray()
                if (a.size >= 2 && a[0].distance < 0.72f * a[1].distance) pairs.add(a[0])
                m.release()
            }
            if (pairs.size < 12) {
                replacePrevious(gray, descriptors, currentKeys)
                frameIndex++
                return result(false, pairs.size, "Hold steady texture in view; need more matches")
            }

            val oldPoints = pairs.map { previousKeypoints[it.queryIdx].pt }
            val newPoints = pairs.map { currentKeys[it.trainIdx].pt }
            val p1 = MatOfPoint2f(*oldPoints.toTypedArray())
            val p2 = MatOfPoint2f(*newPoints.toTypedArray())
            val k = cameraMatrix(width, height)
            val mask = Mat()
            val essential = Calib3d.findEssentialMat(p1, p2, k, Calib3d.RANSAC, 0.999, 1.5, 1000)
            val rotation = Mat()
            val translation = Mat()
            val inliers = if (!essential.empty()) {
                Calib3d.recoverPose(essential, p1, p2, k, rotation, translation, mask)
            } else 0

            if (inliers >= 8) {
                val r = DoubleArray(9)
                rotation.get(0, 0, r)
                val t = DoubleArray(3)
                translation.get(0, 0, t)
                val oldWorldRotation = cameraRotation
                val rt = transpose3(r)
                val previousCameraCenter = cameraCenter.clone()
                val worldDelta = multiply3(oldWorldRotation, doubleArrayOf(-t[0], -t[1], -t[2]))
                for (i in 0..2) cameraCenter[i] += worldDelta[i]
                cameraRotation = multiply3x3(oldWorldRotation, rt)
                triangulatePairs(oldPoints, newPoints, r, t, k, oldWorldRotation, previousCameraCenter, width, height)
                path.add(floatArrayOf(cameraCenter[0].toFloat(), cameraCenter[1].toFloat(), cameraCenter[2].toFloat()))
                if (path.size > 1200) path.removeAt(0)
            }

            essential.release(); rotation.release(); translation.release()
            mask.release(); p1.release(); p2.release(); k.release()
            replacePrevious(gray, descriptors, currentKeys)
            frameIndex++
            return result(inliers >= 8, inliers, if (inliers >= 8) "Visual tracking • relative scale" else "Tracking weak • move slowly with overlap")
        } catch (e: Exception) {
            gray.release()
            descriptors.release()
            return result(false, 0, "Vision error: ${e.javaClass.simpleName}")
        } finally {
            keypoints.release()
        }
    }

    private fun triangulatePairs(
        oldPoints: List<Point>, newPoints: List<Point>, r: DoubleArray, t: DoubleArray,
        k: Mat, oldWorldRotation: DoubleArray, previousCameraCenter: DoubleArray, width: Int, height: Int
    ) {
        try {
            val p1 = Mat(3, 4, CvType.CV_64F)
            val p2 = Mat(3, 4, CvType.CV_64F)
            val e1 = doubleArrayOf(1.0,0.0,0.0,0.0, 0.0,1.0,0.0,0.0, 0.0,0.0,1.0,0.0)
            val e2 = doubleArrayOf(r[0],r[1],r[2],t[0], r[3],r[4],r[5],t[1], r[6],r[7],r[8],t[2])
            p1.put(0,0,*e1); p2.put(0,0,*e2)
            val kp1 = Mat(); val kp2 = Mat()
            Core.gemm(k, p1, 1.0, Mat(), 0.0, kp1)
            Core.gemm(k, p2, 1.0, Mat(), 0.0, kp2)
            val a = MatOfPoint2f(*oldPoints.toTypedArray())
            val b = MatOfPoint2f(*newPoints.toTypedArray())
            val homogeneous = Mat()
            Calib3d.triangulatePoints(kp1, kp2, a, b, homogeneous)
            val limit = minOf(homogeneous.cols(), 80)
            for (i in 0 until limit) {
                val v = DoubleArray(4) { row -> homogeneous.get(row, i)[0] }
                if (kotlin.math.abs(v[3]) < 1e-8) continue
                val local = doubleArrayOf(v[0]/v[3], v[1]/v[3], v[2]/v[3])
                if (local.any { it.isNaN() || it.isInfinite() }) continue
                val worldOffset = multiply3(oldWorldRotation, local)
                val world = floatArrayOf(
                    (previousCameraCenter[0] + worldOffset[0]).toFloat(),
                    (previousCameraCenter[1] + worldOffset[1]).toFloat(),
                    (previousCameraCenter[2] + worldOffset[2]).toFloat()
                )
                if (world.all { it.isFinite() } && world.maxOf { kotlin.math.abs(it) } < 30f) cloud.add(world)
            }
            while (cloud.size > 3500) cloud.removeAt(0)
            p1.release(); p2.release(); kp1.release(); kp2.release()
            a.release(); b.release(); homogeneous.release()
        } catch (_: Exception) {
            // Pose tracking remains useful even if a frame pair cannot be triangulated.
        }
    }

    private fun cameraMatrix(w: Int, h: Int): Mat {
        val f = 0.92 * maxOf(w, h)
        return Mat(3,3,CvType.CV_64F).apply {
            put(0,0, *doubleArrayOf(f,0.0,w/2.0, 0.0,f,h/2.0, 0.0,0.0,1.0))
        }
    }

    private fun replacePrevious(gray: Mat, descriptors: Mat, keys: Array<org.opencv.core.KeyPoint>) {
        previousGray?.release()
        previousDescriptors?.release()
        previousGray = gray
        previousDescriptors = descriptors
        previousKeypoints = keys
    }

    private fun result(ok: Boolean, inliers: Int, message: String) = Result(
        ok, cameraCenter[0].toFloat(), cameraCenter[1].toFloat(), cameraCenter[2].toFloat(),
        inliers, cloud.map { it.clone() }, path.map { it.clone() }, message
    )

    @Synchronized fun reset() {
        previousGray?.release(); previousDescriptors?.release()
        previousGray = null; previousDescriptors = null; previousKeypoints = emptyArray()
        cameraRotation = identity3()
        cameraCenter.fill(0.0); cloud.clear(); path.clear(); frameIndex = 0
    }

    private fun identity3() = doubleArrayOf(1.0,0.0,0.0, 0.0,1.0,0.0, 0.0,0.0,1.0)
    private fun transpose3(a: DoubleArray) = doubleArrayOf(a[0],a[3],a[6], a[1],a[4],a[7], a[2],a[5],a[8])
    private fun multiply3(a: DoubleArray, v: DoubleArray) = doubleArrayOf(
        a[0]*v[0]+a[1]*v[1]+a[2]*v[2], a[3]*v[0]+a[4]*v[1]+a[5]*v[2], a[6]*v[0]+a[7]*v[1]+a[8]*v[2]
    )
    private fun multiply3x3(a: DoubleArray, b: DoubleArray): DoubleArray {
        val o = DoubleArray(9)
        for (r in 0..2) for (c in 0..2) for (k in 0..2) o[r*3+c] += a[r*3+k]*b[k*3+c]
        return o
    }
}
