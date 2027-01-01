package com.pawar47.detailzoom.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Zoom range math shared by the UI and tests.
 *
 * A lens's native field of view is its optical zoom. Cropping the sensor by 2x linearly (4x area)
 * is the multi-frame super-resolution range where the reconstruction still has a useful pixel
 * budget (at least ~2.5 MP). Beyond that, cropping continues as digital/hybrid zoom up to
 * MAX_OVERALL_ZOOM (100x equivalent): the engine still fuses real samples and reconstructs 2x,
 * then fills the remaining output grid by guided interpolation, which the UI labels as digital
 * crop + upscale rather than claiming new optical detail.
 */
object ZoomMath {
    const val MIN_OUTPUT_PIXELS_FOR_SR = 2_500_000.0
    const val MAX_LINEAR_SR = 2.0
    const val MAX_OVERALL_ZOOM = 100.0
    private const val MIN_WITHIN_LENS = 1.35
    private const val MAX_WITHIN_LENS = 200.0
    private val OVERALL_CANDIDATES = listOf(1.0, 1.5, 2.0, 3.0, 4.0, 5.0, 7.0, 10.0, 15.0, 20.0, 30.0, 50.0, 70.0, 100.0)

    /** Within-lens zoom at which the 2x reconstruction still produces about 2.5 MP or more. */
    fun srWithinLens(inputPixels: Long): Double {
        val pixels = max(1L, inputPixels).toDouble()
        val limit = MAX_LINEAR_SR * sqrt(pixels / MIN_OUTPUT_PIXELS_FOR_SR)
        return max(MIN_WITHIN_LENS, min(6.0, limit))
    }

    /** Maximum within-lens zoom: enough for MAX_OVERALL_ZOOM equivalent on this lens. */
    fun maxWithinLens(lensEquiv: Double, inputPixels: Long): Double {
        val equiv = max(0.1, lensEquiv)
        val forTotal = MAX_OVERALL_ZOOM / equiv
        return max(1.0, min(MAX_WITHIN_LENS, max(srWithinLens(inputPixels), forTotal)))
    }

    fun maxOverallZoom(lensEquiv: Double, inputPixels: Long): Double {
        val equiv = max(0.1, lensEquiv)
        return min(MAX_OVERALL_ZOOM, equiv * maxWithinLens(equiv, inputPixels))
    }

    /** Within-lens zoom stops (1.0 = native field of view of this lens). */
    fun withinLensStops(lensEquiv: Double, inputPixels: Long): List<Double> {
        val equiv = max(0.1, lensEquiv)
        val maxWithin = maxWithinLens(equiv, inputPixels)
        val stops = ArrayList<Double>()
        stops.add(1.0)
        for (total in OVERALL_CANDIDATES) {
            val within = total / equiv
            if (within > 1.04 && within < maxWithin - 0.02) stops.add(within)
        }
        if (maxWithin > 1.05) stops.add(maxWithin)
        return stops.map { Math.round(it * 10000.0) / 10000.0 }.distinct().sorted()
    }

    fun overallZoom(lensEquiv: Double, withinLens: Double): Double = lensEquiv * withinLens

    /**
     * Crop rectangle in sensor active-array coordinates for preview zoom.
     * biasX/biasY move the crop centre toward the framing subject in [-0.5, 0.5] of the slack.
     */
    fun cropRect(
        activeLeft: Int,
        activeTop: Int,
        activeWidth: Int,
        activeHeight: Int,
        zoomWithinLens: Double,
        biasX: Double,
        biasY: Double,
    ): IntArray {
        val z = max(1.0, zoomWithinLens)
        val minCrop = 16
        var cropW = max(1, (activeWidth / z).toInt()).coerceAtMost(max(1, activeWidth))
        var cropH = max(1, (activeHeight / z).toInt()).coerceAtMost(max(1, activeHeight))
        // At extreme zoom keep a 16 px minimum crop while preserving the sensor aspect ratio.
        if (cropH < minCrop && activeHeight >= minCrop) {
            cropH = minCrop
            cropW = Math.round(cropH.toDouble() * activeWidth / activeHeight).toInt().coerceIn(1, activeWidth)
        }
        if (cropW < minCrop && activeWidth >= minCrop) {
            cropW = minCrop
            cropH = Math.round(cropW.toDouble() * activeHeight / activeWidth).toInt().coerceIn(1, activeHeight)
        }
        val slackX = activeWidth - cropW
        val slackY = activeHeight - cropH
        val bx = biasX.coerceIn(-0.5, 0.5)
        val by = biasY.coerceIn(-0.5, 0.5)
        val left = activeLeft + (slackX * (0.5 + bx)).toInt().coerceIn(0, slackX)
        val top = activeTop + (slackY * (0.5 + by)).toInt().coerceIn(0, slackY)
        return intArrayOf(left, top, cropW, cropH)
    }

    fun displayZoom(value: Double): String {
        val rounded = if (value >= 9.95) Math.round(value).toDouble() else Math.round(value * 10.0) / 10.0
        return if (abs(rounded - Math.round(rounded)) < 0.05) {
            "${Math.round(rounded)}×"
        } else {
            String.format(java.util.Locale.US, "%.1f×", rounded)
        }
    }

    /**
     * Truthful zoom-type label for the current lens and within-lens zoom.
     * srWithinLimit is srWithinLens(capturePixels) of the opened camera.
     */
    fun zoomTypeLabel(lensEquiv: Double, withinLens: Double, isTeleLens: Boolean, srWithinLimit: Double = 4.0): String {
        return when {
            withinLens <= 1.06 && isTeleLens -> "Optical tele"
            withinLens <= 1.06 && lensEquiv < 0.8 -> "Optical ultra-wide"
            withinLens <= 1.06 -> "Optical main"
            withinLens <= srWithinLimit + 0.001 -> "Sensor crop + multi-frame SR"
            else -> "Digital crop + multi-frame SR (upscaled)"
        }
    }
}
