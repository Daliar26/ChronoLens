package com.chronolens.app.domain.model

import android.graphics.Bitmap
import android.graphics.PointF

enum class ComparisonMode(val title: String) {
    OVERLAY("Наложение"),
    DIFFERENCE("Разница"),
    SIDE_BY_SIDE("Рядом"),
    CAMERA("Камера")
}

data class TransformParams(
    val alpha: Float = 0.5f,
    val scale: Float = 1.0f,
    val rotationDeg: Float = 0f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f
)

data class LoadedPhoto(
    val bitmap: Bitmap,
    val origWidth: Int,
    val origHeight: Int
)

data class ComparisonUiState(
    val mode: ComparisonMode = ComparisonMode.OVERLAY,
    val photo1: LoadedPhoto? = null,
    val photo2: LoadedPhoto? = null,
    val guidePhoto: LoadedPhoto? = null,
    val transform: TransformParams = TransformParams(),
    val diffBitmap: Bitmap? = null,
    val diffThresholdPercent: Float = 15f,
    val changedAreaPercent: Float = 0f,
    val isComputingDiff: Boolean = false,
    val useNeuralTracking: Boolean = true,
    val isTrackingPoint: Boolean = false,
    val point1Normalized: PointF? = null,
    val point2Normalized: PointF? = null,
    val trackingConfidence: Float = 0f,
    val trackingMessage: String? = null,
    val autoZoomPhoto2: Boolean = false,
    val useFrontCamera: Boolean = false,
    val showRuleOfThirds: Boolean = true
)
