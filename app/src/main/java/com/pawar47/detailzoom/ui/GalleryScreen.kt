package com.pawar47.detailzoom.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pawar47.detailzoom.AppScreen
import com.pawar47.detailzoom.CameraUiState
import com.pawar47.detailzoom.DetailZoomViewModel
import com.pawar47.detailzoom.camera.ZoomMath
import com.pawar47.detailzoom.storage.CaptureRecord
import com.pawar47.detailzoom.ui.theme.AiBlue
import com.pawar47.detailzoom.ui.theme.Ink
import com.pawar47.detailzoom.ui.theme.Mist
import com.pawar47.detailzoom.ui.theme.PanelRaised
import com.pawar47.detailzoom.ui.theme.Paper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GalleryScreen(vm: DetailZoomViewModel, state: CameraUiState) {
    Box(modifier = Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.onBack() }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to camera", tint = Paper)
                }
                Column(Modifier.weight(1f)) {
                    Text("Gallery", style = MaterialTheme.typography.headlineSmall, color = Paper)
                    Text(
                        "Pictures/DetailZoom · original, multi-frame and final are saved separately",
                        style = MaterialTheme.typography.bodySmall,
                        color = Mist,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.gallery.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, tint = Mist, modifier = Modifier.size(40.dp))
                    Spacer(Modifier.height(12.dp))
                    Text("No captures yet", style = MaterialTheme.typography.titleMedium, color = Paper)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Take a zoomed burst photo. DetailZoom saves the original-frame baseline and the reconstruction for side-by-side comparison.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Mist,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Pill("Open camera", selected = true) { vm.onBack() }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(state.gallery, key = { it.id }) { rec ->
                        GalleryCard(vm, rec) { vm.openRecord(rec) }
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryCard(vm: DetailZoomViewModel, record: CaptureRecord, onClick: () -> Unit) {
    val bmp by produceState<Bitmap?>(initialValue = null, record.id) {
        value = withContext(Dispatchers.IO) { vm.loadBitmap(record.finalUri, 480) }
    }
    val date = remember(record.createdAt) {
        SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(record.createdAt))
    }
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(PanelRaised)
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f).background(Ink)) {
            if (bmp != null) {
                Image(
                    bitmap = bmp!!.asImageBitmap(),
                    contentDescription = "Capture ${record.id}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (record.aiUsed) {
                Text(
                    "AI",
                    style = MaterialTheme.typography.labelSmall,
                    color = Ink,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(AiBlue)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Text(
                    "${record.modeTitle} · ${ZoomMath.displayZoom(record.overallZoom)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Paper,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${record.format.uppercase(Locale.US)} · ${record.width}×${record.height}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Mist,
                )
            }
        }
        Text(
            text = if (record.resultClass == "super_resolution") "Multi-frame SR" else if (record.resultClass == "multi_frame_fusion") "Fusion" else "Single-frame fallback",
            style = MaterialTheme.typography.labelSmall,
            color = if (record.resultClass == "super_resolution") Paper else Mist,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
        Text(
            date,
            style = MaterialTheme.typography.labelSmall,
            color = Mist,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
        )
    }
}
