package com.chronolens.app.cv

import android.graphics.Bitmap
import android.graphics.Matrix
import com.chronolens.app.domain.model.TransformParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import javax.inject.Inject
import javax.inject.Singleton

data class DiffResult(val bitmap: Bitmap, val changedAreaPercent: Float)

@Singleton
class OpenCvDiffEngine @Inject constructor() {
    suspend fun computeDifference(
        baseBitmap: Bitmap,
        overlayBitmap: Bitmap,
        transform: TransformParams,
        thresholdPercent: Float
    ): DiffResult = withContext(Dispatchers.Default) {
        val mat1 = Mat()
        val mat2Raw = Mat()
        val mat2Warped = Mat()
        val bgr1 = Mat()
        val bgr2 = Mat()
        val lab1 = Mat()
        val lab2 = Mat()
        val diffLab = Mat()
        val diffScore = Mat()
        val mask = Mat()
        val resultMat = Mat()

        try {
            Utils.bitmapToMat(baseBitmap, mat1)
            Utils.bitmapToMat(overlayBitmap, mat2Raw)

            val m = Matrix().apply {
                postScale(transform.scale, transform.scale, overlayBitmap.width / 2f, overlayBitmap.height / 2f)
                postRotate(transform.rotationDeg, overlayBitmap.width / 2f, overlayBitmap.height / 2f)
                postTranslate(transform.offsetX, transform.offsetY)
            }
            val vals = FloatArray(9).also { m.getValues(it) }
            val warpMat = Mat(2, 3, CvType.CV_64F).apply {
                put(0, 0,
                    vals[Matrix.MSCALE_X].toDouble(), vals[Matrix.MSKEW_X].toDouble(), vals[Matrix.MTRANS_X].toDouble(),
                    vals[Matrix.MSKEW_Y].toDouble(), vals[Matrix.MSCALE_Y].toDouble(), vals[Matrix.MTRANS_Y].toDouble()
                )
            }
            Imgproc.warpAffine(mat2Raw, mat2Warped, warpMat, mat1.size(), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(0.0, 0.0, 0.0, 0.0))
            warpMat.release()

            Imgproc.cvtColor(mat1, bgr1, Imgproc.COLOR_RGBA2BGR)
            Imgproc.cvtColor(mat2Warped, bgr2, Imgproc.COLOR_RGBA2BGR)
            Imgproc.cvtColor(bgr1, lab1, Imgproc.COLOR_BGR2Lab)
            Imgproc.cvtColor(bgr2, lab2, Imgproc.COLOR_BGR2Lab)

            Imgproc.GaussianBlur(lab1, lab1, Size(5.0, 5.0), 0.0)
            Imgproc.GaussianBlur(lab2, lab2, Size(5.0, 5.0), 0.0)
            Core.absdiff(lab1, lab2, diffLab)

            val channels = mutableListOf<Mat>()
            Core.split(diffLab, channels)
            Core.addWeighted(channels[0], 0.35, channels[1], 1.0, 0.0, diffScore)
            Core.add(diffScore, channels[2], diffScore)
            channels.forEach { it.release() }

            val minMax = Core.minMaxLoc(diffScore)
            val threshVal = (minMax.maxVal * (thresholdPercent / 100.0)).coerceAtLeast(1.0)
            Imgproc.threshold(diffScore, mask, threshVal, 255.0, Imgproc.THRESH_BINARY)
            mask.convertTo(mask, CvType.CV_8UC1)

            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, kernel)
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel)
            kernel.release()

            mat1.convertTo(resultMat, -1, 0.30, 0.0)
            val redOverlay = Mat(mat1.size(), mat1.type(), Scalar(255.0, 45.0, 45.0, 255.0))
            redOverlay.copyTo(resultMat, mask)
            redOverlay.release()

            val outBitmap = Bitmap.createBitmap(baseBitmap.width, baseBitmap.height, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(resultMat, outBitmap)
            val changedArea = (Core.countNonZero(mask).toFloat() / (mask.rows() * mask.cols())) * 100f
            DiffResult(outBitmap, changedArea)
        } finally {
            listOf(mat1, mat2Raw, mat2Warped, bgr1, bgr2, lab1, lab2, diffLab, diffScore, mask, resultMat).forEach { it.release() }
        }
    }
}
