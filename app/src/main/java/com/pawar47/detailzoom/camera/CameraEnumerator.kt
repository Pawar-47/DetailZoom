package com.pawar47.detailzoom.camera

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.StreamConfigurationMap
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

    fun enumerate(): CameraEnumeration {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return CameraEnumeration(emptyList(), "CameraManager unavailable")
        return try {
            val ids = manager.cameraIdList
            data class Top(val id: String, val chars: CameraCharacteristics, val focal35: Float, val logical: Boolean)

            val topBack = ArrayList<Top>()
            for (id in ids) {
                val chars = try {
                    manager.getCameraCharacteristics(id)
                } catch (e: Exception) {
                    continue
                }
                if (chars.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
                val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 4.3f
                val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val focal35 = if (physical != null && physical.width > 0.1f) {
                    focal / physical.width * 36f
                } else {
                    26f
                }
                val logical = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true
                topBack.add(Top(id, chars, focal35, logical))
            }
            if (topBack.isEmpty()) return CameraEnumeration(emptyList(), "No back camera found")

            // Main reference 35mm-equivalent: prefer a top-level camera near 26mm (the wide/main camera).
            val normal = topBack.filter { it.focal35 in 18f..42f }
            val mainFocal35 = (normal.minByOrNull { abs(it.focal35 - 26f) } ?: topBack.minByOrNull { it.focal35 })!!.focal35

            val out = ArrayList<LensOption>()
            val seen = HashSet<String>()
            fun addOption(id: String, fallbackId: String?, chars: CameraCharacteristics, isLogical: Boolean) {
                if (!seen.add(id)) return
                val opt = buildLens(id, fallbackId, chars, mainFocal35) ?: return
                if (opt.equivZoom < 0.78) return // exclude ultra-wide from the zoom camera choices
                out.add(opt)
            }

            // Top-level cameras (logical camera ids or standalone cameras).
            for (t in topBack) {
                addOption(t.id, null, t.chars, t.logical)
            }

            // Physical telephoto cameras exposed inside a logical camera.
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
                    val focal = pchars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: continue
                    val physical = pchars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                    val focal35 = if (physical != null && physical.width > 0.1f) focal / physical.width * 36f else t.focal35
                    if (focal35 > t.focal35 * 1.25f) {
                        addOption(pid, t.id, pchars, false)
                    }
                }
            }

            // Ensure main camera appears first, then increasing equivalent focal length.
            val sorted = out.sortedWith(compareBy({ abs(it.equivZoom - 1.0) > 0.15 }, { it.equivZoom }))
            val main = sorted.firstOrNull { it.equivZoom in 0.72..1.35 } ?: sorted.firstOrNull()
            val finalLenses = ArrayList<LensOption>()
            if (main != null) finalLenses.add(main)
            for (l in sorted) {
                if (l.id == main?.id) continue
                if (l.equivZoom > (main?.equivZoom ?: 1.0) * 1.22) finalLenses.add(l)
            }
            if (finalLenses.isEmpty()) return CameraEnumeration(emptyList(), "No usable back camera")
            val labelled = finalLenses.mapIndexed { index, lens ->
                val isTele = lens.equivZoom > 1.22
                val label = when {
                    index == 0 -> "Main"
                    isTele -> "Tele ${ZoomMath.displayZoom(lens.equivZoom)}"
                    else -> "Lens ${ZoomMath.displayZoom(lens.equivZoom)}"
                }
                lens.copy(label = label, isTele = isTele)
            }
            CameraEnumeration(labelled, null, topBack.size)
        } catch (e: Exception) {
            CameraEnumeration(emptyList(), "Camera enumeration failed: ${e.message}")
        }
    }

    private fun buildLens(id: String, fallbackId: String?, chars: CameraCharacteristics, mainFocal35: Float): LensOption? {
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 4.3f
        val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val focal35 = if (physical != null && physical.width > 0.1f) focal / physical.width * 36f else 26f

        val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
        val rawBest = rawSizes.maxByOrNull { it.width.toLong() * it.height } ?: Size(0, 0)
        val rawCap = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) && rawBest.width > 0

        val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888)?.filter { it.width % 2 == 0 && it.height % 2 == 0 }
            ?.sortedByDescending { it.width.toLong() * it.height }.orEmpty()
        if (yuvSizes.isEmpty() && !rawCap) return null

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val aeRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val aeStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP) ?: Rational(1, 1)
        val aeMin = aeRange?.lower ?: 0
        val aeMax = aeRange?.upper ?: 0
        val stepFloat = if (aeStep.denominator != 0 && aeStep.numerator != 0) {
            aeStep.numerator.toFloat() / aeStep.denominator.toFloat()
        } else {
            0f
        }
        val cfaValue = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ?: CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
        val hasAf = afModes?.any { it != CameraMetadata.CONTROL_AF_MODE_OFF } == true
        val hasOis = oisModes?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        val flash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val hw = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
            ?: CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED
        val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)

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
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            rawWidth = rawBest.width,
            rawHeight = rawBest.height,
            supportsRaw = rawCap,
            supportsBurst = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE),
            supportsManualSensor = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR),
            supportsManualPost = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING),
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
