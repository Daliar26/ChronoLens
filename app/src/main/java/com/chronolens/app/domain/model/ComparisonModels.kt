package com.chronolens.app.domain.model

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
