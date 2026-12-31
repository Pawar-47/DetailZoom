package com.pawar47.detailzoom.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pawar47.detailzoom.CameraUiState
import com.pawar47.detailzoom.DetailZoomViewModel
import com.pawar47.detailzoom.camera.ZoomMath
import com.pawar47.detailzoom.model.CompareVariant
import com.pawar47.detailzoom.ui.theme.AiBlue
import com.pawar47.detailzoom.ui.theme.Brass
import com.pawar47.detailzoom.ui.theme.Ink
import com.pawar47.detailzoom.ui.theme.Line
import com.pawar47.detailzoom.ui.theme.Mist
import com.pawar47.detailzoom.ui.theme.Panel
import com.pawar47.detailzoom.ui.theme.PanelRaised
import com.pawar47.detailzoom.ui.theme.Paper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun CompareScreen(vm: DetailZoomViewModel, state: CameraUiState) {
    val record = state.selectedRecord
    if (record == null) {
        Box(Modifier.fillMaxSize().background(Ink), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = AiBlue)
        }
        return
    }
    val context = LocalContext.current
    var showDelete by remember { mutableStateOf(false) }
    val originalBmp by produceState<Bitmap?>(initialValue = null, record.id, record.originalUri) {
        value = withContext(Dispatchers.IO) { record.originalUri?.let { vm.loadBitmap(it) } }
    }
    val rightUri = when (state.compareVariant) {
        CompareVariant.FINAL -> record.finalUri
        CompareVariant.RECON -> record.reconUri ?: record.finalUri
        CompareVariant.ORIGINAL -> record.originalUri ?: record.finalUri
    }
    val rightTitle = when (state.compareVariant) {
        CompareVariant.FINAL -> "Final"
        CompareVariant.RECON -> if (record.reconUri != null) "Multi-frame (no AI)" else "Multi-frame (AI was off)"
        CompareVariant.ORIGINAL -> "Original"
    }
    val rightBmp by produceState<Bitmap?>(initialValue = null, record.id, rightUri) {
        value = withContext(Dispatchers.IO) { vm.loadBitmap(rightUri) }
    }

    Box(modifier = Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.onBack() }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to gallery", tint = Paper)
                }
                Column(Modifier.weight(1f)) {
                    Text("Compare", style = MaterialTheme.typography.titleMedium, color = Paper)
                    Text(
                        "${record.modeTitle} · ${ZoomMath.displayZoom(record.overallZoom)} · ${record.resultClassTitle}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Mist,
                        maxLines = 1,
                    )
                }
                IconButton(onClick = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "image/jpeg"
                        putExtra(Intent.EXTRA_STREAM, Uri.parse(record.finalUri))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share final photograph"))
                }) {
                    Icon(Icons.Outlined.Share, contentDescription = "Share final photograph", tint = Paper)
                }
                IconButton(onClick = { showDelete = true }) {
                    Icon(Icons.Outlined.Delete, contentDescription = "Delete capture", tint = Paper)
                }
            }

            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth().weight(0.54f).background(Color.Black),
            ) {
                val widthPx = constraints.maxWidth.toFloat()
                val heightPx = constraints.maxHeight.toFloat()
                var zoom by remember(record.id) { mutableFloatStateOf(1f) }
                var pan by remember(record.id) { mutableStateOf(Offset.Zero) }
                var slider by remember(record.id) { mutableFloatStateOf(0.5f) }
                val split = zoom <= 1.02f
                val maxWidthDp = maxWidth

                if (originalBmp == null || rightBmp == null) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(color = AiBlue, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("Decoding full-resolution JPEGs…", style = MaterialTheme.typography.bodySmall, color = Mist)
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(record.id, widthPx, heightPx) {
                                detectTransformGestures { _, panChange, gestureZoom, _ ->
                                    val newZoom = (zoom * gestureZoom).coerceIn(1f, 10f)
                                    zoom = newZoom
                                    if (newZoom <= 1.02f) {
                                        pan = Offset.Zero
                                    } else {
                                        val maxX = widthPx * (newZoom - 1f) / 2f
                                        val maxY = heightPx * (newZoom - 1f) / 2f
                                        pan = Offset(
                                            (pan.x + panChange.x).coerceIn(-maxX, maxX),
                                            (pan.y + panChange.y).coerceIn(-maxY, maxY),
                                        )
                                    }
                                }
                            },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = zoom
                                    scaleY = zoom
                                    translationX = pan.x
                                    translationY = pan.y
                                },
                        ) {
                            if (split) {
                                Image(
                                    bitmap = originalBmp!!.asImageBitmap(),
                                    contentDescription = "Original baseline",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Image(
                                    bitmap = rightBmp!!.asImageBitmap(),
                                    contentDescription = rightTitle,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .drawWithContent {
                                            clipRect(left = size.width * slider) {
                                                this@drawWithContent.drawContent()
                                            }
                                        },
                                )
                            } else {
                                Image(
                                    bitmap = rightBmp!!.asImageBitmap(),
                                    contentDescription = rightTitle,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }

                        if (split) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val x = size.width * slider
                                drawLine(Color.White.copy(alpha = 0.9f), Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .offset(x = maxWidthDp * slider - 22.dp)
                                    .size(44.dp, 76.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(Color.Black.copy(alpha = 0.62f))
                                    .border(1.dp, Color.White.copy(alpha = 0.65f), RoundedCornerShape(22.dp))
                                    .pointerInput(widthPx) {
                                        detectHorizontalDragGestures { change, dragAmount ->
                                            change.consume()
                                            slider = (slider + dragAmount / widthPx).coerceIn(0.03f, 0.97f)
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("‹ ›", style = MaterialTheme.typography.titleMedium, color = Color.White)
                            }
                            Text(
                                "ORIGINAL",
                                style = MaterialTheme.typography.labelSmall,
                                color = Paper,
                                modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
                                    .background(Color.Black.copy(alpha = 0.62f), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                            )
                            Text(
                                rightTitle.uppercase(Locale.US),
                                style = MaterialTheme.typography.labelSmall,
                                color = Paper,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
                                    .background(Color.Black.copy(alpha = 0.62f), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                            )
                        } else {
                            Text(
                                "${rightTitle.uppercase(Locale.US)} · ${String.format(Locale.US, "%.1f", zoom)}× · drag to pan",
                                style = MaterialTheme.typography.labelSmall,
                                color = Paper,
                                modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                                    .background(Color.Black.copy(alpha = 0.62f), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                            )
                            Pill(
                                "Reset view",
                                selected = true,
                                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                            ) {
                                zoom = 1f
                                pan = Offset.Zero
                            }
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(0.46f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                ) {
                    Pill("Final vs Original", state.compareVariant == CompareVariant.FINAL, accent = AiBlue) { vm.setCompareVariant(CompareVariant.FINAL) }
                    Pill("MFSR vs Original", state.compareVariant == CompareVariant.RECON, accent = Brass) { vm.setCompareVariant(CompareVariant.RECON) }
                    Pill("Original only", state.compareVariant == CompareVariant.ORIGINAL, accent = Brass) { vm.setCompareVariant(CompareVariant.ORIGINAL) }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Pinch to inspect at native resolution; drag to pan. At 1× the divider compares left Original and right ${rightTitle}. In zoomed view, switch the three chips to compare variants pixel-for-pixel. Saved JPEGs are full resolution in Pictures/DetailZoom.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Mist,
                )
                Spacer(Modifier.height(10.dp))

                val d = record.diagnostics
                Surface(shape = RoundedCornerShape(12.dp), color = PanelRaised, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        InfoRow("Result class", record.resultClassTitle)
                        InfoRow("Input format", record.format.uppercase(Locale.US))
                        InfoRow("Frames used / requested", "${d["frames.used"] ?: "?"} / ${d["frames.requested"] ?: "?"}")
                        InfoRow("Sub-pixel sampling (RMS)", "${d["alignment.rmsShiftInputPx"] ?: "?"} input px")
                        InfoRow(
                            "Coverage",
                            d["fusion.coverage"]?.let { String.format(Locale.US, "%.1f%%", it.toDoubleOrNull()?.times(100.0) ?: 0.0) } ?: "?",
                        )
                        InfoRow("Lens / zoom", "${record.lensLabel} · ${ZoomMath.displayZoom(record.overallZoom)} (${String.format(Locale.US, "%.2f", record.withinLensZoom)}× within lens)")
                        InfoRow("Output", "${record.width} × ${record.height} px")
                        InfoRow("AI refinement", if (record.aiUsed) "${d["ai.backend"] ?: "ncnn"} · ${(record.aiAlpha * 100).roundToInt()}% luminance blend" else "Off")
                        InfoRow("Processing time", "${record.processingMs} ms on device")
                        InfoRow("Reference frame", d["frames.reference"] ?: "?")
                    }
                }
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Panel,
                    modifier = Modifier.fillMaxWidth().border(1.dp, Line, RoundedCornerShape(12.dp)),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("AUTHENTICITY NOTE", style = MaterialTheme.typography.labelSmall, color = if (record.aiUsed) AiBlue else Brass)
                        Spacer(Modifier.height(4.dp))
                        Text(record.disclosure, style = MaterialTheme.typography.bodySmall, color = Paper)
                        if (record.resultClass == "single_frame_fallback" || record.resultClass == "multi_frame_fusion") {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                if (record.resultClass == "single_frame_fallback") {
                                    "Limited result: only one usable frame was available, so this is guided single-frame interpolation, not multi-frame super-resolution."
                                } else {
                                    "Limited result: the burst did not provide enough reliable sub-pixel diversity or output enlargement for full super-resolution classification. Visible gain is from multi-frame fusion/noise reduction, not new high-frequency samples."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Paper,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Saved files: DZ_${record.id}_final.jpg, DZ_${record.id}_original.jpg" +
                        (if (record.reconUri != null) ", DZ_${record.id}_recon.jpg" else "") +
                        " in Pictures/DetailZoom.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Mist,
                )
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("Delete this capture?", color = Paper) },
            text = {
                Text(
                    "This removes the final, multi-frame (if present) and original baseline JPEGs saved by DetailZoom from Pictures/DetailZoom.",
                    color = Mist,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDelete = false
                    vm.deleteRecord(record)
                }) { Text("Delete", color = AiBlue) }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }) { Text("Cancel", color = Mist) }
            },
            containerColor = Panel,
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Mist, modifier = Modifier.weight(0.42f))
        Text(value, style = MaterialTheme.typography.bodySmall, color = Paper, modifier = Modifier.weight(0.58f))
    }
}
