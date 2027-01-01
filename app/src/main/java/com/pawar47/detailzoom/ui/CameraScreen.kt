package com.pawar47.detailzoom.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.pawar47.detailzoom.AppScreen
import com.pawar47.detailzoom.CameraUiState
import com.pawar47.detailzoom.DetailZoomViewModel
import com.pawar47.detailzoom.camera.FormatPreference
import com.pawar47.detailzoom.camera.GrayFrame
import com.pawar47.detailzoom.camera.Orientation
import com.pawar47.detailzoom.camera.ZoomMath
import com.pawar47.detailzoom.model.CaptureMode
import com.pawar47.detailzoom.storage.CaptureRecord
import com.pawar47.detailzoom.ui.theme.AiBlue
import com.pawar47.detailzoom.ui.theme.Alert
import com.pawar47.detailzoom.ui.theme.Brass
import com.pawar47.detailzoom.ui.theme.Ink
import com.pawar47.detailzoom.ui.theme.Line
import com.pawar47.detailzoom.ui.theme.Mist
import com.pawar47.detailzoom.ui.theme.Panel
import com.pawar47.detailzoom.ui.theme.PanelRaised
import com.pawar47.detailzoom.ui.theme.Paper
import com.pawar47.detailzoom.ui.theme.Steady
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun CameraScreen(vm: DetailZoomViewModel, state: CameraUiState) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var showSettings by remember { mutableStateOf(false) }
    var showEv by remember { mutableStateOf(false) }
    var permissionDeniedOnce by rememberSaveable { mutableStateOf(false) }
    var permissionRequested by rememberSaveable { mutableStateOf(false) }
    var surfaceReady by remember { mutableStateOf(false) }
    var textureView by remember { mutableStateOf<TextureView?>(null) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var overviewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusBoxSize by remember { mutableStateOf(IntSize.Zero) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.onPermissionResult(granted)
        if (!granted) permissionDeniedOnce = true
    }

    fun refreshPermission() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        vm.onPermissionResult(granted)
    }

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            vm.onPermissionResult(true)
        } else if (!permissionRequested) {
            permissionRequested = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.onCameraScreenResumed()
                Lifecycle.Event.ON_RESUME -> refreshPermission()
                Lifecycle.Event.ON_STOP -> vm.onCameraScreenPaused()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.onCameraScreenPaused()
        }
    }

    // Preview snapshots for moon detection, subject tracking and the static 1x overview map.
    val info = state.openedInfo
    LaunchedEffect(info != null) {
        while (isActive && info != null) {
            delay(650)
            val tv = textureView ?: continue
            if (!surfaceReady || tv.width <= 0 || tv.height <= 0) continue
            try {
                // Keep the snapshot aspect equal to the upright viewfinder so roundness and
                // tracking coordinates match what the user sees.
                val curInfo = vm.state.value.openedInfo ?: continue
                val curAspect = uprightPreviewAspect(curInfo)
                val snapW = if (curAspect >= 1f) 160 else 120
                val snapH = (snapW / curAspect).roundToInt().coerceIn(48, 240)
                val small = Bitmap.createBitmap(snapW, snapH, Bitmap.Config.ARGB_8888)
                if (tv.getBitmap(small) != null) {
                    val pixels = IntArray(small.width * small.height)
                    small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
                    val luma = FloatArray(pixels.size)
                    for (i in pixels.indices) {
                        val p = pixels[i]
                        val r = ((p shr 16) and 0xFF) / 255f
                        val g = ((p shr 8) and 0xFF) / 255f
                        val b = (p and 0xFF) / 255f
                        luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
                    }
                    vm.onPreviewSnapshot(GrayFrame(small.width, small.height, luma))
                    val cur = vm.state.value
                    if (cur.settings.overviewMap && cur.zoomWithinLens <= 1.05) {
                        overviewBitmap = small.copy(Bitmap.Config.ARGB_8888, false)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(950)
            focusPoint = null
        }
    }

    val lens = state.lenses.firstOrNull { it.id == state.selectedLensId }
    val previewAspect = uprightPreviewAspect(info)
    val overallZoom = state.effectiveEquivZoom * state.zoomWithinLens
    val isBusy = state.progress != null || state.waitingForSteady
    val format = info?.captureFormat ?: "yuv"
    val profile = state.profile
    val autoFrames = if (profile != null) {
        if (format == "raw") profile.rawBurstFrames else profile.yuvBurstFrames
    } else 6
    var plannedFrames = if (state.settings.burstFrames > 0) state.settings.burstFrames else autoFrames
    if (state.mode == CaptureMode.LOW_LIGHT || state.mode == CaptureMode.TRIPOD) plannedFrames += 2
    plannedFrames = plannedFrames.coerceIn(1, 12)

    Box(modifier = Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.mode.title.uppercase(Locale.US),
                        style = MaterialTheme.typography.labelSmall,
                        color = Brass,
                    )
                    val strategy = when {
                        info == null -> "Opening camera…"
                        format == "raw" -> "RAW burst · $plannedFrames frames"
                        else -> "YUV burst · $plannedFrames frames"
                    }
                    val aiLabel = if (state.settings.aiEnabled) " · AI refine" else ""
                    Text(
                        text = (info?.effectiveLabel ?: "Camera") + " · " + strategy + aiLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = Mist,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconCircleButton(Icons.Outlined.PhotoLibrary, "Gallery", enabled = !isBusy) { vm.openGallery() }
                Spacer(Modifier.width(8.dp))
                IconCircleButton(Icons.Outlined.Info, "Info", enabled = !isBusy) { vm.openInfo() }
            }

            // Viewfinder
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(previewAspect.coerceIn(0.5f, 2.2f))
                    .background(Color.Black),
            ) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                                    surfaceReady = true
                                    vm.attachPreview(surface, width, height)
                                }

                                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                                }

                                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                    surfaceReady = false
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { viewSize = it },
                    update = { tv ->
                        textureView = tv
                    },
                )

                LaunchedEffect(info?.previewWidth, info?.previewHeight, info?.sensorOrientation, viewSize, surfaceReady) {
                    val tv = textureView
                    if (tv != null && info != null && viewSize.width > 0 && viewSize.height > 0) {
                        // TextureView already receives the camera buffer rotated upright for the
                        // device's natural orientation. The extra matrix only compensates for the
                        // display rotation (Camera2Basic configureTransform), so passing the sensor
                        // orientation here double-rotated the preview (upside down / sideways).
                        val displayRot = Orientation.displayRotationDegrees(context)
                        applyPreviewTransform(tv, info.previewWidth, info.previewHeight, displayRot, viewSize.width, viewSize.height)
                    }
                }

                // Gestures: tap to focus / track, pinch to zoom, double tap toggle.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { focusBoxSize = it }
                        .pointerInputCompat(vm, focusBoxSize) { nx, ny, raw ->
                            vm.onFocusTap(nx, ny)
                            focusPoint = raw
                        },
                )

                if (state.settings.grid) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val c = Color.White.copy(alpha = 0.22f)
                        for (i in 1..2) {
                            val x = size.width * i / 3f
                            val y = size.height * i / 3f
                            drawLine(c, Offset(x, 0f), Offset(x, size.height), 1f)
                            drawLine(c, Offset(0f, y), Offset(size.width, y), 1f)
                        }
                    }
                }

                focusPoint?.let { fp ->
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(color = Brass.copy(alpha = 0.9f), radius = 26.dp.toPx(), center = fp, style = Stroke(2.dp.toPx()))
                        drawCircle(color = Color.White.copy(alpha = 0.5f), radius = 3.dp.toPx(), center = fp)
                    }
                }

                state.tracking?.takeIf { it.found }?.let { tr ->
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val x = tr.x.coerceIn(0f, 1f) * size.width
                        val y = tr.y.coerceIn(0f, 1f) * size.height
                        val r = 22.dp.toPx()
                        val len = 8.dp.toPx()
                        val col = Brass.copy(alpha = 0.9f)
                        val w = 2.dp.toPx()
                        drawLine(col, Offset(x - r, y - r), Offset(x - r + len, y - r), w)
                        drawLine(col, Offset(x - r, y - r), Offset(x - r, y - r + len), w)
                        drawLine(col, Offset(x + r, y - r), Offset(x + r - len, y - r), w)
                        drawLine(col, Offset(x + r, y - r), Offset(x + r, y - r + len), w)
                        drawLine(col, Offset(x - r, y + r), Offset(x - r + len, y + r), w)
                        drawLine(col, Offset(x - r, y + r), Offset(x - r, y + r - len), w)
                        drawLine(col, Offset(x + r, y + r), Offset(x + r - len, y + r), w)
                        drawLine(col, Offset(x + r, y + r), Offset(x + r, y + r - len), w)
                    }
                }

                // Static 1x overview map (captured while at 1x; not a live second stream).
                if (state.settings.overviewMap && state.zoomWithinLens > 1.3 && overviewBitmap != null && state.progress == null) {
                    val shape = RoundedCornerShape(8.dp)
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .width(84.dp)
                            .aspectRatio(previewAspect.coerceIn(0.5f, 2.2f))
                            .clip(shape)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .border(1.dp, Color.White.copy(alpha = 0.25f), shape),
                    ) {
                        Image(
                            bitmap = overviewBitmap!!.asImageBitmap(),
                            contentDescription = "Static 1x overview with current crop",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val c = ZoomMath.cropRect(0, 0, 1000, 1000, state.zoomWithinLens, state.biasX, state.biasY)
                            val x0 = c[0] / 1000f
                            val y0 = c[1] / 1000f
                            val x1 = (c[0] + c[2]) / 1000f
                            val y1 = (c[1] + c[3]) / 1000f
                            val rot = info?.let {
                                Orientation.outputRotationDegrees(it.sensorOrientation, Orientation.displayRotationDegrees(context))
                            } ?: 0
                            val r = Orientation.sensorRectToUpright(
                                x0.toDouble(), y0.toDouble(), x1.toDouble(), y1.toDouble(), rot
                            )
                            drawRect(
                                color = Brass,
                                topLeft = Offset(r[0] * size.width, r[1] * size.height),
                                size = Size(r[2] * size.width, r[3] * size.height),
                                style = Stroke(1.6.dp.toPx()),
                            )
                        }
                        Text(
                            "1× ref",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.9f),
                            modifier = Modifier.align(Alignment.BottomStart).padding(3.dp).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(3.dp)).padding(horizontal = 3.dp),
                        )
                    }
                }

                // Stability indicator
                if (info != null && state.progress == null) {
                    val g = state.gyro
                    val label = when {
                        !g.available -> "Stability sensor unavailable"
                        g.stable -> "Steady"
                        else -> "Motion — hold still"
                    }
                    val dotColor = when {
                        !g.available -> Mist.copy(alpha = 0.5f)
                        g.stable -> Steady
                        else -> Brass
                    }
                    Row(
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                        Spacer(Modifier.width(6.dp))
                        Text(label, style = MaterialTheme.typography.labelSmall, color = Paper)
                    }
                }

                // Permission panel
                if (!state.hasPermission) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.78f)), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Icon(Icons.Outlined.CameraAlt, contentDescription = null, tint = Brass, modifier = Modifier.size(36.dp))
                            Spacer(Modifier.height(10.dp))
                            Text("Camera access is needed", style = MaterialTheme.typography.titleMedium, color = Paper)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "DetailZoom captures and reconstructs photos entirely on this device. No internet permission is requested.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Mist,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(14.dp))
                            val permanentlyDenied = permissionDeniedOnce && activity != null &&
                                !activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                            if (permanentlyDenied) {
                                Pill("Open app settings", selected = true) {
                                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = Uri.fromParts("package", context.packageName, null)
                                    }
                                    context.startActivity(intent)
                                }
                            } else {
                                Pill("Allow camera", selected = true) {
                                    permissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            }
                        }
                    }
                }

                // Waiting-for-stability / processing overlay
                val waiting = state.waitingForSteady
                val progress = state.progress
                if (waiting || progress != null) {
                    Surface(
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = Panel.copy(alpha = 0.94f),
                        tonalElevation = 2.dp,
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            val title = if (waiting) "Hold steady — capturing when stable" else progress?.title ?: ""
                            Text(title, style = MaterialTheme.typography.titleSmall, color = Paper, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            val frac = if (waiting) state.waitFraction.coerceIn(0f, 1f) else (progress?.fraction ?: 0f).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                color = if (waiting) Brass else AiBlue,
                                trackColor = PanelRaised,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    if (waiting) "Auto-captures in at most 2.2 s" else "Keep DetailZoom open",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Mist,
                                )
                                Text("${(frac * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = Mist)
                            }
                        }
                    }
                }
            }

            // Controls (scrollable to stay usable on small screens / large font scales)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .navigationBarsPadding(),
            ) {
                state.banner?.let { banner ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = PanelRaised,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
                            Text(banner, style = MaterialTheme.typography.bodySmall, color = Paper, modifier = Modifier.weight(1f))
                            IconButton(onClick = { vm.dismissBanner() }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.Close, contentDescription = "Dismiss", tint = Mist, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                if (state.enumerationNote != null && state.banner == null) {
                    Text(state.enumerationNote, style = MaterialTheme.typography.bodySmall, color = Mist, modifier = Modifier.padding(bottom = 6.dp))
                }

                if (state.moonHint && state.mode != CaptureMode.MOON && info != null) {
                    Row(
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(50))
                            .background(PanelRaised)
                            .clickable(enabled = !isBusy) { vm.acceptMoonSuggestion() }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(Paper))
                        Spacer(Modifier.width(8.dp))
                        Text("Bright moon-like source detected — try Moon mode", style = MaterialTheme.typography.labelMedium, color = Paper)
                    }
                }

                // Mode chips
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (m in CaptureMode.entries) {
                        Pill(
                            text = m.title,
                            selected = state.mode == m,
                            enabled = !isBusy,
                            onClick = { vm.selectMode(m) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))

                // Lens chips (only if more than one physical/tele choice)
                if (state.lenses.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("LENS", style = MaterialTheme.typography.labelSmall, color = Mist, modifier = Modifier.padding(end = 2.dp))
                        for (l in state.lenses) {
                            Pill(
                                text = l.label,
                                selected = state.selectedLensId == l.id,
                                enabled = !isBusy,
                                accent = Brass,
                                onClick = { vm.selectLens(l) },
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }

                // Zoom row
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("ZOOM", style = MaterialTheme.typography.labelSmall, color = Mist, modifier = Modifier.padding(end = 2.dp))
                    for (stop in state.zoomStops) {
                        val selected = abs(stop - state.zoomWithinLens) < 0.04
                        Pill(
                            text = ZoomMath.displayZoom(state.effectiveEquivZoom * stop),
                            selected = selected,
                            enabled = !isBusy,
                            onClick = { vm.setZoom(stop) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        val teleSelected = lens?.isTele == true && info?.logicalFallback != true
                        val srLimit = info?.let { ZoomMath.srWithinLens(it.capturePixels) } ?: 4.0
                        Text(
                            text = ZoomMath.zoomTypeLabel(state.effectiveEquivZoom, state.zoomWithinLens, teleSelected, srLimit),
                            style = MaterialTheme.typography.labelMedium,
                            color = Brass,
                        )
                        Text(
                            text = "Current ${ZoomMath.displayZoom(overallZoom)} · Output up to ${((profile?.maxOutputPixels ?: 0) / 1_000_000.0)} MP",
                            style = MaterialTheme.typography.bodySmall,
                            color = Mist,
                        )
                    }
                    if (state.settings.subjectTracking && state.tracking != null) {
                        Pill("Clear lock", selected = false, enabled = !isBusy) { vm.resetTracking() }
                    }
                }

                // EV row (compact, expandable)
                val infoAe = state.openedInfo
                if (infoAe != null && infoAe.aeCompMax > infoAe.aeCompMin) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { showEv = !showEv }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val step = infoAe.aeCompStep.coerceAtLeast(0.1f)
                        val effEv = state.effectiveEvIndex * step
                        Text("EXPOSURE", style = MaterialTheme.typography.labelSmall, color = Mist)
                        Spacer(Modifier.width(10.dp))
                        Text(formatEv(effEv), style = MaterialTheme.typography.labelMedium, color = Paper)
                        Spacer(Modifier.weight(1f))
                        Text(if (showEv) "Hide" else "Adjust", style = MaterialTheme.typography.labelSmall, color = Brass)
                    }
                    if (showEv) {
                        val step = infoAe.aeCompStep.coerceAtLeast(0.1f)
                        val minV = infoAe.aeCompMin
                        val maxV = infoAe.aeCompMax
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(formatEv(minV * step), style = MaterialTheme.typography.labelSmall, color = Mist)
                            Slider(
                                value = state.settings.evCompIndex.coerceIn(minV, maxV).toFloat(),
                                onValueChange = { vm.setEvIndex(it.roundToInt()) },
                                valueRange = minV.toFloat()..maxV.toFloat(),
                                steps = max(0, maxV - minV - 1),
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            )
                            Text(formatEv(maxV * step), style = MaterialTheme.typography.labelSmall, color = Mist)
                        }
                        val modeBias = when (state.mode) {
                            CaptureMode.MOON -> if (state.settings.autoMoonSettings) "Moon mode −1.7 EV" else null
                            CaptureMode.LOW_LIGHT -> "Low light −0.3 EV"
                            else -> null
                        }
                        if (modeBias != null) {
                            Text("Base ${formatEv(state.settings.evCompIndex * step)} EV · $modeBias applied at capture", style = MaterialTheme.typography.labelSmall, color = Mist)
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                // Shutter row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    GalleryThumb(vm, state.gallery.firstOrNull(), enabled = !isBusy) { vm.openGallery() }

                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .clickable(enabled = !isBusy && info != null) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                vm.onShutter()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val ringW = 3.dp.toPx()
                            drawCircle(color = Paper.copy(alpha = if (info != null) 0.95f else 0.35f), radius = size.minDimension / 2f - ringW, style = Stroke(ringW))
                            val inner = size.minDimension / 2f - 9.dp.toPx()
                            val fill = when {
                                isBusy -> Brass.copy(alpha = 0.7f)
                                state.waitingForSteady -> Brass
                                info == null -> Mist.copy(alpha = 0.35f)
                                else -> Paper
                            }
                            drawCircle(color = fill, radius = inner)
                        }
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Pill(
                            text = if (state.settings.aiEnabled) "AI ON" else "AI OFF",
                            selected = state.settings.aiEnabled,
                            enabled = !isBusy,
                            accent = AiBlue,
                            onClick = { vm.setAiEnabled(!state.settings.aiEnabled) },
                        )
                        Spacer(Modifier.height(8.dp))
                        IconCircleButton(Icons.Outlined.Settings, "Capture settings", enabled = !isBusy) { showSettings = true }
                    }
                }
            }
        }
    }

    if (showSettings) {
        SettingsSheet(vm = vm, state = state, onDismiss = { showSettings = false })
    }
}

@Composable
private fun GalleryThumb(vm: DetailZoomViewModel, record: CaptureRecord?, enabled: Boolean, onClick: () -> Unit) {
    val bmp by produceState<Bitmap?>(initialValue = null, record?.id) {
        value = if (record == null) null else withContext(Dispatchers.IO) { vm.loadBitmap(record.finalUri, 160) }
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(PanelRaised)
            .border(1.dp, Line, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(bitmap = bmp!!.asImageBitmap(), contentDescription = "Open gallery", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.PhotoLibrary, contentDescription = "Open gallery", tint = Mist, modifier = Modifier.size(22.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(vm: DetailZoomViewModel, state: CameraUiState, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val profile = state.profile
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Panel,
        contentColor = Paper,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text("Capture settings", style = MaterialTheme.typography.headlineSmall, color = Paper)
            Spacer(Modifier.height(14.dp))

            SettingLabel("Capture format")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Auto", state.settings.formatPreference == FormatPreference.AUTO, enabled = !vmBusy(state)) { vm.setFormatPreference(FormatPreference.AUTO) }
                Pill("RAW", state.settings.formatPreference == FormatPreference.RAW_ONLY, enabled = !vmBusy(state)) { vm.setFormatPreference(FormatPreference.RAW_ONLY) }
                Pill("YUV", state.settings.formatPreference == FormatPreference.YUV_ONLY, enabled = !vmBusy(state)) { vm.setFormatPreference(FormatPreference.YUV_ONLY) }
            }
            Text(
                "Auto uses Bayer RAW_SENSOR when genuinely supported, otherwise YUV. RAW keeps sensor samples before demosaicing; YUV uses the camera ISP output.",
                style = MaterialTheme.typography.bodySmall, color = Mist, modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(16.dp))

            SettingLabel("Burst frames")
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val auto = if (profile != null) (if ((state.openedInfo?.captureFormat ?: "yuv") == "raw") profile.rawBurstFrames else profile.yuvBurstFrames) else 6
                Pill("Auto ($auto)", state.settings.burstFrames == 0, enabled = !vmBusy(state)) { vm.setBurstFrames(0) }
                for (n in listOf(4, 5, 6, 8, 10, 12)) {
                    Pill("$n", state.settings.burstFrames == n, enabled = !vmBusy(state)) { vm.setBurstFrames(n) }
                }
            }
            Text(
                "More frames improve sampling diversity and noise, up to the profile cap. Low light and Tripod modes add up to 2 frames (max 12).",
                style = MaterialTheme.typography.bodySmall, color = Mist, modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(16.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    SettingLabel("AI refinement (secondary stage)")
                    Text(
                        if (profile?.gpuAvailable == true) "NCNN · Vulkan GPU available (CPU fallback)" else "NCNN · CPU fallback (Vulkan GPU not detected)",
                        style = MaterialTheme.typography.bodySmall, color = Mist,
                    )
                }
                Switch(checked = state.settings.aiEnabled, onCheckedChange = { vm.setAiEnabled(it) })
            }
            if (state.settings.aiEnabled) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Blend", style = MaterialTheme.typography.bodySmall, color = Mist)
                    Slider(
                        value = state.settings.aiAlpha,
                        onValueChange = { vm.setAiAlpha(it) },
                        valueRange = 0.15f..0.5f,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    Text("${(state.settings.aiAlpha * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium, color = Paper)
                }
            }
            Text(
                "Runs offline on a reduced proxy of the reconstructed image and blends only a clamped luminance residual. It can add plausible texture; it is not verified optical detail. Disable for a purely reconstruction-based result.",
                style = MaterialTheme.typography.bodySmall, color = Mist, modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(14.dp))

            ToggleRow("Wait briefly for a steady shot", "Uses the gyroscope; auto-captures when stable, at most 2.2 s.", state.settings.steadyWait, !vmBusy(state)) { vm.setSteadyWait(it) }
            ToggleRow("Subject tracking & framing", "Tap a subject to focus and lock it; zoom follows with subject-centred framing when tracking succeeds.", state.settings.subjectTracking, !vmBusy(state)) { vm.setSubjectTracking(it) }
            ToggleRow("Overview map at high zoom", "Static 1× reference captured at 1× with the current crop drawn on top. Not a live second stream.", state.settings.overviewMap, !vmBusy(state)) { vm.setOverviewMap(it) }
            ToggleRow("Rule-of-thirds grid", null, state.settings.grid, true) { vm.setGrid(it) }
            ToggleRow("Moon mode auto exposure/focus", "Reduces exposure by 1.7 EV and focuses at infinity for the burst when supported.", state.settings.autoMoonSettings, !vmBusy(state)) { vm.setAutoMoon(it) }
            Spacer(Modifier.height(14.dp))

            OutlinedTextButton("Capabilities, disclosures & licences") {
                onDismiss()
                vm.openInfo()
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Offline only: no INTERNET permission, no cloud processing, bundled model. Android 10+.",
                style = MaterialTheme.typography.labelSmall, color = Mist,
            )
        }
    }
}

private fun vmBusy(state: CameraUiState): Boolean = state.progress != null || state.waitingForSteady

@Composable
private fun SettingLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = Paper, modifier = Modifier.padding(bottom = 6.dp))
}

@Composable
private fun ToggleRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = if (enabled) Paper else Mist)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Mist)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun OutlinedTextButton(text: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = Paper, modifier = Modifier.padding(14.dp), textAlign = TextAlign.Center)
    }
}

@Composable
fun Pill(
    text: String,
    selected: Boolean,
    enabled: Boolean = true,
    accent: Color = Brass,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    val bg = when {
        selected -> accent
        else -> PanelRaised
    }
    val fg = when {
        !enabled -> Mist.copy(alpha = 0.45f)
        selected -> Color(0xFF14110A)
        else -> Paper
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .then(if (!selected) Modifier.border(1.dp, Line, shape) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = fg, maxLines = 1, softWrap = false, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
}

@Composable
fun IconCircleButton(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(40.dp).clip(CircleShape).background(PanelRaised),
    ) {
        Icon(icon, contentDescription = description, tint = if (enabled) Paper else Mist.copy(alpha = 0.4f), modifier = Modifier.size(20.dp))
    }
}

private fun formatEv(ev: Float): String = String.format(Locale.US, "%+.1f EV", ev)

/** Aspect ratio (width/height) of the preview as it is displayed upright in the viewfinder. */
private fun uprightPreviewAspect(info: com.pawar47.detailzoom.camera.OpenedCameraInfo?): Float {
    if (info == null) return 3f / 4f
    val pw = max(1, info.previewWidth)
    val ph = max(1, info.previewHeight)
    return if (info.sensorOrientation == 90 || info.sensorOrientation == 270) {
        ph.toFloat() / pw
    } else {
        pw.toFloat() / ph
    }
}

/**
 * Camera2Basic-style TextureView transform. The camera buffer already carries the natural
 * orientation transform, so only the display rotation (0 in this portrait-locked app) needs to
 * be compensated. Buffer rect dimensions are swapped for 90/270-degree displays.
 */
private fun applyPreviewTransform(tv: TextureView, bufferW: Int, bufferH: Int, displayRotationDeg: Int, viewW: Int, viewH: Int) {
    if (viewW <= 0 || viewH <= 0 || bufferW <= 0 || bufferH <= 0) return
    val matrix = Matrix()
    val viewRect = RectF(0f, 0f, viewW.toFloat(), viewH.toFloat())
    val centerX = viewRect.centerX()
    val centerY = viewRect.centerY()
    if (displayRotationDeg == 90 || displayRotationDeg == 270) {
        val bufferRect = RectF(0f, 0f, bufferH.toFloat(), bufferW.toFloat())
        bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
        matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
        val scale = max(viewH.toFloat() / bufferH, viewW.toFloat() / bufferW)
        matrix.postScale(scale, scale, centerX, centerY)
        matrix.postRotate(90f * (displayRotationDeg / 90 - 2), centerX, centerY)
    } else if (displayRotationDeg == 180) {
        matrix.postRotate(180f, centerX, centerY)
    }
    tv.setTransform(matrix)
}

/**
 * Tap-to-focus/track + pinch zoom + double-tap toggle, using current ViewModel state rather than
 * stale composition captures.
 */
private fun Modifier.pointerInputCompat(
    vm: DetailZoomViewModel,
    boxSize: IntSize,
    onTap: (Float, Float, Offset) -> Unit,
): Modifier = this
    .then(
        Modifier.pointerInput(boxSize) {
            detectTapGestures(
                onDoubleTap = {
                    val cur = vm.state.value.zoomWithinLens
                    vm.setZoom(if (cur > 1.2) 1.0 else min(2.0, vm.state.value.maxWithinLens))
                },
                onTap = { offset ->
                    if (boxSize.width > 0 && boxSize.height > 0) {
                        val nx = (offset.x / boxSize.width).coerceIn(0f, 1f)
                        val ny = (offset.y / boxSize.height).coerceIn(0f, 1f)
                        onTap(nx, ny, offset)
                    }
                },
            )
        },
    )
    .then(
        Modifier.pointerInput(Unit) {
            detectTransformGestures { _, _, zoom, _ ->
                vm.zoomBy(zoom.toDouble())
            }
        },
    )

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
