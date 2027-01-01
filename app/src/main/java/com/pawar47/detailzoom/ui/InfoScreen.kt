package com.pawar47.detailzoom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pawar47.detailzoom.CameraUiState
import com.pawar47.detailzoom.DetailZoomViewModel
import com.pawar47.detailzoom.camera.DeviceProfileFactory
import com.pawar47.detailzoom.camera.ZoomMath
import com.pawar47.detailzoom.ui.theme.Brass
import com.pawar47.detailzoom.ui.theme.Ink
import com.pawar47.detailzoom.ui.theme.Line
import com.pawar47.detailzoom.ui.theme.Mist
import com.pawar47.detailzoom.ui.theme.Panel
import com.pawar47.detailzoom.ui.theme.Paper
import java.util.Locale

@Composable
fun InfoScreen(vm: DetailZoomViewModel, state: CameraUiState) {
    Box(modifier = Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.onBack() }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to camera", tint = Paper)
                }
                Text("Capabilities, disclosures & licences", style = MaterialTheme.typography.titleMedium, color = Paper)
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
            ) {
                InfoCard("How DetailZoom reconstructs detail") {
                    Text(
                        "At the shutter, DetailZoom captures a short burst with fixed exposure, white balance and focus. It writes Bayer RAW frames when the camera advertises RAW_SENSOR (otherwise YUV frames), aligns each frame to a reference with coarse normalised cross-correlation, robust affine Lucas–Kanade alignment and local tile flow, then merges real samples onto a higher-resolution grid. RAW samples are merged directly from the colour-filter array into RGB without a separate demosaic step; YUV uses luma super-resolution plus guided chroma. Unreliable tiles and moving-object samples are down-weighted so the reference is never replaced by ghosts. Output grid growth is limited to 2× linearly and to the memory/output profile.",
                        style = MaterialTheme.typography.bodySmall, color = Paper,
                    )
                }
                Spacer(Modifier.height(10.dp))
                InfoCard("Zoom labels and honest range") {
                    Text(
                        "Every back lens reported by the device is listed separately: ultra-wide, main and telephoto (optical zoom is the lens's native field of view; the header shows the equivalent 35 mm focal ratio). Zoom stops within the selected lens go up to 100× equivalent overall. Up to 2 × sqrt(capture pixels / 2.5 MP) the 2× reconstruction still has a useful pixel budget and is labelled 'Sensor crop + multi-frame SR'. Beyond that the app keeps cropping and still fuses real samples, but fills the remaining grid by guided interpolation and labels it 'Digital crop + multi-frame SR (upscaled)'; that is hybrid/digital zoom, not extra optical detail. Photos are saved at the profile's full output cap (12 MP high, 8 MP balanced, 6 MP memory saver) by filling the output grid, so zoomed photos no longer shrink to ~2 MP. When shifts are too small (tripod) and the output is not enlarged, the result is labelled multi-frame fusion; with one usable frame it is labelled single-frame fallback. If a physical tele lens cannot be opened directly by the OS, the app falls back to the logical camera, applies a matching crop and states this on screen.",
                        style = MaterialTheme.typography.bodySmall, color = Paper,
                    )
                }
                Spacer(Modifier.height(10.dp))
                InfoCard("AI refinement disclosure") {
                    Text(
                        "AI refinement is an optional secondary stage using the bundled Real-ESRGAN general-x4v3 model on NCNN (Vulkan when available, CPU fallback). It runs offline on a reduced proxy of the already reconstructed image, computes a clamped luminance residual with a structure-consistency gate, and blends it at the chosen percentage (default 35%). It does not replace multi-frame reconstruction. Neural refinement can sharpen edges and add plausible texture; that texture is not verified optical detail. Turn it off for a purely reconstruction-based result. Final, multi-frame (when AI is on) and original baseline JPEGs are saved separately.",
                        style = MaterialTheme.typography.bodySmall, color = Paper,
                    )
                }
                Spacer(Modifier.height(10.dp))
                InfoCard("This device") {
                    val profile = state.profile
                    KeyVal("System", DeviceProfileFactory.sdkSummary())
                    KeyVal("Native core", state.buildInfo)
                    if (profile != null) {
                        KeyVal("Processing profile", "${profile.label} (${profile.tier})")
                        KeyVal("Memory / cores", "${profile.ramMb} MB RAM · ${profile.cores} cores" + if (profile.lowRamDevice) " · low-RAM device" else "")
                        KeyVal("Bursts", "RAW ${profile.rawBurstFrames} · YUV ${profile.yuvBurstFrames} · output cap ${profile.maxOutputPixels / 1_000_000} MP")
                        KeyVal("AI runtime", if (profile.gpuAvailable) "Vulkan GPU detected by ncnn" else "CPU fallback (no Vulkan GPU reported)")
                    }
                    state.openedInfo?.let { oi ->
                        KeyVal("Opened camera", "${oi.openedId} · ${oi.effectiveLabel} (${ZoomMath.displayZoom(oi.effectiveEquivZoom)})")
                        KeyVal("Capture stream", "${oi.captureFormat.uppercase(Locale.US)} ${oi.captureWidth}×${oi.captureHeight} (${"%.1f".format(Locale.US, oi.capturePixels / 1_000_000.0)} MP)")
                        KeyVal("Preview stream", "${oi.previewWidth}×${oi.previewHeight} · sensor rotation ${oi.sensorOrientation}°")
                        KeyVal("Exposure range", "${oi.aeCompMin}..${oi.aeCompMax} steps × ${oi.aeCompStep} EV")
                        KeyVal("RAW advertised", if (oi.rawAvailable) "Yes" else "No")
                        oi.rawNote?.let { KeyVal("Capture note", it) }
                        oi.fallbackNote?.let { KeyVal("Lens fallback", it) }
                    } ?: KeyVal("Camera", "Not open")
                    Spacer(Modifier.height(6.dp))
                    if (state.lenses.isEmpty()) {
                        Text("No back cameras reported.", style = MaterialTheme.typography.bodySmall, color = Mist)
                    } else {
                        for (l in state.lenses) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Ink,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).border(1.dp, Line, RoundedCornerShape(8.dp)),
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    Text("${l.label} · id ${l.id}" + (l.fallbackId?.let { " (parent logical $it)" } ?: ""), style = MaterialTheme.typography.labelMedium, color = Brass)
                                    Text(
                                        "35mm-eq ${"%.1f".format(Locale.US, l.focal35mm)} mm · ${"%.2f".format(Locale.US, l.equivZoom)}× vs main · ${l.hardwareLevelLabel}\n" +
                                            "Active array ${l.activeWidth}×${l.activeHeight} · RAW ${if (l.supportsRaw) "${l.rawWidth}×${l.rawHeight}" else "no"} · burst ${if (l.supportsBurst) "yes" else "no"}\n" +
                                            "Manual sensor ${if (l.supportsManualSensor) "yes" else "no"} · manual post ${if (l.supportsManualPost) "yes" else "no"} · OIS ${if (l.hasOis) "yes" else "no"} · AF ${if (l.hasAf) "yes" else "no"}\n" +
                                            "YUV sizes ≤ profile cap: " + l.yuvSizes.take(6).joinToString { "${it.width}×${it.height}" },
                                        style = MaterialTheme.typography.bodySmall, color = Mist,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                InfoCard("Limitations (honest list)") {
                    Bullet("Physical-device real-world results for OnePlus 7T, Xiaomi Mi 10T Lite and other devices require the documented hardware protocol; they are not fabricated here.")
                    Bullet("Some phones (notably Samsung) do not let third-party apps open a physical telephoto or ultra-wide camera ID directly. DetailZoom lists every lens it can identify, falls back to the logical/main camera with a matching crop and says so; that fallback is digital crop of the main sensor, not optical telephoto detail.")
                    Bullet("100× equivalent is hybrid/digital zoom: crop of the selected lens with 2× multi-frame reconstruction and guided fill to the output size. Detail beyond 2× is interpolated, not new optical detail; at extreme zoom the crop is very small.")
                    Bullet("RAW + preview capture session support varies by HAL. DetailZoom retries with YUV and records the fallback.")
                    Bullet("No cross-camera pixel fusion in this version: calibration, timing and colour differences between cameras are not estimated.")
                    Bullet("Tripod/zero-motion bursts have no new sub-pixel samples; they are labelled multi-frame fusion, not super-resolution. Android exposes no public API to vibrate OIS deliberately.")
                    Bullet("The overview map is a static 1× reference snapshot with the current crop box — not a live second camera stream. Subject tracking can lose a fast or occluded subject.")
                    Bullet("Moon detection is a heuristic and may miss or mis-detect; Moon mode can always be selected manually. Lunar enhancement is restrained luminance contrast, never a stock texture.")
                    Bullet("Neural refinement can invent plausible texture. Saved multi-frame and original images and the blend control let you judge it.")
                    Bullet("No flash, front camera, video recording, or landscape UI; minimum Android 10 (API 29).")
                }
                Spacer(Modifier.height(10.dp))
                InfoCard("Offline and licences") {
                    Text(
                        "No INTERNET permission is declared. All processing is local; the NCNN model is bundled in the APK.\n\n" +
                            "• NCNN 20250503 — BSD-3-Clause (Tencent). Full licence bundled in assets/licenses/ncnn-LICENSE.txt.\n" +
                            "• Real-ESRGAN general-x4v3 weights (Xintao Wang et al.) — BSD-3-Clause; ncnn conversion from TransparentLC/realesrgan-gui additional-models. Full licence bundled in assets/licenses/realesrgan-LICENSE.txt. Model weights are not verified optical detail when used for refinement.\n" +
                            "• AndroidX, Jetpack Compose, Kotlin, coroutines — Apache-2.0.\n" +
                            "• Research references: Wronski et al., Handheld Multi-Frame Super-Resolution (ACM TOG 2019); Lafenetre, Facciolo, Eboli, Implementing Handheld Burst Super-resolution (IPOL 2023, DOI 10.5201/ipol.2023.460); Android Camera2 documentation.",
                        style = MaterialTheme.typography.bodySmall, color = Paper,
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    "DetailZoom · offline computational zoom camera · v1.0.0",
                    style = MaterialTheme.typography.labelSmall,
                    color = Mist,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun InfoCard(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Panel,
        modifier = Modifier.fillMaxWidth().border(1.dp, Line, RoundedCornerShape(12.dp)),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Brass)
            Spacer(Modifier.height(6.dp))
            content()
        }
    }
}

@Composable
private fun KeyVal(key: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(key, style = MaterialTheme.typography.labelSmall, color = Mist, modifier = Modifier.weight(0.34f))
        Text(value, style = MaterialTheme.typography.bodySmall, color = Paper, modifier = Modifier.weight(0.66f))
    }
}

@Composable
private fun Bullet(text: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text("•", style = MaterialTheme.typography.bodySmall, color = Brass, modifier = Modifier.padding(end = 6.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = Paper, modifier = Modifier.weight(1f))
    }
}
