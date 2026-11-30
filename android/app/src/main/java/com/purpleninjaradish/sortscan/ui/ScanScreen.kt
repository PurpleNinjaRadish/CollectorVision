package com.purpleninjaradish.sortscan.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.purpleninjaradish.sortscan.MainViewModel
import com.purpleninjaradish.sortscan.ScanStatus
import com.purpleninjaradish.sortscan.catalog.CatalogMatch
import com.purpleninjaradish.sortscan.collection.Finish
import java.util.concurrent.Executors

@Composable
fun ScanScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasPermission = it }
    LaunchedEffect(Unit) {
        if (!hasPermission) launcher.launch(Manifest.permission.CAMERA)
    }
    if (!hasPermission) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("SortScan needs the camera to read cards.", textAlign = TextAlign.Center)
            Spacer(Modifier.padding(8.dp))
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
        }
        return
    }

    var torchOn by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        CameraFeed(torchOn = torchOn, onFrame = viewModel::processFrame)
        ScanOverlay(
            viewModel = viewModel,
            torchOn = torchOn,
            onToggleTorch = { torchOn = !torchOn },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun CameraFeed(torchOn: Boolean, onFrame: (Bitmap) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            keepScreenOn = true
        }
    }
    val executor = remember { Executors.newSingleThreadExecutor() }
    var camera by remember { mutableStateOf<Camera?>(null) }

    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()
            provider = cameraProvider
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        )
                        .build()
                )
                .build()
            analysis.setAnalyzer(executor) { image ->
                try {
                    val bitmap = image.toBitmap()
                    val rotation = image.imageInfo.rotationDegrees
                    val upright = if (rotation == 0) bitmap else {
                        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                    }
                    onFrame(upright)
                } catch (error: Throwable) {
                    android.util.Log.w("SortScan", "Frame failed", error)
                } finally {
                    image.close()
                }
            }
            cameraProvider.unbindAll()
            camera = cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            provider?.unbindAll()
            camera = null
        }
    }

    LaunchedEffect(camera, torchOn) {
        camera?.cameraControl?.enableTorch(torchOn)
    }

    AndroidView(factory = { previewView }, modifier = modifier.fillMaxSize())
}

@Composable
private fun ScanOverlay(
    viewModel: MainViewModel,
    torchOn: Boolean,
    onToggleTorch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scan by viewModel.scan.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val best = scan.matches.firstOrNull()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xE6101418), RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val crop = scan.crop
            if (crop != null && scan.status != ScanStatus.NO_CARD) {
                Image(
                    bitmap = crop.asImageBitmap(),
                    contentDescription = best?.card?.name ?: "Card in view",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.width(64.dp).aspectRatio(63f / 88f),
                )
            }
            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(statusLine(scan.status, best), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (best != null && scan.status != ScanStatus.NO_CARD) {
                    Text(
                        "${best.card.setCode.uppercase()} #${best.card.collectorNumber}  ·  match ${(best.score * 100).toInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "Scanned this session: ${scan.sessionCount}" + (scan.lastAdded?.let { "  ·  last: $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (scan.matches.isNotEmpty() && scan.status != ScanStatus.NO_CARD) {
            Text("Tap a printing to add it:", style = MaterialTheme.typography.labelMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                scan.matches.forEach { match ->
                    AssistChip(
                        onClick = { viewModel.addManually(match) },
                        label = { Text("${match.card.name} · ${match.card.setCode.uppercase()} ${match.card.collectorNumber}", maxLines = 1) },
                    )
                }
            }
        }

        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = settings.autoAdd,
                onClick = { viewModel.updateSettings { it.copy(autoAdd = !it.autoAdd) } },
                label = { Text(if (settings.autoAdd) "Auto-add on" else "Auto-add off") },
            )
            FilterChip(
                selected = settings.finish == Finish.FOIL,
                onClick = {
                    viewModel.updateSettings { it.copy(finish = if (it.finish == Finish.FOIL) Finish.NONFOIL else Finish.FOIL) }
                },
                label = { Text(if (settings.finish == Finish.FOIL) "Batch: foil" else "Batch: non-foil") },
            )
            OutlinedButton(onClick = onToggleTorch) { Text(if (torchOn) "Light off" else "Light on") }
        }
        Text(
            "Batch: ${settings.condition.label}, ${com.purpleninjaradish.sortscan.collection.Languages.name(settings.language)}. Change in Settings.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun statusLine(status: ScanStatus, best: CatalogMatch?): String = when (status) {
    ScanStatus.STARTING -> "Starting camera..."
    ScanStatus.NO_CARD -> "Hold a card in view"
    ScanStatus.MATCH -> best?.card?.name ?: "Card found"
    ScanStatus.UNSURE -> "Not sure: ${best?.card?.name ?: "?"}"
}
