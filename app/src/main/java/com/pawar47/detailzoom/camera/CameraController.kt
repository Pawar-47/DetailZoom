package com.pawar47.detailzoom.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CameraCaptureSession.CaptureCallback
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Rational
import android.util.Size
import android.view.Surface
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class FormatPreference { AUTO, RAW_ONLY, YUV_ONLY }

fun cfaColor(cfa: Int, x: Int, y: Int): Int {
    val bit = (x and 1) + 2 * (y and 1)
    return when (cfa and 3) {
        0 -> intArrayOf(0, 1, 1, 2)[bit] // RGGB
        1 -> intArrayOf(1, 0, 2, 1)[bit] // GRBG
        2 -> intArrayOf(1, 2, 0, 1)[bit] // GBRG
        else -> intArrayOf(2, 1, 1, 0)[bit] // BGGR
    }
}

data class OpenedCameraInfo(
    val requestedLens: LensOption,
    val effectiveEquivZoom: Double,
    val initialZoomWithin: Double,
    val effectiveLabel: String,
    val openedId: String,
    val logicalFallback: Boolean,
    val fallbackNote: String?,
    val captureFormat: String,
    val captureWidth: Int,
    val captureHeight: Int,
    val previewWidth: Int,
    val previewHeight: Int,
    val sensorOrientation: Int,
    val capturePixels: Long,
    val rawAvailable: Boolean,
    val rawNote: String?,
    val maxInputPixels: Int,
    val aeCompMin: Int,
    val aeCompMax: Int,
    val aeCompStep: Float,
)

data class BurstRequest(
    val frames: Int,
    val mode: String,
    val evIndex: Int,
    val focusInfinity: Boolean,
)

data class BurstFrame(
    val file: File,
    val width: Int,
    val height: Int,
    val timestampNs: Long,
    val exposureNs: Double,
    val iso: Double,
    val wb: DoubleArray,
    val ccm: DoubleArray,
    val focusDistance: Double,
    val black: DoubleArray,
    val white: Double,
    val cfa: Int,
)

data class BurstResult(
    val format: String,
    val frames: List<BurstFrame>,
    val fullWidth: Int,
    val fullHeight: Int,
    val lensInfo: OpenedCameraInfo,
    val warnings: List<String>,
)

/**
 * Camera2 controller: preview, zoom crop, tap metering, EV, and locked RAW/YUV burst capture.
 * All Camera2 callbacks run on a dedicated HandlerThread; burst orchestration runs on its own
 * single-thread executor and communicates with callbacks through a small synchronized state.
 */
class CameraController(
    private val context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onCameraOpened(info: OpenedCameraInfo)
        fun onCameraClosed()
        fun onCameraError(message: String)
        fun onBurstProgress(captured: Int, total: Int)
        fun onBurstReady(result: BurstResult)
        fun onBurstError(message: String)
    }

    private data class OpenParams(
        val lens: LensOption,
        val format: FormatPreference,
        val maxInputPixels: Int,
        val openedId: String,
        val logicalFallback: Boolean,
    )

    private data class CapturedImage(val timestampNs: Long, val file: File, val width: Int, val height: Int)

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraThread = HandlerThread("DetailZoomCamera").also { it.start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val captureExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "DetailZoomBurst") }

    @Volatile private var cameraDevice: CameraDevice? = null
    @Volatile private var session: CameraCaptureSession? = null
    @Volatile private var captureReader: ImageReader? = null
    @Volatile private var previewSurface: Surface? = null
    private var previewTexture: SurfaceTexture? = null

    private var openParams: OpenParams? = null
    private var openedInfo: OpenedCameraInfo? = null
    private var openedChars: CameraCharacteristics? = null
    private var openedActive: Rect = Rect(0, 0, 4000, 3000)
    private var openedSensorOrientation = 90
    private var captureUsesRaw = false
    private var captureSize = Size(4000, 3000)
    private var previewSize = Size(1440, 1080)
    private var rawCfa = 0
    private var rawBlack = DoubleArray(4) { 0.0 }
    private var rawWhite = 1023.0
    private var openedHasOis = false
    private var openedHasAf = false
    private var openedManualSensor = false
    private var openedManualPost = false
    private var openedAeMin = 0
    private var openedAeMax = 0
    private var openedAeStep = 0.5f
    private var openedMaxInputPixels = 12_000_000
    private var fallbackReason: String? = null

    private var previewBuilder: CaptureRequest.Builder? = null
    private var previewRepeating = false
    private var zoomWithinLens = 1.0
    private var biasX = 0.0
    private var biasY = 0.0
    private var evIndex = 0
    private var opening = false
    private var closing = false

    private val capturing = AtomicBoolean(false)
    private val captureLock = Object()
    @Volatile private var latestResult: TotalCaptureResult? = null
    @Volatile private var burstActive = false
    private var burstExpected = 0
    private var burstDir: File? = null
    private val burstImages = ArrayList<CapturedImage>()
    private val burstResults = HashMap<Long, TotalCaptureResult>()
    private val imageCounter = AtomicInteger(0)
    private var burstFormat = "raw"
    private var burstFormatW = 0
    private var burstFormatH = 0

    private val previewCallback = object : CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            latestResult = result
            synchronized(captureLock) { captureLock.notifyAll() }
        }
    }

    private val readerListener = ImageReader.OnImageAvailableListener { reader ->
        val image: Image = try {
            reader.acquireNextImage() ?: return@OnImageAvailableListener
        } catch (e: Exception) {
            return@OnImageAvailableListener
        }
        try {
            if (!burstActive) return@OnImageAvailableListener
            val dir = burstDir ?: return@OnImageAvailableListener
            val ts = image.timestamp
            val idx = imageCounter.getAndIncrement()
            val ext = if (burstFormat == "raw") "raw" else "yuv"
            val file = File(dir, "f$idx.$ext")
            val ok = try {
                if (burstFormat == "raw") writeRawCompact(image, file, burstFormatW, burstFormatH)
                else writeYuvCompact(image, file, burstFormatW, burstFormatH)
            } catch (e: Exception) {
                false
            }
            if (ok) {
                synchronized(captureLock) {
                    burstImages.add(CapturedImage(ts, file, burstFormatW, burstFormatH))
                    captureLock.notifyAll()
                }
                postMain { listener.onBurstProgress(min(burstExpected, burstImages.size), burstExpected) }
            }
        } finally {
            image.close()
        }
    }

    fun attachPreview(texture: SurfaceTexture, width: Int, height: Int) {
        cameraHandler.post {
            previewTexture = texture
            // Camera2 takes the preview stream size from the SurfaceTexture's default buffer
            // size. Without setting it explicitly the stream inherited the portrait view size
            // instead of the supported landscape preview size, which rotated/distorted preview.
            if (previewSize.width > 0 && previewSize.height > 0) {
                texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            }
            previewSurface?.release()
            previewSurface = Surface(texture)
            if (openParams != null && cameraDevice == null && !opening) {
                openParams?.let { openCamera(it) }
            } else if (session == null && cameraDevice != null && openedInfo != null) {
                createSessionForCurrentReader()
            }
        }
    }

    fun detachPreview() {
        cameraHandler.post {
            previewTexture = null
            closeInternal(notify = true)
        }
    }

    fun configure(lens: LensOption, format: FormatPreference, maxInputPixels: Int) {
        cameraHandler.post {
            openParams = OpenParams(lens, format, maxInputPixels, lens.id, false)
            openedMaxInputPixels = maxInputPixels
            if (previewTexture != null) {
                closeInternal(notify = false)
                previewSurface = previewTexture?.let { Surface(it) }
                openParams?.let { openCamera(it) }
            }
        }
    }

    fun close() {
        cameraHandler.post { closeInternal(notify = true) }
    }

    fun shutdown() {
        cameraHandler.post { closeInternal(notify = false) }
        cameraThread.quitSafely()
        captureExecutor.shutdownNow()
    }

    fun setZoom(zoom: Double, biasX: Double, biasY: Double) {
        cameraHandler.post {
            zoomWithinLens = max(1.0, zoom)
            this.biasX = biasX
            this.biasY = biasY
            applyPreviewRequest()
        }
    }

    fun setEvIndex(index: Int) {
        cameraHandler.post {
            evIndex = index.coerceIn(openedAeMin, openedAeMax)
            applyPreviewRequest()
        }
    }

    fun focusAt(nx: Float, ny: Float) {
        cameraHandler.post {
            val builder = previewBuilder ?: return@post
            val sess = session ?: return@post
            if (!openedHasAf) return@post
            val active = openedActive
            val crop = ZoomMath.cropRect(
                active.left, active.top, active.width(), active.height(),
                zoomWithinLens, biasX, biasY
            )
            val fx = (crop[0] + nx.coerceIn(0f, 1f) * crop[2]).toInt()
            val fy = (crop[1] + ny.coerceIn(0f, 1f) * crop[3]).toInt()
            val halfW = max(30, crop[2] / 12)
            val halfH = max(30, crop[3] / 12)
            val left = (fx - halfW).coerceIn(active.left, max(active.left, active.left + active.width() - 2 * halfW))
            val top = (fy - halfH).coerceIn(active.top, max(active.top, active.top + active.height() - 2 * halfH))
            val rect = arrayOf(MeteringRectangle(Rect(left, top, left + 2 * halfW, top + 2 * halfH), 1000))
            try {
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, rect)
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, rect)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                val triggerReq = builder.build()
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                sess.capture(triggerReq, null, cameraHandler)
                if (previewRepeating) {
                    sess.setRepeatingRequest(builder.build(), previewCallback, cameraHandler)
                }
            } catch (_: Exception) {
            }
        }
    }

    fun captureBurst(request: BurstRequest) {
        if (!capturing.compareAndSet(false, true)) {
            postMain { listener.onBurstError("Capture already in progress") }
            return
        }
        captureExecutor.execute {
            try {
                runBurst(request)
            } catch (e: Exception) {
                postMain { listener.onBurstError(e.message ?: "Burst failed") }
            } finally {
                synchronized(captureLock) {
                    burstActive = false
                    burstExpected = 0
                }
                capturing.set(false)
                cameraHandler.post { restartPreview() }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Opening / session creation (camera handler thread)
    // ---------------------------------------------------------------------------------------------

    private fun openCamera(params: OpenParams) {
        opening = true
        closing = false
        try {
            manager.openCamera(params.openedId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (closing) {
                        device.close()
                        return
                    }
                    cameraDevice = device
                    opening = false
                    setupAfterOpen(device, params)
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    if (cameraDevice === device) cameraDevice = null
                    opening = false
                    if (!retryLogicalFallback(params, "open error $error")) {
                        postMain { listener.onCameraError("Camera open error ($error)") }
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    if (cameraDevice === device) cameraDevice = null
                    postMain { listener.onCameraError("Camera disconnected") }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            opening = false
            if (!retryLogicalFallback(params, "open failed: ${e.message}")) {
                postMain { listener.onCameraError("Cannot open camera: ${e.message}") }
            }
        }
    }

    /**
     * Retries the selected lens through its parent logical camera when a physical camera ID
     * cannot be opened directly (common for Samsung/Pixel telephoto IDs in third-party apps).
     * The logical camera then applies a crop matching the requested lens's field of view.
     */
    private fun retryLogicalFallback(params: OpenParams, reason: String): Boolean {
        val fallback = params.lens.fallbackId
        if (params.logicalFallback || fallback == null || fallback == params.openedId) return false
        fallbackReason = reason
        val retry = params.copy(openedId = fallback, logicalFallback = true)
        openParams = retry
        opening = false
        previewRepeating = false
        previewBuilder = null
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { captureReader?.setOnImageAvailableListener(null, null); captureReader?.close() } catch (_: Exception) {}
        captureReader = null
        val dev = cameraDevice
        cameraDevice = null
        try { dev?.close() } catch (_: Exception) {}
        openedInfo = null
        openCamera(retry)
        return true
    }

    private fun tryLogicalFallback(reason: String): Boolean {
        val params = openParams ?: return false
        return retryLogicalFallback(params, reason)
    }

    private fun setupAfterOpen(device: CameraDevice, params: OpenParams) {
        if (!params.logicalFallback) fallbackReason = null
        val chars = try {
            manager.getCameraCharacteristics(params.openedId)
        } catch (e: Exception) {
            postMain { listener.onCameraError("Camera characteristics unavailable") }
            return
        }
        openedChars = chars
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        if (activeArray == null && params.lens.fallbackId != null && tryLogicalFallback("no active array metadata")) return
        openedActive = activeArray ?: Rect(0, 0, 4000, 3000)
        openedSensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        openedManualSensor = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        openedManualPost = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING)
        val ois = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        openedHasOis = ois?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        openedHasAf = afModes?.any { it != CameraMetadata.CONTROL_AF_MODE_OFF } == true
        val aeRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        openedAeMin = aeRange?.lower ?: 0
        openedAeMax = aeRange?.upper ?: 0
        val aeStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP) ?: Rational(1, 1)
        openedAeStep = if (aeStep.denominator != 0 && aeStep.numerator != 0) aeStep.numerator.toFloat() / aeStep.denominator else 0.5f
        evIndex = evIndex.coerceIn(openedAeMin, openedAeMax)

        val cfaValue = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ?: CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
        rawCfa = when (cfaValue) {
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> 1
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> 2
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> 3
            else -> 0
        }
        rawWhite = (chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023).toDouble()
        val bl = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        if (bl != null) {
            // Convert the 2x2 pattern to [R, G, G, B] in the order our native calibration expects.
            var r = 0.0
            var g = 0.0
            var b = 0.0
            var gn = 0
            for (row in 0..1) {
                for (col in 0..1) {
                    val off = bl.getOffsetForIndex(col, row).toDouble()
                    when (com.pawar47.detailzoom.camera.cfaColor(rawCfa, col, row)) {
                        0 -> r = off
                        1 -> { g += off; gn++ }
                        2 -> b = off
                    }
                }
            }
            if (gn > 0) g /= gn
            rawBlack = doubleArrayOf(r, g, g, b)
        }

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map == null) {
            if (!retryLogicalFallback(params, "no stream configuration")) {
                postMain { listener.onCameraError("Camera stream configuration unavailable") }
            }
            return
        }

        // Preview size: 4:3, <= ~2 MP for bandwidth.
        val previewSizes = (map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty())
        previewSize = choosePreviewSize(previewSizes)
        previewTexture?.let { tex ->
            tex.setDefaultBufferSize(previewSize.width, previewSize.height)
            previewSurface?.release()
            previewSurface = Surface(tex)
        }

        // Capture format and size.
        val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
        val rawBest = rawSizes.maxByOrNull { it.width.toLong() * it.height }
        val rawSupported = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) && rawBest != null
        var rawNote: String? = null
        val wantRaw = when (params.format) {
            FormatPreference.AUTO -> rawSupported
            FormatPreference.RAW_ONLY -> rawSupported
            FormatPreference.YUV_ONLY -> false
        }
        if (params.format == FormatPreference.RAW_ONLY && !rawSupported) rawNote = "RAW not advertised by this camera; using YUV"
        captureUsesRaw = wantRaw
        if (captureUsesRaw) {
            captureSize = rawBest!!
        } else {
            val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
            val chosen = chooseCaptureYuvSize(yuvSizes, openedMaxInputPixels)
            if (chosen == null) {
                captureUsesRaw = rawSupported && rawBest != null
                if (captureUsesRaw) captureSize = rawBest!! else {
                    if (!retryLogicalFallback(params, "no supported capture stream")) {
                        postMain { listener.onCameraError("No supported capture stream") }
                    }
                    return
                }
            } else {
                captureSize = chosen
            }
        }

        // Effective lens description for the camera actually opened. When a physical tele lens
        // cannot be opened directly, the parent logical camera is used with a crop matching the
        // requested lens's field of view, and the UI says so.
        val logicalFallback = params.logicalFallback
        val requestedZoom = params.lens.equivZoom
        val fallbackCrop = logicalFallback && requestedZoom > 1.15
        val effectiveEquiv = if (logicalFallback) 1.0 else requestedZoom
        val initialZoom = if (fallbackCrop) requestedZoom.coerceIn(1.0, ZoomMath.MAX_OVERALL_ZOOM) else 1.0
        val effectiveLabel = when {
            logicalFallback && fallbackCrop -> "Main (crop for ${params.lens.label} · fallback)"
            logicalFallback -> "Main (logical fallback)"
            else -> params.lens.label
        }
        val fallbackNote = if (logicalFallback) {
            val why = fallbackReason?.let { " ($it)" } ?: ""
            val cropNote = if (fallbackCrop) "; applying a ${ZoomMath.displayZoom(requestedZoom)} crop on the main sensor" else ""
            "${params.lens.label} (camera id ${params.lens.id}) was not directly openable$why; using logical camera ${params.openedId}$cropNote"
        } else null
        val info = OpenedCameraInfo(
            requestedLens = params.lens,
            effectiveEquivZoom = effectiveEquiv,
            initialZoomWithin = initialZoom,
            effectiveLabel = effectiveLabel,
            openedId = params.openedId,
            logicalFallback = logicalFallback,
            fallbackNote = fallbackNote,
            captureFormat = if (captureUsesRaw) "raw" else "yuv",
            captureWidth = captureSize.width,
            captureHeight = captureSize.height,
            previewWidth = previewSize.width,
            previewHeight = previewSize.height,
            sensorOrientation = openedSensorOrientation,
            capturePixels = captureSize.width.toLong() * captureSize.height,
            rawAvailable = rawSupported,
            rawNote = rawNote,
            maxInputPixels = openedMaxInputPixels,
            aeCompMin = openedAeMin,
            aeCompMax = openedAeMax,
            aeCompStep = openedAeStep,
        )
        openedInfo = info
        zoomWithinLens = initialZoom
        biasX = 0.0
        biasY = 0.0
        createSessionForCurrentReader()
    }

    private fun choosePreviewSize(sizes: List<Size>): Size {
        val targetAspect = openedActive.width().toFloat() / max(1, openedActive.height())
        val filtered = sizes.filter { it.width % 2 == 0 && it.height % 2 == 0 && it.width <= 1920 && it.height <= 1440 && it.width.toLong() * it.height <= 2_200_000 }
        val sameAspect = filtered.filter { abs(it.width.toFloat() / it.height - targetAspect) < 0.04f }
        return (sameAspect.maxByOrNull { it.width.toLong() * it.height } ?: filtered.minByOrNull { it.width.toLong() * it.height }
            ?: sizes.minByOrNull { it.width.toLong() * it.height } ?: Size(1280, 720))
    }

    private fun chooseCaptureYuvSize(sizes: List<Size>, maxInputPixels: Int): Size? {
        val even = sizes.filter { it.width % 2 == 0 && it.height % 2 == 0 }
        if (even.isEmpty()) return null
        val targetAspect = openedActive.width().toFloat() / max(1, openedActive.height())
        val underCap = even.filter { it.width.toLong() * it.height <= maxInputPixels && it.width.toLong() * it.height <= 12_500_000L }
        val pool = if (underCap.isNotEmpty()) underCap else even
        val sameAspect = pool.filter { abs(it.width.toFloat() / it.height - targetAspect) < 0.045f }
        return (sameAspect.maxByOrNull { it.width.toLong() * it.height } ?: pool.maxByOrNull { it.width.toLong() * it.height })
    }

    private fun createSessionForCurrentReader() {
        val device = cameraDevice ?: return
        val preview = previewSurface ?: return
        val info = openedInfo ?: return
        try { session?.close() } catch (_: Exception) {}
        session = null
        previewRepeating = false
        val old = captureReader
        if (old != null) {
            old.setOnImageAvailableListener(null, null)
            old.close()
        }
        val maxImages = 6
        val reader = try {
            ImageReader.newInstance(
                captureSize.width, captureSize.height,
                if (captureUsesRaw) ImageFormat.RAW_SENSOR else ImageFormat.YUV_420_888,
                maxImages
            )
        } catch (e: Exception) {
            // RAW buffers unavailable at this size -> switch to YUV.
            if (captureUsesRaw) {
                switchToYuvFallback("RAW reader could not be created; using YUV")
                return
            }
            if (tryLogicalFallback("capture reader failed: ${e.message}")) return
            postMain { listener.onCameraError("Cannot create capture reader: ${e.message}") }
            return
        }
        reader.setOnImageAvailableListener(readerListener, cameraHandler)
        captureReader = reader
        burstFormat = if (captureUsesRaw) "raw" else "yuv"
        try {
            val outputs = listOf(OutputConfiguration(preview), OutputConfiguration(reader.surface))
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                Executor { command -> cameraHandler.post(command) },
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (closing || cameraDevice == null) {
                            session.close()
                            return
                        }
                        this@CameraController.session = session
                        startPreviewLocked(session)
                        val outInfo = openedInfo ?: info
                        postMain { listener.onCameraOpened(outInfo) }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (captureUsesRaw) {
                            switchToYuvFallback("RAW capture session not supported with preview; using YUV")
                        } else if (!tryLogicalFallback("capture session configuration failed")) {
                            postMain { listener.onCameraError("Camera session configuration failed") }
                        }
                    }
                }
            )
            device.createCaptureSession(config)
        } catch (e: Exception) {
            if (captureUsesRaw) {
                switchToYuvFallback("RAW session failed: ${e.message}; using YUV")
            } else if (!tryLogicalFallback("capture session failed: ${e.message}")) {
                postMain { listener.onCameraError("Cannot create capture session: ${e.message}") }
            }
        }
    }

    private fun switchToYuvFallback(note: String) {
        val chars = openedChars ?: return
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val chosen = chooseCaptureYuvSize(yuvSizes, openedMaxInputPixels)
        if (chosen == null) {
            if (!tryLogicalFallback("no YUV capture stream on physical camera")) {
                postMain { listener.onCameraError("No YUV capture stream available") }
            }
            return
        }
        captureUsesRaw = false
        captureSize = chosen
        val info = openedInfo
        if (info != null) {
            openedInfo = info.copy(
                captureFormat = "yuv",
                captureWidth = chosen.width,
                captureHeight = chosen.height,
                capturePixels = chosen.width.toLong() * chosen.height,
                rawNote = note,
            )
        }
        createSessionForCurrentReader()
    }

    private fun startPreviewLocked(sess: CameraCaptureSession) {
        val preview = previewSurface ?: return
        val device = cameraDevice ?: return
        val builder = try {
            device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        } catch (e: Exception) {
            postMain { listener.onCameraError("Cannot build preview request") }
            return
        }
        builder.addTarget(preview)
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        if (openedHasAf) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        } else {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        }
        if (openedHasOis) {
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
        }
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIndex.coerceIn(openedAeMin, openedAeMax))
        builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
        builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
        previewBuilder = builder
        applyCropToBuilder(builder)
        try {
            sess.setRepeatingRequest(builder.build(), previewCallback, cameraHandler)
            previewRepeating = true
        } catch (e: Exception) {
            postMain { listener.onCameraError("Preview request failed: ${e.message}") }
        }
    }

    private fun applyCropToBuilder(builder: CaptureRequest.Builder) {
        val active = openedActive
        val crop = ZoomMath.cropRect(
            active.left, active.top, active.width(), active.height(),
            zoomWithinLens, biasX, biasY
        )
        builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(crop[0], crop[1], crop[0] + crop[2], crop[1] + crop[3]))
    }

    private fun applyPreviewRequest() {
        val builder = previewBuilder ?: return
        val sess = session ?: return
        if (capturing.get()) return
        try {
            applyCropToBuilder(builder)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIndex.coerceIn(openedAeMin, openedAeMax))
            if (previewRepeating) {
                sess.setRepeatingRequest(builder.build(), previewCallback, cameraHandler)
            }
        } catch (_: Exception) {
        }
    }

    private fun restartPreview() {
        if (capturing.get()) return
        val builder = previewBuilder ?: return
        val sess = session ?: return
        try {
            applyCropToBuilder(builder)
            // Ensure 3A unlock after the burst.
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
            if (openedHasAf) builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            sess.setRepeatingRequest(builder.build(), previewCallback, cameraHandler)
            previewRepeating = true
        } catch (_: Exception) {
        }
    }

    private fun closeInternal(notify: Boolean) {
        closing = true
        opening = false
        previewRepeating = false
        previewBuilder = null
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null
        try {
            captureReader?.setOnImageAvailableListener(null, null)
            captureReader?.close()
        } catch (_: Exception) {
        }
        captureReader = null
        previewSurface?.release()
        previewSurface = null
        openedInfo = null
        openedChars = null
        latestResult = null
        if (notify) postMain { listener.onCameraClosed() }
    }

    // ---------------------------------------------------------------------------------------------
    // Burst capture (capture executor thread)
    // ---------------------------------------------------------------------------------------------

    private fun runBurst(request: BurstRequest) {
        val device = cameraDevice
        val sess = session
        val reader = captureReader
        val info = openedInfo
        if (device == null || sess == null || reader == null || info == null) {
            postMain { listener.onBurstError("Camera is not ready") }
            return
        }
        if (!info.captureFormat.isNotEmpty()) {
            postMain { listener.onBurstError("Camera is not ready") }
            return
        }
        val frameCount = request.frames.coerceIn(1, 12)

        // Wait for a preview metering result and, when possible, AE convergence.
        val waitStart = SystemClock.elapsedRealtime()
        var res: TotalCaptureResult? = null
        while (SystemClock.elapsedRealtime() - waitStart < 1500) {
            val r = latestResult
            if (r != null) {
                res = r
                val aeState = r.get(CaptureResult.CONTROL_AE_STATE)
                val ready = aeState == null || aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                    aeState == CaptureResult.CONTROL_AE_STATE_LOCKED || aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
                if (ready) break
            }
            synchronized(captureLock) {
                try { captureLock.wait(50) } catch (_: InterruptedException) {}
            }
        }
        val last = res ?: latestResult
        if (last == null) {
            postMain { listener.onBurstError("Camera metering is not ready") }
            return
        }

        val manual = openedManualSensor && openedManualPost
        val exposureNs = (last.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 10_000_000L).coerceAtLeast(1_000L)
        val iso = (last.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100).coerceAtLeast(1)
        val frameDurationNs = (last.get(CaptureResult.SENSOR_FRAME_DURATION) ?: (exposureNs * 1.15).toLong()).coerceAtLeast(exposureNs)
        val focusDistance = if (openedHasAf) {
            if (request.focusInfinity && request.mode == "moon") 0f else (last.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f)
        } else 0f
        val gains = last.get(CaptureResult.COLOR_CORRECTION_GAINS)
        val ccm = last.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
        val lockedWb = DoubleArray(4) { i ->
            when (i) {
                0 -> gains?.red?.toDouble() ?: 1.0
                1 -> gains?.greenEven?.toDouble() ?: 1.0
                2 -> gains?.greenOdd?.toDouble() ?: 1.0
                else -> gains?.blue?.toDouble() ?: 1.0
            }
        }
        val lockedCcm = DoubleArray(9) { i ->
            if (ccm != null) ccm.getElement(i % 3, i / 3).toDouble() else if (i % 4 == 0) 1.0 else 0.0
        }

        val dir = File(context.cacheDir, "burst-${System.currentTimeMillis()}").apply { mkdirs() }
        val warnings = ArrayList<String>()
        synchronized(captureLock) {
            burstDir = dir
            burstImages.clear()
            burstResults.clear()
            imageCounter.set(0)
            burstExpected = frameCount
            burstFormat = info.captureFormat
            burstFormatW = info.captureWidth
            burstFormatH = info.captureHeight
            burstActive = true
            captureLock.notifyAll()
        }

        try {
            for (i in 0 until frameCount) {
                val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                builder.addTarget(reader.surface)
                builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO)
                // Full sensor crop: zoom is applied in the native reconstruction, not by the ISP.
                builder.set(CaptureRequest.SCALER_CROP_REGION, openedActive)
                if (openedHasOis) {
                    builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
                }
                if (info.captureFormat == "yuv") {
                    builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                    builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL)
                    builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF)
                }
                if (manual) {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                    builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNs)
                    builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                    builder.set(CaptureRequest.SENSOR_FRAME_DURATION, frameDurationNs)
                    builder.set(CaptureRequest.CONTROL_AWB_LOCK, true)
                    builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
                    if (openedHasAf && request.mode != "moon") {
                        builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                        builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)
                    } else if (openedHasAf && request.mode == "moon") {
                        builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                        builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, if (request.focusInfinity) 0f else focusDistance)
                    }
                } else {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                    builder.set(CaptureRequest.CONTROL_AE_LOCK, true)
                    builder.set(CaptureRequest.CONTROL_AWB_LOCK, true)
                    builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, request.evIndex.coerceIn(openedAeMin, openedAeMax))
                    if (openedHasAf) builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    warnings.add("Manual sensor control unavailable; exposure locked with AE/AWB lock flags")
                }
                val req = builder.build()
                sess.capture(req, object : CaptureCallback() {
                    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                        val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0L
                        synchronized(captureLock) {
                            burstResults[ts] = result
                            captureLock.notifyAll()
                        }
                    }
                }, cameraHandler)
            }

            val timeoutMs = max(12_000L, 2_600L * frameCount)
            val start = SystemClock.elapsedRealtime()
            synchronized(captureLock) {
                while (burstImages.size < frameCount && SystemClock.elapsedRealtime() - start < timeoutMs) {
                    try { captureLock.wait(100) } catch (_: InterruptedException) { break }
                }
            }
            // Brief grace period for the final CaptureResult callbacks.
            val graceStart = SystemClock.elapsedRealtime()
            synchronized(captureLock) {
                while (burstImages.any { burstResults[it.timestampNs] == null } && SystemClock.elapsedRealtime() - graceStart < 350) {
                    try { captureLock.wait(30) } catch (_: InterruptedException) { break }
                }
            }
            val images: List<CapturedImage>
            val resultMap: Map<Long, TotalCaptureResult>
            synchronized(captureLock) {
                burstActive = false
                images = burstImages.sortedBy { it.timestampNs }
                resultMap = HashMap(burstResults)
            }
            if (images.isEmpty()) {
                postMain { listener.onBurstError("No frames were delivered by the camera") }
                return
            }
            if (images.size < frameCount) {
                warnings.add("Captured ${images.size} of $frameCount frames before timeout")
            }
            val frames = images.mapIndexed { idx, im ->
                val r = resultMap[im.timestampNs]
                val wbFromResult = r?.get(CaptureResult.COLOR_CORRECTION_GAINS)
                val wb = if (wbFromResult != null) doubleArrayOf(
                    wbFromResult.red.toDouble(), wbFromResult.greenEven.toDouble(),
                    wbFromResult.greenOdd.toDouble(), wbFromResult.blue.toDouble()
                ) else lockedWb
                val ccmFromResult = r?.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
                val ccmVals = if (ccmFromResult != null) DoubleArray(9) { i -> ccmFromResult.getElement(i % 3, i / 3).toDouble() } else lockedCcm
                val exp = (r?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: r?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: exposureNs).toDouble()
                val isoVal = (r?.get(CaptureResult.SENSOR_SENSITIVITY) ?: iso).toDouble()
                val focusVal = (if (manual && request.mode == "moon" && request.focusInfinity) 0f else (r?.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: focusDistance)).toDouble()
                BurstFrame(
                    file = im.file,
                    width = im.width,
                    height = im.height,
                    timestampNs = im.timestampNs,
                    exposureNs = exp,
                    iso = isoVal,
                    wb = if (r != null) wb else lockedWb,
                    ccm = if (r != null) ccmVals else lockedCcm,
                    focusDistance = focusVal,
                    black = rawBlack.copyOf(),
                    white = rawWhite,
                    cfa = rawCfa,
                )
            }
            val outInfo = openedInfo ?: info
            val result = BurstResult(
                format = info.captureFormat,
                frames = frames,
                fullWidth = info.captureWidth,
                fullHeight = info.captureHeight,
                lensInfo = outInfo,
                warnings = warnings,
            )
            postMain { listener.onBurstReady(result) }
        } catch (e: Exception) {
            synchronized(captureLock) { burstActive = false }
            postMain { listener.onBurstError(e.message ?: "Burst capture failed") }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Frame writers
    // ---------------------------------------------------------------------------------------------

    private fun writeRawCompact(image: Image, file: File, width: Int, height: Int): Boolean {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val rowBytes = width * 2
        if (buffer.capacity() < rowStride * height) return false
        BufferedOutputStream(FileOutputStream(file), 1 shl 20).use { out ->
            val row = ByteArray(rowStride)
            for (r in 0 until height) {
                buffer.position(r * rowStride)
                buffer.get(row, 0, rowStride)
                out.write(row, 0, rowBytes)
            }
        }
        return true
    }

    private fun writeYuvCompact(image: Image, file: File, width: Int, height: Int): Boolean {
        val planes = image.planes
        if (planes.size < 3) return false
        BufferedOutputStream(FileOutputStream(file), 1 shl 20).use { out ->
            writeYuvPlane(out, planes[0], width, height)
            writeYuvPlane(out, planes[1], width / 2, height / 2)
            writeYuvPlane(out, planes[2], width / 2, height / 2)
        }
        return true
    }

    private fun writeYuvPlane(out: BufferedOutputStream, plane: Image.Plane, outW: Int, outH: Int) {
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val row = ByteArray(rowStride + 8)
        val compact = ByteArray(outW)
        for (r in 0 until outH) {
            val start = r * rowStride
            if (start >= buffer.limit()) break
            val toRead = min(rowStride, buffer.limit() - start)
            buffer.position(start)
            buffer.get(row, 0, toRead)
            for (x in 0 until outW) {
                val src = x * pixelStride
                compact[x] = if (src < toRead) row[src] else 128.toByte()
            }
            out.write(compact)
        }
    }

    private fun postMain(block: () -> Unit) {
        mainHandler.post(block)
    }
}
