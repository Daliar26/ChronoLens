package com.chronolens.app.ui.comparison

import android.graphics.PointF
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chronolens.app.cv.ImageLoader
import com.chronolens.app.cv.OpenCvDiffEngine
import com.chronolens.app.cv.PointTracker
import com.chronolens.app.domain.model.ComparisonMode
import com.chronolens.app.domain.model.ComparisonUiState
import com.chronolens.app.domain.model.TransformParams
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ComparisonViewModel @Inject constructor(
    private val imageLoader: ImageLoader,
    private val diffEngine: OpenCvDiffEngine,
    private val pointTracker: PointTracker
) : ViewModel() {
    private val _uiState = MutableStateFlow(ComparisonUiState())
    val uiState: StateFlow<ComparisonUiState> = _uiState.asStateFlow()
    private var diffJob: Job? = null

    fun setMode(mode: ComparisonMode) {
        _uiState.update { it.copy(mode = mode) }
        if (mode == ComparisonMode.DIFFERENCE) scheduleDiff()
    }

    fun loadPhoto(slot: Int, uri: Uri) {
        viewModelScope.launch {
            val loaded = imageLoader.loadPhoto(uri) ?: return@launch
            _uiState.update {
                when (slot) {
                    1 -> it.copy(photo1 = loaded, point1Normalized = null, point2Normalized = null)
                    2 -> it.copy(photo2 = loaded, point2Normalized = null)
                    else -> it.copy(guidePhoto = loaded)
                }
            }
            if (_uiState.value.mode == ComparisonMode.DIFFERENCE) scheduleDiff()
        }
    }

    fun updateTransform(params: TransformParams) {
        _uiState.update { it.copy(transform = params) }
        if (_uiState.value.mode == ComparisonMode.DIFFERENCE) scheduleDiff()
    }

    fun updateDiffThreshold(percent: Float) {
        _uiState.update { it.copy(diffThresholdPercent = percent) }
        scheduleDiff()
    }

    fun resetTransform() {
        _uiState.update { it.copy(transform = TransformParams(), diffThresholdPercent = 15f, autoZoomPhoto2 = false) }
        if (_uiState.value.mode == ComparisonMode.DIFFERENCE) scheduleDiff()
    }

    fun toggleNeuralTracking(enabled: Boolean) = _uiState.update { it.copy(useNeuralTracking = enabled) }
    fun toggleCameraFacing() = _uiState.update { it.copy(useFrontCamera = !it.useFrontCamera) }
    fun toggleGrid() = _uiState.update { it.copy(showRuleOfThirds = !it.showRuleOfThirds) }
    fun dismissAutoZoom() = _uiState.update { it.copy(autoZoomPhoto2 = false) }

    fun onPhoto1Tap(nx: Float, ny: Float) {
        val p1 = _uiState.value.photo1?.bitmap ?: return
        val p2 = _uiState.value.photo2?.bitmap ?: return
        val pt1 = PointF(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
        _uiState.update { it.copy(point1Normalized = pt1, isTrackingPoint = true, trackingMessage = null) }

        viewModelScope.launch {
            val res = pointTracker.trackPoint(p1, p2, pt1, _uiState.value.useNeuralTracking)
            val engineName = if (res.usedNeuralModel) "ONNX" else "AKAZE"
            val pct = (res.confidence * 100).toInt()
            _uiState.update {
                it.copy(
                    isTrackingPoint = false,
                    point2Normalized = res.projectedPoint ?: pt1,
                    trackingConfidence = res.confidence,
                    autoZoomPhoto2 = !res.lowTextureWarning,
                    trackingMessage = when {
                        res.lowTextureWarning -> "Выберите точку с четкими контурами"
                        res.projectedPoint == null -> "Точка не найдена — поправьте маркер вручную"
                        else -> "Совпадение: $pct% ($engineName)"
                    }
                )
            }
        }
    }

    fun adjustPoint2(nx: Float, ny: Float) {
        _uiState.update { it.copy(point2Normalized = PointF(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))) }
    }

    private fun scheduleDiff() {
        val s = _uiState.value
        val b1 = s.photo1?.bitmap ?: return
        val b2 = s.photo2?.bitmap ?: return
        diffJob?.cancel()
        diffJob = viewModelScope.launch {
            delay(120)
            _uiState.update { it.copy(isComputingDiff = true) }
            val res = diffEngine.computeDifference(b1, b2, s.transform, s.diffThresholdPercent)
            _uiState.update { it.copy(diffBitmap = res.bitmap, changedAreaPercent = res.changedAreaPercent, isComputingDiff = false) }
        }
    }
}
