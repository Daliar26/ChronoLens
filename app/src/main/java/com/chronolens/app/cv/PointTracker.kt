package com.chronolens.app.cv

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.*
import org.opencv.features2d.AKAZE
import org.opencv.features2d.DescriptorMatcher
import org.opencv.imgproc.Imgproc
import java.nio.FloatBuffer
import javax.inject.Inject
import javax.inject.Singleton

data class PointTrackOutput(
    val projectedPoint: PointF?,
    val confidence: Float,
    val lowTextureWarning: Boolean,
    val usedNeuralModel: Boolean
)

@Singleton
class PointTracker @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private var cachedHash: Int = 0
    private var cachedHomography: Mat? = null
    private var cachedInliers: Int = 0
    private var cachedNeural: Boolean = false

    private val ortEnv by lazy { OrtEnvironment.getEnvironment() }
    private val ortSession: OrtSession? by lazy {
        runCatching {
            val bytes = context.assets.open("superpoint_lightglue_fused.onnx").readBytes()
            val opts = OrtSession.SessionOptions().apply { runCatching { addNnapi() } }
            ortEnv.createSession(bytes, opts)
        }.getOrNull()
    }

    suspend fun trackPoint(
        bitmap1: Bitmap,
        bitmap2: Bitmap,
        pt1Norm: PointF,
        preferNeural: Boolean
    ): PointTrackOutput = withContext(Dispatchers.Default) {
        val mat1 = Mat()
        val mat2 = Mat()
        val gray1 = Mat()
        val gray2 = Mat()
        try {
            Utils.bitmapToMat(bitmap1, mat1)
            Utils.bitmapToMat(bitmap2, mat2)
            Imgproc.cvtColor(mat1, gray1, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.cvtColor(mat2, gray2, Imgproc.COLOR_RGBA2GRAY)

            val px1 = PointF(pt1Norm.x * bitmap1.width, pt1Norm.y * bitmap1.height)
            if (isLowTexture(gray1, px1)) {
                return@withContext PointTrackOutput(null, 0f, lowTextureWarning = true, usedNeuralModel = false)
            }

            val hash = bitmap1.hashCode() * 31 + bitmap2.hashCode() + if (preferNeural) 1 else 0
            if (hash != cachedHash || cachedHomography == null) {
                cachedHomography?.release()
                var neuralUsed = false
                var result: Pair<Mat?, Int>? = null
                if (preferNeural && ortSession != null) {
                    result = runCatching { computeOnnxHomography(gray1, gray2) }.getOrNull()
                    if (result?.first != null && result.second >= 8) neuralUsed = true
                }
                if (result == null || result.first == null || result.second < 8) {
                    result?.first?.release()
                    result = computeAkazeHomography(gray1, gray2)
                    neuralUsed = false
                }
                cachedHomography = result.first
                cachedInliers = result.second
                cachedNeural = neuralUsed
                cachedHash = hash
            }

            val h = cachedHomography
            if (h == null || h.empty() || cachedInliers < 8) {
                return@withContext PointTrackOutput(null, 0.1f, lowTextureWarning = false, usedNeuralModel = cachedNeural)
            }

            val src = MatOfPoint2f(Point(px1.x.toDouble(), px1.y.toDouble()))
            val dst = MatOfPoint2f()
            Core.perspectiveTransform(src, dst, h)
            val proj = dst.toArray().firstOrNull()
            src.release(); dst.release()

            val normPt = if (proj != null && proj.x in 0.0..bitmap2.width.toDouble() && proj.y in 0.0..bitmap2.height.toDouble()) {
                PointF((proj.x / bitmap2.width).toFloat(), (proj.y / bitmap2.height).toFloat())
            } else null

            PointTrackOutput(normPt, (cachedInliers / 40f).coerceIn(0f, 1f), lowTextureWarning = false, usedNeuralModel = cachedNeural)
        } finally {
            mat1.release(); mat2.release(); gray1.release(); gray2.release()
        }
    }

    private fun isLowTexture(gray: Mat, pt: PointF): Boolean {
        val x = (pt.x.toInt() - 24).coerceIn(0, (gray.cols() - 48).coerceAtLeast(0))
        val y = (pt.y.toInt() - 24).coerceIn(0, (gray.rows() - 48).coerceAtLeast(0))
        val roi = gray.submat(y, (y + 48).coerceAtMost(gray.rows()), x, (x + 48).coerceAtMost(gray.cols()))
        val lap = Mat(); val mean = MatOfDouble(); val std = MatOfDouble()
        try {
            Imgproc.Laplacian(roi, lap, CvType.CV_64F)
            Core.meanStdDev(lap, mean, std)
            val v = std.get(0, 0)[0]
            return v * v < 25.0
        } finally {
            roi.release(); lap.release(); mean.release(); std.release()
        }
    }

    private fun computeOnnxHomography(gray1: Mat, gray2: Mat): Pair<Mat?, Int> {
        val session = ortSession ?: return null to 0
        val w = 640; val h = 480
        val r1 = Mat(); val r2 = Mat()
        Imgproc.resize(gray1, r1, Size(w.toDouble(), h.toDouble()))
        Imgproc.resize(gray2, r2, Size(w.toDouble(), h.toDouble()))
        val buf = FloatBuffer.allocate(2 * w * h)
        val b1 = ByteArray(w * h).also { r1.get(0, 0, it) }
        val b2 = ByteArray(w * h).also { r2.get(0, 0, it) }
        r1.release(); r2.release()
        b1.forEach { buf.put((it.toInt() and 0xFF) / 255f) }
        b2.forEach { buf.put((it.toInt() and 0xFF) / 255f) }
        buf.rewind()

        val inputName = session.inputNames.first()
        val tensor = OnnxTensor.createTensor(ortEnv, buf, longArrayOf(2, 1, h.toLong(), w.toLong()))
        tensor.use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                @Suppress("UNCHECKED_CAST")
                val kps = res[0].value as? Array<Array<FloatArray>> ?: return null to 0
                @Suppress("UNCHECKED_CAST")
                val matches = res[1].value as? Array<LongArray> ?: return null to 0
                if (matches.size < 8) return null to matches.size
                val sx1 = gray1.cols().toFloat() / w; val sy1 = gray1.rows().toFloat() / h
                val sx2 = gray2.cols().toFloat() / w; val sy2 = gray2.rows().toFloat() / h
                val pts1 = mutableListOf<Point>(); val pts2 = mutableListOf<Point>()
                for (m in matches) {
                    val i0 = m[1].toInt(); val i1 = m[2].toInt()
                    pts1.add(Point((kps[0][i0][0] * sx1).toDouble(), (kps[0][i0][1] * sy1).toDouble()))
                    pts2.add(Point((kps[1][i1][0] * sx2).toDouble(), (kps[1][i1][1] * sy2).toDouble()))
                }
                val m1 = MatOfPoint2f(*pts1.toTypedArray())
                val m2 = MatOfPoint2f(*pts2.toTypedArray())
                val mask = Mat()
                val homography = Calib3d.findHomography(m1, m2, Calib3d.RANSAC, 4.0, mask)
                val inliers = Core.countNonZero(mask)
                m1.release(); m2.release(); mask.release()
                return homography to inliers
            }
        }
    }

    private fun computeAkazeHomography(gray1: Mat, gray2: Mat): Pair<Mat?, Int> {
        val akaze = AKAZE.create()
        val kp1 = MatOfKeyPoint(); val kp2 = MatOfKeyPoint()
        val d1 = Mat(); val d2 = Mat()
        val matches = mutableListOf<MatOfDMatch>()
        try {
            akaze.detectAndCompute(gray1, Mat(), kp1, d1)
            akaze.detectAndCompute(gray2, Mat(), kp2, d2)
            if (d1.empty() || d2.empty()) return null to 0
            DescriptorMatcher.create(DescriptorMatcher.BRUTEFORCE_HAMMING).knnMatch(d1, d2, matches, 2)
            val good = mutableListOf<DMatch>()
            for (m in matches) {
                val arr = m.toArray()
                if (arr.size >= 2 && arr[0].distance < 0.75f * arr[1].distance) good.add(arr[0])
                m.release()
            }
            if (good.size < 8) return null to good.size
            val k1 = kp1.toArray(); val k2 = kp2.toArray()
            val p1 = MatOfPoint2f(*good.map { k1[it.queryIdx].pt }.toTypedArray())
            val p2 = MatOfPoint2f(*good.map { k2[it.trainIdx].pt }.toTypedArray())
            val mask = Mat()
            val h = Calib3d.findHomography(p1, p2, Calib3d.RANSAC, 4.0, mask)
            val inliers = Core.countNonZero(mask)
            p1.release(); p2.release(); mask.release()
            return h to inliers
        } finally {
            kp1.release(); kp2.release(); d1.release(); d2.release()
        }
    }
}
