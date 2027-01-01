package com.pawar47.detailzoom

import android.app.Application
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pawar47.detailzoom.camera.CameraController
import com.pawar47.detailzoom.camera.CameraEnumerator
import com.pawar47.detailzoom.camera.CameraEnumeration
import com.pawar47.detailzoom.camera.DeviceProfileFactory
import com.pawar47.detailzoom.camera.FormatPreference
import com.pawar47.detailzoom.camera.GyroStabilityMonitor
import com.pawar47.detailzoom.camera.GrayFrame
import com.pawar47.detailzoom.camera.LensOption
import com.pawar47.detailzoom.camera.MoonDetection
import com.pawar47.detailzoom.camera.MoonDetector
import com.pawar47.detailzoom.camera.OpenedCameraInfo
import com.pawar47.detailzoom.camera.Orientation
import com.pawar47.detailzoom.camera.ProcessingProfile
import com.pawar47.detailzoom.camera.SubjectTracker
import com.pawar47.detailzoom.camera.TrackResult
import com.pawar47.detailzoom.camera.ZoomMath
import com.pawar47.detailzoom.capture.BurstJobWriter
import com.pawar47.detailzoom.capture.ModelAssets
import com.pawar47.detailzoom.engine.NativeEngine
import com.pawar47.detailzoom.engine.NativeProgressCallback
import com.pawar47.detailzoom.engine.NativeResult
import com.pawar47.detailzoom.model.AppSettings
import com.pawar47.detailzoom.model.CaptureMode
import com.pawar47.detailzoom.model.CompareVariant
import com.pawar47.detailzoom.model.SettingsStore
import com.pawar47.detailzoom.storage.CaptureRecord
import com.pawar47.detailzoom.storage.GalleryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class AppScreen { CAMERA, GALLERY, COMPARE, INFO }

data class UiProgress(val title: String, val fraction: Float, val capturing: Boolean = false)

data class CameraUiState(
    val screen: AppScreen = AppScreen.CAMERA,
    val hasPermission: Boolean = false,
    val capsReady: Boolean = false,
    val lenses: List<LensOption> = emptyList(),
    val selectedLensId: String? = null,
    val openedInfo: OpenedCameraInfo? = null,
    val profile: ProcessingProfile? = null,
    val settings: AppSettings = AppSettings(),
    val mode: CaptureMode = CaptureMode.SUPER_RES,
    val zoomWithinLens: Double = 1.0,
    val biasX: Double = 0.0,
    val biasY: Double = 0.0,
    val zoomStops: List<Double> = listOf(1.0),
    val maxWithinLens: Double = 1.0,
    val effectiveEquivZoom: Double = 1.0,
    val effectiveEvIndex: Int = 0,
    val gyro: com.pawar47.detailzoom.camera.GyroState = com.pawar47.detailzoom.camera.GyroState(),
    val moon: MoonDetection = MoonDetection(),
    val moonHint: Boolean = false,
    val tracking: TrackResult? = null,
    val waitingForSteady: Boolean = false,
    val waitFraction: Float = 0f,
    val progress: UiProgress? = null,
    val banner: String? = null,
    val gallery: List<CaptureRecord> = emptyList(),
    val selectedRecord: CaptureRecord? = null,
    val compareVariant: CompareVariant = CompareVariant.FINAL,
    val buildInfo: String = "",
    val enumerationNote: String? = null,
)

class DetailZoomViewModel(app: Application) : AndroidViewModel(app), CameraController.Listener {
    private val settingsStore = SettingsStore(app)
    private val galleryStore = GalleryStore(app)
    private val enumerator = CameraEnumerator(app)
    private val gyroMonitor = GyroStabilityMonitor(app)
    private val tracker = SubjectTracker()
    private val controller = CameraController(app, this)

    private val buildInfo: String = runCatching { NativeEngine.nativeBuildInfo() }.getOrElse { "native unavailable" }
    private val profile: ProcessingProfile = DeviceProfileFactory.detect(app, buildInfo)

    private var lastGray: GrayFrame? = null
    private var trackFullX = 0.5
    private var trackFullY = 0.5
    private var biasX = 0.0
    private var biasY = 0.0
    private var lastAppliedEvIndex = Int.MIN_VALUE
    private var previewRotationDeg = 90
    private var captureInFlight = false
    private var modelParam: File? = null
    private var modelBin: File? = null
    private var snapshotCounter = 0
    private val idCounter = AtomicInteger(0)

    private data class PendingContext(
        val mode: CaptureMode,
        val zoomWithin: Double,
        val overallZoom: Double,
        val lensLabel: String,
        val aiEnabled: Boolean,
        val aiAlpha: Float,
    )

    private var pendingContext: PendingContext? = null

    private val _state = MutableStateFlow(CameraUiState())
    val state: StateFlow<CameraUiState> = _state

    init {
        val enumeration: CameraEnumeration = enumerator.enumerate()
        val mainLens = enumeration.lenses.minByOrNull { abs(it.equivZoom - 1.0) } ?: enumeration.lenses.firstOrNull()
        val settings = settingsStore.load(
            profile,
            mainLens?.aeCompMin ?: -12,
            mainLens?.aeCompMax ?: 12,
        )
        val initialPixels = mainLens?.let { estimateInputPixels(it) } ?: 12_000_000L
        val stops = ZoomMath.withinLensStops(mainLens?.equivZoom ?: 1.0, initialPixels)
        val note = enumeration.error ?: if (mainLens != null && !mainLens.supportsRaw) {
            "RAW is not advertised by this camera. DetailZoom will use a YUV burst path and report it."
        } else null
        _state.value = CameraUiState(
            capsReady = true,
            lenses = enumeration.lenses,
            selectedLensId = mainLens?.id,
            profile = profile,
            settings = settings,
            zoomStops = stops,
            maxWithinLens = stops.lastOrNull() ?: 1.0,
            gallery = galleryStore.loadIndex(),
            buildInfo = buildInfo,
            enumerationNote = note,
            effectiveEvIndex = settings.evCompIndex,
            banner = enumeration.error,
        )
        viewModelScope.launch {
            gyroMonitor.state.collect { g -> _state.update { it.copy(gyro = g) } }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val files = ModelAssets.ensureExtracted(getApplication())
            if (files != null) {
                modelParam = files.first
                modelBin = files.second
            }
        }
    }

    private fun emptyLensPlaceholder(): LensOption = LensOption(
        id = "", fallbackId = null, label = "Main", isTele = false, equivZoom = 1.0, focalLengthMm = 4.3f,
        focal35mm = 26f, activeLeft = 0, activeTop = 0, activeWidth = 4000, activeHeight = 3000,
        sensorOrientation = 90, rawWidth = 0, rawHeight = 0, supportsRaw = false, supportsBurst = false,
        supportsManualSensor = false, supportsManualPost = false, hasOis = false, hasAf = false,
        hasFlash = false, hardwareLevel = 0, yuvSizes = emptyList(), aeCompMin = -12, aeCompMax = 12,
        aeCompStep = 0.5f, minFocusDistance = null,
    )

    private fun estimateInputPixels(lens: LensOption): Long {
        if (lens.supportsRaw && lens.rawWidth > 0) return lens.rawWidth.toLong() * lens.rawHeight
        val cap = profile.maxInputPixels.toLong()
        val best = lens.yuvSizes.filter { it.width.toLong() * it.height <= cap && it.width.toLong() * it.height <= 12_500_000L }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: lens.yuvSizes.minByOrNull { it.width.toLong() * it.height }
        return best?.let { it.width.toLong() * it.height } ?: 8_000_000L
    }

    private fun currentLens(): LensOption? {
        val s = _state.value
        return s.lenses.firstOrNull { it.id == s.selectedLensId }
            ?: s.lenses.minByOrNull { abs(it.equivZoom - 1.0) }
            ?: s.lenses.firstOrNull()
    }

    // ---------------------------------------------------------------------------------------------
    // Permission, surface and lifecycle
    // ---------------------------------------------------------------------------------------------

    fun onPermissionResult(granted: Boolean) {
        val was = _state.value.hasPermission
        _state.update { it.copy(hasPermission = granted) }
        if (granted && (!was || _state.value.openedInfo == null)) {
            applyLensAndFormat()
        } else if (!granted) {
            _state.update { it.copy(banner = "Camera permission is required.") }
        }
    }

    fun attachPreview(texture: SurfaceTexture, width: Int, height: Int) {
        controller.attachPreview(texture, width, height)
    }

    fun onCameraScreenResumed() {
        if (_state.value.hasPermission && _state.value.openedInfo == null && !captureInFlight) {
            applyLensAndFormat()
        }
    }

    fun onCameraScreenPaused() {
        controller.detachPreview()
    }

    private fun applyLensAndFormat() {
        val lens = currentLens() ?: return
        if (lens.id.isEmpty()) return
        if (!_state.value.hasPermission) return
        controller.configure(lens, _state.value.settings.formatPreference, profile.maxInputPixels)
    }

    // ---------------------------------------------------------------------------------------------
    // CameraController.Listener (always called on main thread)
    // ---------------------------------------------------------------------------------------------

    override fun onCameraOpened(info: OpenedCameraInfo) {
        val displayDeg = Orientation.displayRotationDegrees(getApplication<android.app.Application>())
        previewRotationDeg = Orientation.outputRotationDegrees(info.sensorOrientation, displayDeg)
        val stops = ZoomMath.withinLensStops(info.effectiveEquivZoom, info.capturePixels)
        val maxWithin = stops.lastOrNull() ?: 1.0
        val initialZoom = info.initialZoomWithin.coerceIn(1.0, max(1.0, maxWithin))
        tracker.clear()
        biasX = 0.0
        biasY = 0.0
        gyroMonitor.setLensEquivalentZoom(info.effectiveEquivZoom * initialZoom)
        val notes = listOfNotNull(
            info.fallbackNote,
            info.rawNote,
            if (!info.rawAvailable && _state.value.settings.formatPreference == FormatPreference.AUTO)
                "RAW not advertised — using YUV burst path" else null,
        )
        _state.update {
            it.copy(
                openedInfo = info,
                effectiveEquivZoom = info.effectiveEquivZoom,
                zoomWithinLens = initialZoom,
                biasX = 0.0,
                biasY = 0.0,
                zoomStops = stops,
                maxWithinLens = maxWithin,
                moon = MoonDetection(),
                moonHint = false,
                tracking = null,
                banner = notes.joinToString(" · ").ifEmpty { null },
                waitingForSteady = false,
                waitFraction = 0f,
            )
        }
        controller.setZoom(initialZoom, 0.0, 0.0)
        val effectiveEv = computeEffectiveEvIndex(_state.value.mode)
        controller.setEvIndex(effectiveEv)
        lastAppliedEvIndex = effectiveEv
        _state.update { it.copy(effectiveEvIndex = effectiveEv) }
    }

    override fun onCameraClosed() {
        _state.update { it.copy(openedInfo = null, tracking = null) }
    }

    override fun onCameraError(message: String) {
        captureInFlight = false
        pendingContext = null
        _state.update { it.copy(banner = message, openedInfo = null, progress = null, waitingForSteady = false) }
    }

    override fun onBurstProgress(captured: Int, total: Int) {
        val frac = if (total > 0) captured.toFloat() / total else 0f
        _state.update {
            it.copy(progress = UiProgress("Capturing frames $captured/$total", (frac * 0.15f).coerceIn(0f, 0.15f), capturing = true))
        }
    }

    override fun onBurstReady(result: com.pawar47.detailzoom.camera.BurstResult) {
        processBurst(result)
    }

    override fun onBurstError(message: String) {
        captureInFlight = false
        pendingContext = null
        _state.update {
            it.copy(progress = null, banner = "Capture failed: $message", waitingForSteady = false, waitFraction = 0f)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Controls
    // ---------------------------------------------------------------------------------------------

    fun selectMode(mode: CaptureMode) {
        if (captureInFlight) return
        _state.update { it.copy(mode = mode) }
        val ev = computeEffectiveEvIndex(mode)
        controller.setEvIndex(ev)
        lastAppliedEvIndex = ev
        _state.update { it.copy(effectiveEvIndex = ev) }
    }

    fun selectLens(lens: LensOption) {
        if (captureInFlight) return
        if (lens.id == _state.value.selectedLensId && _state.value.openedInfo != null) return
        tracker.clear()
        _state.update { it.copy(selectedLensId = lens.id, openedInfo = null, tracking = null, banner = null) }
        applyLensAndFormat()
    }

    fun setZoom(zoom: Double) {
        if (captureInFlight) return
        val s = _state.value
        val maxWithin = s.maxWithinLens.coerceAtLeast(1.0)
        val z = zoom.coerceIn(1.0, maxWithin)
        val target = if (tracker.isActive && s.zoomWithinLens >= 1.0) {
            biasForFullPoint(trackFullX, trackFullY, z)
        } else {
            0.0 to 0.0
        }
        biasX = target.first
        biasY = target.second
        gyroMonitor.setLensEquivalentZoom(s.effectiveEquivZoom * z)
        _state.update { it.copy(zoomWithinLens = z, biasX = biasX, biasY = biasY) }
        controller.setZoom(z, biasX, biasY)
    }

    fun zoomBy(factor: Double) {
        setZoom(_state.value.zoomWithinLens * factor)
    }

    fun resetTracking() {
        tracker.clear()
        biasX = 0.0
        biasY = 0.0
        _state.update { it.copy(tracking = null, biasX = 0.0, biasY = 0.0) }
        controller.setZoom(_state.value.zoomWithinLens, 0.0, 0.0)
    }

    fun onFocusTap(nx: Float, ny: Float) {
        if (captureInFlight) return
        // Tap coordinates are in the upright on-screen preview; convert to sensor raster axes
        // before mapping into the crop region (otherwise tap-to-focus and tracking miss on
        // 90/270-degree sensors).
        val sx = Orientation.uprightToSensorX(nx.toDouble(), ny.toDouble(), previewRotationDeg).toFloat()
        val sy = Orientation.uprightToSensorY(nx.toDouble(), ny.toDouble(), previewRotationDeg).toFloat()
        controller.focusAt(sx, sy)
        val s = _state.value
        if (!s.settings.subjectTracking) return
        val gray = lastGray ?: return
        if (!tracker.setTarget(gray, nx, ny)) return
        val crop = ZoomMath.cropRect(0, 0, 10000, 10000, s.zoomWithinLens, biasX, biasY)
        trackFullX = (crop[0] + sx.coerceIn(0f, 1f) * crop[2]) / 10000.0
        trackFullY = (crop[1] + sy.coerceIn(0f, 1f) * crop[3]) / 10000.0
        if (s.zoomWithinLens > 1.05) {
            val (bx, by) = biasForFullPoint(trackFullX, trackFullY, s.zoomWithinLens)
            biasX = bx
            biasY = by
            controller.setZoom(s.zoomWithinLens, biasX, biasY)
        }
        _state.update { it.copy(tracking = TrackResult(true, nx, ny, 1f), biasX = biasX, biasY = biasY) }
    }

    fun onPreviewSnapshot(gray: GrayFrame) {
        lastGray = gray
        snapshotCounter++
        val s = _state.value
        val det = MoonDetector.detect(gray)
        if (s.mode == CaptureMode.MOON) {
            if (det.detected != s.moon.detected || det.confidence != s.moon.confidence) {
                _state.update { it.copy(moon = det) }
            }
        } else if (snapshotCounter % 2 == 0) {
            val hint = det.detected
            if (hint != s.moonHint) _state.update { it.copy(moonHint = hint) }
        }
        if (tracker.isActive) {
            val res = tracker.update(gray)
            if (res.found) {
                val sx = Orientation.uprightToSensorX(res.x.toDouble(), res.y.toDouble(), previewRotationDeg)
                val sy = Orientation.uprightToSensorY(res.x.toDouble(), res.y.toDouble(), previewRotationDeg)
                val crop = ZoomMath.cropRect(0, 0, 10000, 10000, s.zoomWithinLens, biasX, biasY)
                val fullX = (crop[0] + sx.coerceIn(0.0, 1.0) * crop[2]) / 10000.0
                val fullY = (crop[1] + sy.coerceIn(0.0, 1.0) * crop[3]) / 10000.0
                trackFullX = fullX
                trackFullY = fullY
                if (s.zoomWithinLens > 1.05) {
                    val (tx, ty) = biasForFullPoint(fullX, fullY, s.zoomWithinLens)
                    val nx = biasX + (tx - biasX) * 0.55
                    val ny = biasY + (ty - biasY) * 0.55
                    if (kotlin.math.abs(nx - biasX) > 0.003 || kotlin.math.abs(ny - biasY) > 0.003) {
                        biasX = nx
                        biasY = ny
                        controller.setZoom(s.zoomWithinLens, biasX, biasY)
                    }
                }
                _state.update { it.copy(tracking = res, biasX = biasX, biasY = biasY) }
            } else {
                if (!tracker.isActive) {
                    biasX = 0.0
                    biasY = 0.0
                    controller.setZoom(s.zoomWithinLens, 0.0, 0.0)
                    _state.update { it.copy(tracking = null, biasX = 0.0, biasY = 0.0) }
                } else {
                    _state.update { it.copy(tracking = res) }
                }
            }
        }
    }

    private fun biasForFullPoint(px: Double, py: Double, zoom: Double): Pair<Double, Double> {
        if (zoom <= 1.05) return 0.0 to 0.0
        val s = 1.0 - 1.0 / zoom
        if (s < 1e-4) return 0.0 to 0.0
        val bx = (((px.coerceIn(0.0, 1.0) - 0.5 / zoom) / s) - 0.5).coerceIn(-0.5, 0.5)
        val by = (((py.coerceIn(0.0, 1.0) - 0.5 / zoom) / s) - 0.5).coerceIn(-0.5, 0.5)
        return bx to by
    }

    // ---------------------------------------------------------------------------------------------
    // Settings
    // ---------------------------------------------------------------------------------------------

    private fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_state.value.settings)
        _state.update { it.copy(settings = updated) }
        settingsStore.save(updated)
    }

    fun setAiEnabled(enabled: Boolean) {
        updateSettings { it.copy(aiEnabled = enabled) }
    }

    fun setAiAlpha(alpha: Float) {
        updateSettings { it.copy(aiAlpha = alpha.coerceIn(0.15f, 0.5f)) }
    }

    fun setSteadyWait(enabled: Boolean) {
        updateSettings { it.copy(steadyWait = enabled) }
    }

    fun setOverviewMap(enabled: Boolean) {
        updateSettings { it.copy(overviewMap = enabled) }
    }

    fun setGrid(enabled: Boolean) {
        updateSettings { it.copy(grid = enabled) }
    }

    fun setAutoMoon(enabled: Boolean) {
        updateSettings { it.copy(autoMoonSettings = enabled) }
        val ev = computeEffectiveEvIndex(_state.value.mode)
        controller.setEvIndex(ev)
        lastAppliedEvIndex = ev
        _state.update { it.copy(effectiveEvIndex = ev) }
    }

    fun setSubjectTracking(enabled: Boolean) {
        updateSettings { it.copy(subjectTracking = enabled) }
        if (!enabled) resetTracking()
    }

    fun setBurstFrames(frames: Int) {
        updateSettings { it.copy(burstFrames = frames.coerceIn(0, 12)) }
    }

    fun setFormatPreference(pref: FormatPreference) {
        if (captureInFlight) return
        val changed = _state.value.settings.formatPreference != pref
        updateSettings { it.copy(formatPreference = pref) }
        if (changed) {
            tracker.clear()
            applyLensAndFormat()
        }
    }

    fun setEvIndex(index: Int) {
        val info = _state.value.openedInfo
        val minV = info?.aeCompMin ?: _state.value.lenses.firstOrNull { it.id == _state.value.selectedLensId }?.aeCompMin ?: -12
        val maxV = info?.aeCompMax ?: _state.value.lenses.firstOrNull { it.id == _state.value.selectedLensId }?.aeCompMax ?: 12
        val clamped = index.coerceIn(minV, maxV)
        updateSettings { it.copy(evCompIndex = clamped) }
        val effective = computeEffectiveEvIndex(_state.value.mode)
        controller.setEvIndex(effective)
        lastAppliedEvIndex = effective
        _state.update { it.copy(effectiveEvIndex = effective) }
    }

    fun dismissBanner() {
        _state.update { it.copy(banner = null) }
    }

    fun acceptMoonSuggestion() {
        selectMode(CaptureMode.MOON)
    }

    private fun aeStep(): Float {
        val info = _state.value.openedInfo
        if (info != null) return info.aeCompStep.coerceAtLeast(0.1f)
        val lens = _state.value.lenses.firstOrNull { it.id == _state.value.selectedLensId }
        return lens?.aeCompStep?.coerceAtLeast(0.1f) ?: 0.5f
    }

    private fun computeEffectiveEvIndex(mode: CaptureMode): Int {
        val s = _state.value
        val info = s.openedInfo
        val minV = info?.aeCompMin ?: -12
        val maxV = info?.aeCompMax ?: 12
        val step = aeStep()
        val biasEv = when (mode) {
            CaptureMode.MOON -> if (s.settings.autoMoonSettings) -1.7 else 0.0
            CaptureMode.LOW_LIGHT -> -0.3
            else -> 0.0
        }
        val biasSteps = (biasEv / step).roundToInt()
        return (s.settings.evCompIndex + biasSteps).coerceIn(minV, maxV)
    }

    // ---------------------------------------------------------------------------------------------
    // Shutter and processing
    // ---------------------------------------------------------------------------------------------

    fun onShutter() {
        if (captureInFlight) return
        val s = _state.value
        val info = s.openedInfo
        if (info == null) {
            _state.update { it.copy(banner = "Camera is not ready yet.") }
            return
        }
        captureInFlight = true
        val ctx = PendingContext(
            mode = s.mode,
            zoomWithin = s.zoomWithinLens,
            overallZoom = s.effectiveEquivZoom * s.zoomWithinLens,
            lensLabel = info.effectiveLabel,
            aiEnabled = s.settings.aiEnabled,
            aiAlpha = s.settings.aiAlpha,
        )
        pendingContext = ctx
        viewModelScope.launch {
            try {
                val g = _state.value.gyro
                if (s.settings.steadyWait && ctx.mode != CaptureMode.TRIPOD && g.available && !g.stable) {
                    _state.update { it.copy(waitingForSteady = true, waitFraction = 0f) }
                    val start = android.os.SystemClock.elapsedRealtime()
                    val timeoutMs = 2200L
                    while (true) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        val elapsed = now - start
                        val cur = gyroMonitor.state.value
                        _state.update { it.copy(waitFraction = (elapsed.toFloat() / timeoutMs).coerceIn(0f, 1f), gyro = cur) }
                        if (cur.stable && cur.samples >= 5) break
                        if (elapsed >= timeoutMs) break
                        delay(60)
                    }
                    _state.update { it.copy(waitingForSteady = false, waitFraction = 0f) }
                }
                val targetEv = computeEffectiveEvIndex(ctx.mode)
                if (targetEv != lastAppliedEvIndex) {
                    controller.setEvIndex(targetEv)
                    lastAppliedEvIndex = targetEv
                    delay(350)
                }
                val frames = computeFrameCount(info, ctx.mode)
                _state.update {
                    it.copy(
                        effectiveEvIndex = targetEv,
                        progress = UiProgress("Capturing frames 0/$frames", 0f, capturing = true),
                        banner = null,
                    )
                }
                val focusInfinity = ctx.mode == CaptureMode.MOON && _state.value.settings.autoMoonSettings
                controller.captureBurst(
                    com.pawar47.detailzoom.camera.BurstRequest(
                        frames = frames,
                        mode = ctx.mode.key,
                        evIndex = targetEv,
                        focusInfinity = focusInfinity,
                    )
                )
            } catch (e: Exception) {
                captureInFlight = false
                pendingContext = null
                _state.update { it.copy(waitingForSteady = false, progress = null, banner = e.message ?: "Capture failed") }
            }
        }
    }

    private fun computeFrameCount(info: OpenedCameraInfo, mode: CaptureMode): Int {
        val auto = if (info.captureFormat == "raw") profile.rawBurstFrames else profile.yuvBurstFrames
        var n = if (_state.value.settings.burstFrames > 0) _state.value.settings.burstFrames else auto
        if (mode == CaptureMode.LOW_LIGHT) n += 2
        if (mode == CaptureMode.TRIPOD) n += 2
        return n.coerceIn(1, 12)
    }

    private fun processBurst(result: com.pawar47.detailzoom.camera.BurstResult) {
        val ctx = pendingContext ?: PendingContext(
            CaptureMode.SUPER_RES, 1.0, 1.0, result.lensInfo.effectiveLabel, false, 0.35f
        )
        val dir = result.frames.firstOrNull()?.file?.parentFile
        if (dir == null) {
            captureInFlight = false
            pendingContext = null
            _state.update { it.copy(progress = null, banner = "Capture produced no frames") }
            return
        }
        val startedAt = System.currentTimeMillis()
        val date = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(startedAt))
        val id = "${date}_${idCounter.incrementAndGet()}"
        viewModelScope.launch {
            var finalBmp: Bitmap? = null
            var reconBmp: Bitmap? = null
            var originalBmp: Bitmap? = null
            try {
                if (modelParam == null || modelBin == null) {
                    val files = withContext(Dispatchers.IO) { ModelAssets.ensureExtracted(getApplication()) }
                    if (files != null) {
                        modelParam = files.first
                        modelBin = files.second
                    }
                }
                val useAi = ctx.aiEnabled && modelParam != null && modelBin != null
                val job = withContext(Dispatchers.IO) {
                    BurstJobWriter.write(
                        dir = dir,
                        burst = result,
                        zoomWithinLens = ctx.zoomWithin,
                        biasX = biasX,
                        biasY = biasY,
                        maxOutputPixels = profile.maxOutputPixels,
                        mode = ctx.mode.key,
                        aiEnabled = useAi,
                        aiAlpha = ctx.aiAlpha,
                        aiParam = modelParam,
                        aiBin = modelBin,
                        maxFrames = result.frames.size,
                        rotationDeg = previewRotationDeg,
                    )
                }
                _state.update { it.copy(progress = UiProgress("Preparing reconstruction", 0.15f)) }
                val progressCallback = object : NativeProgressCallback {
                    override fun onProgress(stage: String, fraction: Float) {
                        viewModelScope.launch {
                            _state.update { st ->
                                if (st.progress == null) st else st.copy(
                                    progress = UiProgress(stage, 0.15f + 0.80f * fraction.coerceIn(0f, 1f))
                                )
                            }
                        }
                    }
                }
                val nativeResult: NativeResult = withContext(Dispatchers.Default) {
                    NativeEngine.process(job.absolutePath, progressCallback)
                }
                if (!nativeResult.ok) {
                    throw IOException(nativeResult.error ?: "Reconstruction failed")
                }
                _state.update { it.copy(progress = UiProgress("Saving photographs", 0.96f)) }
                val decoded = withContext(Dispatchers.IO) { decodeOutputs(dir, nativeResult) }
                finalBmp = decoded.final
                reconBmp = decoded.recon
                originalBmp = decoded.original
                val record = withContext(Dispatchers.IO) {
                    val rec = galleryStore.saveSession(
                        id = id,
                        createdAt = startedAt,
                        modeKey = ctx.mode.key,
                        modeTitle = ctx.mode.title,
                        lensLabel = ctx.lensLabel,
                        overallZoom = ctx.overallZoom,
                        withinLensZoom = ctx.zoomWithin,
                        aiAlpha = ctx.aiAlpha,
                        width = nativeResult.outputWidth,
                        height = nativeResult.outputHeight,
                        finalBitmap = finalBmp!!,
                        reconBitmap = reconBmp,
                        originalBitmap = originalBmp!!,
                        diagnostics = nativeResult.diagnostics,
                    )
                    runCatching { dir.deleteRecursively() }
                    rec
                }
                finalBmp?.recycle()
                if (reconBmp !== finalBmp) reconBmp?.recycle()
                originalBmp?.recycle()
                finalBmp = null; reconBmp = null; originalBmp = null
                val gallery = withContext(Dispatchers.IO) { galleryStore.loadIndex() }
                captureInFlight = false
                pendingContext = null
                controller.close()
                _state.update {
                    it.copy(
                        progress = null,
                        screen = AppScreen.COMPARE,
                        selectedRecord = record,
                        compareVariant = CompareVariant.FINAL,
                        gallery = gallery,
                        waitingForSteady = false,
                        waitFraction = 0f,
                    )
                }
            } catch (e: Exception) {
                runCatching { dir.deleteRecursively() }
                finalBmp?.recycle(); reconBmp?.recycle(); originalBmp?.recycle()
                captureInFlight = false
                pendingContext = null
                _state.update {
                    it.copy(
                        progress = null,
                        banner = "Processing failed: ${e.message ?: e.javaClass.simpleName}",
                        waitingForSteady = false,
                    )
                }
            } catch (e: OutOfMemoryError) {
                runCatching { dir.deleteRecursively() }
                finalBmp?.recycle(); reconBmp?.recycle(); originalBmp?.recycle()
                captureInFlight = false
                pendingContext = null
                _state.update {
                    it.copy(progress = null, banner = "Not enough memory to save this capture. Try a smaller output profile or close other apps.")
                }
            }
        }
    }

    private data class DecodedOutputs(val final: Bitmap, val recon: Bitmap?, val original: Bitmap)

    private fun decodeOutputs(dir: File, result: NativeResult): DecodedOutputs {
        val w = result.outputWidth
        val h = result.outputHeight
        if (w <= 0 || h <= 0) throw IOException("Invalid output size")
        val original = decodeRgba(File(dir, "baseline.rgba"), w, h)
        val final = decodeRgba(File(dir, "final.rgba"), w, h)
        val recon = if (result.diagnostics["ai.used"] == "1") decodeRgba(File(dir, "recon.rgba"), w, h) else null
        return DecodedOutputs(final, recon, original)
    }

    private fun decodeRgba(file: File, w: Int, h: Int): Bitmap {
        val bytes = file.readBytes()
        val expected = w.toLong() * h * 4
        if (bytes.size.toLong() != expected) throw IOException("Output buffer size mismatch (${bytes.size} vs $expected)")
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
        return bmp
    }

    // ---------------------------------------------------------------------------------------------
    // Navigation and gallery
    // ---------------------------------------------------------------------------------------------

    fun openGallery() {
        if (captureInFlight) return
        controller.close()
        val list = galleryStore.loadIndex()
        _state.update { it.copy(screen = AppScreen.GALLERY, gallery = list, selectedRecord = null) }
    }

    fun openInfo() {
        if (captureInFlight) return
        controller.close()
        _state.update { it.copy(screen = AppScreen.INFO) }
    }

    fun openRecord(record: CaptureRecord) {
        _state.update { it.copy(screen = AppScreen.COMPARE, selectedRecord = record, compareVariant = CompareVariant.FINAL) }
    }

    fun setCompareVariant(variant: CompareVariant) {
        _state.update { it.copy(compareVariant = variant) }
    }

    fun deleteRecord(record: CaptureRecord) {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                galleryStore.deleteRecord(record)
                galleryStore.loadIndex()
            }
            val s = _state.value
            val stillOpen = s.selectedRecord?.id == record.id
            _state.update {
                it.copy(
                    gallery = list,
                    selectedRecord = if (stillOpen) null else it.selectedRecord,
                    screen = if (stillOpen && s.screen == AppScreen.COMPARE) AppScreen.GALLERY else it.screen,
                )
            }
        }
    }

    fun onBack(): Boolean {
        return when (_state.value.screen) {
            AppScreen.CAMERA -> false
            AppScreen.COMPARE -> {
                _state.update { it.copy(screen = AppScreen.GALLERY, selectedRecord = null) }
                true
            }
            AppScreen.GALLERY -> {
                _state.update { it.copy(screen = AppScreen.CAMERA) }
                if (_state.value.hasPermission && !captureInFlight) applyLensAndFormat()
                true
            }
            AppScreen.INFO -> {
                _state.update { it.copy(screen = AppScreen.CAMERA) }
                if (_state.value.hasPermission && !captureInFlight) applyLensAndFormat()
                true
            }
        }
    }

    fun loadBitmap(uri: String, maxDim: Int? = null): Bitmap? = galleryStore.loadBitmap(uri, maxDim)

    override fun onCleared() {
        super.onCleared()
        controller.shutdown()
    }
}
