package com.pawar47.detailzoom.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Rational
import android.util.Size
import kotlin.math.abs
import kotlin.math.max

data class LensOption(
    val id: String,
    val fallbackId: String?,
    val label: String,
    val isTele: Boolean,
    val equivZoom: Double,
    val focalLengthMm: Float,
    val focal35mm: Float,
    val activeLeft: Int,
    val activeTop: Int,
    val activeWidth: Int,
    val activeHeight: Int,
    val sensorOrientation: Int,
    val rawWidth: Int,
    val rawHeight: Int,
    val supportsRaw: Boolean,
    val supportsBurst: Boolean,
    val supportsManualSensor: Boolean,
    val supportsManualPost: Boolean,
    val hasOis: Boolean,
    val hasAf: Boolean,
    val hasFlash: Boolean,
    val hardwareLevel: Int,
    val yuvSizes: List<Size>,
    val aeCompMin: Int,
    val aeCompMax: Int,
    val aeCompStep: Float,
    val minFocusDistance: Float?,
) {
    val hardwareLevelLabel: String
        get() = when (hardwareLevel) {
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "LEVEL $hardwareLevel"
        }
}

data class CameraEnumeration(
    val lenses: List<LensOption>,
    val error: String? = null,
    val backCameraCount: Int = 0,
)

class CameraEnumerator(private val context: Context) {

    private data class TopCamera(
        val id: String,
        val chars: CameraCharacteristics,
        val focal: Float,
        val focal35: Float,
        val logical: Boolean,
    )

    fun enumerate(): CameraEnumeration {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return CameraEnumeration(emptyList(), "CameraManager unavailable")
        return try {
            val ids = manager.cameraIdList
            val topBack = ArrayList<TopCamera>()
            for (id in ids) {
                val chars = try {
                    manager.getCameraCharacteristics(id)
                } catch (e: Exception) {
                    continue
                }
                if (chars.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
                val focal = chooseBaseFocal(chars)
                val focal35 = focalTo35(chars, focal)
                val logical = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true
                topBack.add(TopCamera(id, chars, focal, focal35, logical))
            }
            if (topBack.isEmpty()) return CameraEnumeration(emptyList(), "No back camera found")

            // Main reference 35mm-equivalent: prefer a top-level camera near 26 mm (the main camera).
            val normal = topBack.filter { it.focal35 in 18f..42f }
            val mainTop = normal.minByOrNull { abs(it.focal35 - 26f) }
                ?: topBack.minByOrNull { abs(it.focal35 - 26f) }
                ?: topBack.first()
            val mainFocal35 = mainTop.focal35

            val out = ArrayList<LensOption>()
            val seen = HashSet<String>()
            fun addOption(
                id: String,
                fallbackId: String?,
                chars: CameraCharacteristics,
                inherited: CameraCharacteristics?,
                forcedFocal: Float? = null,
                forcedFocal35: Float? = null,
            ) {
                if (!seen.add(id)) return
                val opt = buildLens(id, fallbackId, chars, inherited, mainFocal35, forcedFocal, forcedFocal35) ?: return
                if (opt.equivZoom < 0.25 || opt.equivZoom > 30.0) return
                out.add(opt)
            }

            // Map physical IDs to their logical parent (some OEMs list physical camera IDs as
            // top-level cameras too, and opening them directly can fail; keep the parent as a
            // fallback in that case).
            val logicalParents = HashMap<String, TopCamera>()
            for (t in topBack) {
                if (!t.logical) continue
                val pids = try {
                    t.chars.physicalCameraIds
                } catch (e: Exception) {
                    emptySet<String>()
                }
                for (pid in pids) {
                    if (pid != t.id) logicalParents.putIfAbsent(pid, t)
                }
            }

            // Top-level back cameras (logical cameras or standalone physical cameras).
            for (t in topBack) {
                val parent = logicalParents[t.id]
                addOption(t.id, parent?.id, t.chars, parent?.chars, t.focal, t.focal35)
            }

            // Physical back cameras exposed inside a logical multi-camera (Samsung, Pixel, etc.).
            // Some OEMs omit physical stream maps or sensor sizes from these characteristics; we
            // inherit the parent's map/active array for display and compute the focal ratio from
            // the physical focal length when the physical sensor size is missing.
            for (t in topBack) {
                if (!t.logical) continue
                val physicalIds = try {
                    t.chars.physicalCameraIds
                } catch (e: Exception) {
                    emptySet<String>()
                }
                for (pid in physicalIds) {
                    if (seen.contains(pid)) continue
                    val pchars = try {
                        manager.getCameraCharacteristics(pid)
                    } catch (e: Exception) {
                        continue
                    }
                    val facing = pchars.get(CameraCharacteristics.LENS_FACING)
                    if (facing != null && facing != CameraCharacteristics.LENS_FACING_BACK) continue
                    val pfocals = pchars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                        ?.filter { it > 0.1f }.orEmpty()
                    if (pfocals.isEmpty()) continue
                    val pFocal = chooseFocalFromList(pchars, pfocals)
                    val pSize = pchars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                    val pFocal35 = if (pSize != null && pSize.width > 0.1f) {
                        pFocal / pSize.width * 36f
                    } else if (t.focal > 0.1f) {
                        t.focal35 * (pFocal / t.focal)
                    } else {
                        t.focal35
                    }
                    // Every physical child of a back logical camera is a distinct back lens:
                    // keep ultra-wide (<1x), main and telephoto lenses. Duplicates of the main
                    // camera are merged later; tele lenses are kept even when the physical
                    // sensor-size metadata is missing (their focal ratio versus the parent
                    // still gives the right equivalent zoom).
                    addOption(pid, t.id, pchars, t.chars, pFocal, pFocal35)
                }
            }

            if (out.isEmpty()) return CameraEnumeration(emptyList(), "No usable back camera")

            // Prefer top-level cameras (guaranteed openable) over physical duplicates, then merge
            // lenses whose equivalent zoom is within 10% of an already accepted lens.
            val ordered = out.sortedWith(
                compareBy({ it.fallbackId != null }, { abs(it.equivZoom - 1.0) }, { it.equivZoom })
            )
            val kept = ArrayList<LensOption>()
            for (l in ordered) {
                if (kept.any { abs(it.equivZoom / l.equivZoom - 1.0) < 0.10 }) continue
                kept.add(l)
            }
            val sorted = kept.sortedBy { it.equivZoom }
            val labelled = sorted.map { lens ->
                val isTele = lens.equivZoom > 1.22
                val label = when {
                    abs(lens.equivZoom - 1.0) <= 0.15 -> "Main"
                    lens.equivZoom < 0.8 -> "Ultra-wide ${ZoomMath.displayZoom(lens.equivZoom)}"
                    isTele -> "Tele ${ZoomMath.displayZoom(lens.equivZoom)}"
                    else -> "Lens ${ZoomMath.displayZoom(lens.equivZoom)}"
                }
                lens.copy(label = label, isTele = isTele)
            }
            val withMain = if (labelled.none { it.label == "Main" }) {
                val idx = labelled.indices.minByOrNull { abs(labelled[it].equivZoom - 1.0) } ?: 0
                labelled.mapIndexed { i, l -> if (i == idx) l.copy(label = "Main", isTele = l.equivZoom > 1.22) else l }
            } else labelled
            CameraEnumeration(withMain, null, topBack.size)
        } catch (e: Exception) {
            CameraEnumeration(emptyList(), "Camera enumeration failed: ${e.message}")
        }
    }

    /** Picks the focal length describing the camera's native/default field of view. */
    private fun chooseBaseFocal(chars: CameraCharacteristics): Float {
        val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.filter { it > 0.1f }.orEmpty()
        if (focals.isEmpty()) return 4.3f
        return chooseFocalFromList(chars, focals)
    }

    private fun chooseFocalFromList(chars: CameraCharacteristics, focals: List<Float>): Float {
        if (focals.size == 1) return focals[0]
        val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        if (physical != null && physical.width > 0.1f) {
            return focals.minByOrNull { abs(it / physical.width * 36f - 26f) } ?: focals[0]
        }
        return focals.minOrNull() ?: focals[0]
    }

    private fun focalTo35(chars: CameraCharacteristics, focal: Float): Float {
        val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        return if (physical != null && physical.width > 0.1f) focal / physical.width * 36f else 26f
    }

    private fun buildLens(
        id: String,
        fallbackId: String?,
        chars: CameraCharacteristics,
        inherited: CameraCharacteristics?,
        mainFocal35: Float,
        forcedFocalMm: Float?,
        forcedFocal35: Float?,
    ): LensOption? {
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val ownMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val map = ownMap ?: inherited?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            ?: inherited?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val focal = forcedFocalMm
            ?: chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull { it > 0.1f } ?: 4.3f
        val focal35 = forcedFocal35 ?: focalTo35(chars, focal)

        val ownRawSizes = ownMap?.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
        val rawBest = ownRawSizes.maxByOrNull { it.width.toLong() * it.height } ?: Size(0, 0)
        val rawCap = ownMap != null && caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) &&
            rawBest.width > 0

        val ownYuv = map.getOutputSizes(ImageFormat.YUV_420_888)
            ?.filter { it.width % 2 == 0 && it.height % 2 == 0 }
            ?.sortedByDescending { it.width.toLong() * it.height }.orEmpty()
        val inheritedYuv = if (ownYuv.isEmpty()) {
            inherited?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.filter { it.width % 2 == 0 && it.height % 2 == 0 }
                ?.sortedByDescending { it.width.toLong() * it.height }.orEmpty()
        } else emptyList()
        val yuvSizes = if (ownYuv.isNotEmpty()) ownYuv else inheritedYuv
        if (yuvSizes.isEmpty() && !rawCap) return null

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?: inherited?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            ?: inherited?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val aeRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            ?: inherited?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val aeStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            ?: inherited?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            ?: Rational(1, 1)
        val aeMin = aeRange?.lower ?: 0
        val aeMax = aeRange?.upper ?: 0
        val stepFloat = if (aeStep.denominator != 0 && aeStep.numerator != 0) {
            aeStep.numerator.toFloat() / aeStep.denominator.toFloat()
        } else {
            0f
        }
        val hasAf = afModes?.any { it != CameraMetadata.CONTROL_AF_MODE_OFF } == true
        val hasOis = oisModes?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        val flash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val hw = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
            ?: inherited?.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
            ?: CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED
        val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
            ?: inherited?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
        val effectiveCaps = if (caps.isEmpty() && inherited != null) {
            inherited.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        } else caps
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION)
            ?: inherited?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        return LensOption(
            id = id,
            fallbackId = fallbackId,
            label = "Lens",
            isTele = false,
            equivZoom = (focal35 / mainFocal35).toDouble(),
            focalLengthMm = focal,
            focal35mm = focal35,
            activeLeft = active.left,
            activeTop = active.top,
            activeWidth = active.width(),
            activeHeight = active.height(),
            sensorOrientation = sensorOrientation,
            rawWidth = rawBest.width,
            rawHeight = rawBest.height,
            supportsRaw = rawCap,
            supportsBurst = effectiveCaps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE),
            supportsManualSensor = effectiveCaps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR),
            supportsManualPost = effectiveCaps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING),
            hasOis = hasOis,
            hasAf = hasAf,
            hasFlash = flash,
            hardwareLevel = hw,
            yuvSizes = yuvSizes,
            aeCompMin = aeMin,
            aeCompMax = aeMax,
            aeCompStep = if (stepFloat > 0f) stepFloat else 0.5f,
            minFocusDistance = minFocus,
        )
    }
}
