package com.chronolens.app.ui.comparison

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.chronolens.app.domain.model.ComparisonMode
import com.chronolens.app.domain.model.ComparisonUiState
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ComparisonRoute(vm: ComparisonViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    var activeSlot by remember { mutableIntStateOf(1) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.loadPhoto(activeSlot, uri)
    }
    val pickPhoto: (Int) -> Unit = { slot ->
        activeSlot = slot
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Scaffold(
        topBar = {
            Surface(tonalElevation = 3.dp) {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    ComparisonMode.entries.forEachIndexed { idx, item ->
                        SegmentedButton(
                            selected = state.mode == item,
                            onClick = { vm.setMode(item) },
                            shape = SegmentedButtonDefaults.itemShape(idx, ComparisonMode.entries.size)
                        ) { Text(item.title, maxLines = 1) }
                    }
                }
            }
        }
    ) { padding ->
        if (isLandscape) {
            Row(Modifier.fillMaxSize().padding(padding)) {
                ViewportArea(state, vm, Modifier.weight(1f).fillMaxHeight())
                ControlPanel(state, vm, pickPhoto, Modifier.width(320.dp).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize().padding(padding)) {
                ViewportArea(state, vm, Modifier.fillMaxWidth().weight(1f))
                ControlPanel(state, vm, pickPhoto, Modifier.fillMaxWidth().heightIn(min = 190.dp, max = 290.dp))
            }
        }
    }
}

@Composable
private fun ViewportArea(state: ComparisonUiState, vm: ComparisonViewModel, modifier: Modifier) {
    Box(modifier.background(Color.Black).clipToBounds(), contentAlignment = Alignment.Center) {
        when (state.mode) {
            ComparisonMode.OVERLAY -> {
                if (state.photo1 == null) Text("Загрузите Фото 1 и Фото 2", color = Color.Gray)
                state.photo1?.let {
                    Image(it.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
                state.photo2?.let {
                    Image(
                        it.bitmap.asImageBitmap(), null,
                        Modifier.fillMaxSize().graphicsLayer {
                            alpha = state.transform.alpha
                            scaleX = state.transform.scale
                            scaleY = state.transform.scale
                            rotationZ = state.transform.rotationDeg
                            translationX = state.transform.offsetX
                            translationY = state.transform.offsetY
                        },
                        contentScale = ContentScale.Fit
                    )
                }
            }
            ComparisonMode.DIFFERENCE -> {
                if (state.isComputingDiff) CircularProgressIndicator()
                else if (state.diffBitmap != null) {
                    Image(state.diffBitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    Text(
                        "Изменения: ${"%.1f".format(state.changedAreaPercent)}%",
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color.Black.copy(0.6f)).padding(6.dp),
                        color = Color.White
                    )
                } else Text("Загрузите оба фото для анализа разницы", color = Color.Gray)
            }
            ComparisonMode.SIDE_BY_SIDE -> SideBySideView(state, vm)
            ComparisonMode.CAMERA -> CameraOverlayView(state, vm)
        }

        if (state.isTrackingPoint) {
            LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
        state.trackingMessage?.let { msg ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.9f),
                modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)
            ) {
                Text(msg, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun SideBySideView(state: ComparisonUiState, vm: ComparisonViewModel) {
    var syncScale by remember { mutableFloatStateOf(1f) }
    var syncOffset by remember { mutableStateOf(Offset.Zero) }

    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                syncScale = (syncScale * zoom).coerceIn(1f, 5f)
                syncOffset = if (syncScale > 1f) syncOffset + pan else Offset.Zero
            }
        }
    ) {
        Row(Modifier.fillMaxSize()) {
            Box(
                Modifier.weight(1f).fillMaxHeight().clipToBounds().pointerInput(state.photo1) {
                    detectTapGestures { pos -> vm.onPhoto1Tap(pos.x / size.width, pos.y / size.height) }
                }
            ) {
                state.photo1?.let {
                    Image(
                        it.bitmap.asImageBitmap(), null,
                        Modifier.fillMaxSize().graphicsLayer {
                            scaleX = syncScale; scaleY = syncScale
                            translationX = syncOffset.x; translationY = syncOffset.y
                        },
                        contentScale = ContentScale.Fit
                    )
                }
            }
            Box(
                Modifier.weight(1f).fillMaxHeight().clipToBounds().pointerInput(state.photo2, state.autoZoomPhoto2) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        vm.adjustPoint2(change.position.x / size.width, change.position.y / size.height)
                    }
                }
            ) {
                val p2Zoom = if (state.autoZoomPhoto2) 2.5f else syncScale
                val p2 = state.point2Normalized
                state.photo2?.let {
                    Image(
                        it.bitmap.asImageBitmap(), null,
                        Modifier.fillMaxSize().graphicsLayer {
                            scaleX = p2Zoom; scaleY = p2Zoom
                            if (state.autoZoomPhoto2 && p2 != null) {
                                translationX = (0.5f - p2.x) * size.width * (p2Zoom - 1f)
                                translationY = (0.5f - p2.y) * size.height * (p2Zoom - 1f)
                            } else {
                                translationX = syncOffset.x; translationY = syncOffset.y
                            }
                        },
                        contentScale = ContentScale.Fit
                    )
                }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val halfW = size.width / 2f
            val pt1 = state.point1Normalized?.let { Offset(it.x * halfW, it.y * size.height) }
            val pt2 = state.point2Normalized?.let { Offset(halfW + it.x * halfW, it.y * size.height) }
            if (pt1 != null && pt2 != null) {
                drawLine(Color.Yellow.copy(0.75f), pt1, pt2, strokeWidth = 2.dp.toPx())
            }
            listOfNotNull(pt1, pt2).forEach { c ->
                drawCircle(Color.Red, radius = 8.dp.toPx(), center = c)
                drawLine(Color.White, Offset(c.x - 14.dp.toPx(), c.y), Offset(c.x + 14.dp.toPx(), c.y), 2.dp.toPx())
                drawLine(Color.White, Offset(c.x, c.y - 14.dp.toPx()), Offset(c.x, c.y + 14.dp.toPx()), 2.dp.toPx())
            }
        }
    }
}

@Composable
private fun CameraOverlayView(state: ComparisonUiState, vm: ComparisonViewModel) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasPermission = it }
    LaunchedEffect(Unit) { if (!hasPermission) permLauncher.launch(Manifest.permission.CAMERA) }

    if (!hasPermission) {
        Button(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) { Text("Разрешить камеру") }
        return
    }

    var rollDeg by remember { mutableFloatStateOf(0f) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val r = FloatArray(9); val o = FloatArray(3)
                SensorManager.getRotationMatrixFromVector(r, e.values)
                SensorManager.getOrientation(r, o)
                rollDeg = Math.toDegrees(o[2].toDouble()).toFloat()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }

    val imageCapture = remember { ImageCapture.Builder().build() }
    val previewView = remember { PreviewView(context) }

    LaunchedEffect(state.useFrontCamera) {
        val provider = ProcessCameraProvider.getInstance(context).get()
        val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
        val selector = if (state.useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        provider.unbindAll()
        provider.bindToLifecycle(context as LifecycleOwner, selector, preview, imageCapture)
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        state.guidePhoto?.let {
            Image(
                it.bitmap.asImageBitmap(), null,
                Modifier.fillMaxSize().graphicsLayer {
                    alpha = state.transform.alpha
                    scaleX = state.transform.scale; scaleY = state.transform.scale
                    rotationZ = state.transform.rotationDeg
                    translationX = state.transform.offsetX; translationY = state.transform.offsetY
                },
                contentScale = ContentScale.Fit
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            if (state.showRuleOfThirds) {
                val grid = Color.White.copy(0.35f)
                for (i in 1..2) {
                    drawLine(grid, Offset(size.width * i / 3f, 0f), Offset(size.width * i / 3f, size.height), 1.dp.toPx())
                    drawLine(grid, Offset(0f, size.height * i / 3f), Offset(size.width, size.height * i / 3f), 1.dp.toPx())
                }
            }
            val color = if (abs(rollDeg) < 1.5f) Color(0xFF4CAF50) else Color(0xFFFFC107)
            val c = Offset(size.width / 2f, size.height / 2f)
            rotate(-rollDeg, c) { drawLine(color, Offset(c.x - 40.dp.toPx(), c.y), Offset(c.x + 40.dp.toPx(), c.y), 2.5.dp.toPx()) }
        }
        Row(Modifier.align(Alignment.BottomCenter).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalIconButton(onClick = vm::toggleCameraFacing) { Icon(Icons.Default.Cameraswitch, null) }
            FloatingActionButton(onClick = { captureToGallery(context, imageCapture) }) { Icon(Icons.Default.CameraAlt, null) }
            FilledTonalIconButton(onClick = vm::toggleGrid) { Icon(Icons.Default.GridOn, null) }
        }
    }
}

private fun captureToGallery(context: Context, capture: ImageCapture) {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "ChronoLens_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ChronoLens")
    }
    val opts = ImageCapture.OutputFileOptions.Builder(context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values).build()
    capture.takePicture(opts, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(r: ImageCapture.OutputFileResults) { Toast.makeText(context, "Сохранено в галерею", Toast.LENGTH_SHORT).show() }
        override fun onError(e: ImageCaptureException) { Toast.makeText(context, "Ошибка: ${e.message}", Toast.LENGTH_SHORT).show() }
    })
}

@Composable
private fun ControlPanel(state: ComparisonUiState, vm: ComparisonViewModel, pickPhoto: (Int) -> Unit, modifier: Modifier) {
    val t = state.transform
    Surface(tonalElevation = 6.dp, modifier = modifier) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { pickPhoto(1) }, modifier = Modifier.weight(1f)) {
                    Text(state.photo1?.let { "Ф1: ${it.origWidth}×${it.origHeight}" } ?: "Фото 1", maxLines = 1)
                }
                OutlinedButton(onClick = { pickPhoto(2) }, modifier = Modifier.weight(1f)) {
                    Text(state.photo2?.let { "Ф2: ${it.origWidth}×${it.origHeight}" } ?: "Фото 2", maxLines = 1)
                }
                OutlinedButton(onClick = { pickPhoto(3) }, modifier = Modifier.weight(1f)) {
                    Text(state.guidePhoto?.let { "Ориент." } ?: "Ориентир", maxLines = 1)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = state.useNeuralTracking, onCheckedChange = vm::toggleNeuralTracking)
                    Spacer(Modifier.width(6.dp))
                    Text("ONNX (Зима/Лето)", style = MaterialTheme.typography.labelMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (state.autoZoomPhoto2) {
                        FilledTonalButton(onClick = vm::dismissAutoZoom) { Text("Сброс зума") }
                    }
                    FilledTonalButton(onClick = vm::resetTransform) { Text("Сброс") }
                }
            }
            if (state.mode == ComparisonMode.OVERLAY || state.mode == ComparisonMode.CAMERA) {
                PrecisionSlider("Прозрачность", t.alpha * 100f, 0f..100f, 1f, "%") { vm.updateTransform(t.copy(alpha = it / 100f)) }
            }
            if (state.mode == ComparisonMode.DIFFERENCE) {
                PrecisionSlider("Порог различий", state.diffThresholdPercent, 1f..100f, 1f, "%", vm::updateDiffThreshold)
            }
            PrecisionSlider("Масштаб", t.scale * 100f, 20f..300f, 1f, "%") { vm.updateTransform(t.copy(scale = it / 100f)) }
            PrecisionSlider("Поворот", t.rotationDeg, -180f..180f, 0.5f, "°") { vm.updateTransform(t.copy(rotationDeg = it)) }
            PrecisionSlider("Сдвиг X", t.offsetX, -500f..500f, 1f, "px") { vm.updateTransform(t.copy(offsetX = it)) }
            PrecisionSlider("Сдвиг Y", t.offsetY, -500f..500f, 1f, "px") { vm.updateTransform(t.copy(offsetY = it)) }
        }
    }
}

@Composable
private fun PrecisionSlider(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, step: Float, unit: String, onChange: (Float) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(if (step < 1f) "%.1f%s".format(value, unit) else "${value.roundToInt()}$unit", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledIconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onChange((value - step).coerceIn(range)) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Remove, null)
            }
            Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f))
            FilledIconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onChange((value + step).coerceIn(range)) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Add, null)
            }
        }
    }
}
