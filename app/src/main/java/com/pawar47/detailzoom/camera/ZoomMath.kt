package com.pawar47.detailzoom.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Zoom range math shared by the UI and tests.
 *
 * The output grid is grown up to 2x linearly from real samples. To keep the reconstructed image
 * useful (at least ~2.5 MP) we limit crop zoom per lens: maxWithinLens = 2 * sqrt(inputPixels / 2.5 MP).
 * Overall zoom is additionally capped at 12x equivalent. No 20x/50x/100x marketing range.
 */
object ZoomMath {
    const val MIN_OUTPUT_PIXELS_FOR_SR = 2_500_000.0
    const val MAX_LINEAR_SR = 2.0
    const val MAX_OVERALL_ZOOM = 12.0
    private const val MIN_WITHIN_LENS = 1.35

    fun maxWithinLens(inputPixels: Long): Double {
        val pixels = max(1L, inputPixels).toDouble()
        val limit = MAX_LINEAR_SR * sqrt(pixels / MIN_OUTPUT_PIXELS_FOR_SR)
        return max(MIN_WITHIN_LENS, min(6.0, limit))
    }

    fun maxOverallZoom(lensEquiv: Double, inputPixels: Long): Double {
        val within = min(maxWithinLens(inputPixels), MAX_OVERALL_ZOOM / max(1.0, lensEquiv))
        return max(lensEquiv, lensEquiv * max(MIN_WITHIN_LENS * 0.75, within))
    }

    /** Relative zoom stops (within the selected lens). */
    fun withinLensStops(lensEquiv: Double, inputPixels: Long): List<Double> {
        val maxWithin = min(maxWithinLens(inputPixels), max(1.0, MAX_OVERALL_ZOOM / max(1.0, lensEquiv)))
        val candidates = listOf(1.0, 1.5, 2.0, 3.0, 4.0, 5.0, 6.0)
        val stops = ArrayList<Double>()
        stops.add(1.0)
        for (c in candidates.drop(1)) {
            if (c <= maxWithin * 0.93) stops.add(c)
        }
        if (stops.none { abs(it - maxWithin) < 0.05 }) stops.add(maxWithin)
        return stops.distinct().sorted()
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
        val cropW = max(16, (activeWidth / z).toInt())
        val cropH = max(16, (activeHeight / z).toInt())
        val slackX = activeWidth - cropW
        val slackY = activeHeight - cropH
        val bx = biasX.coerceIn(-0.5, 0.5)
        val by = biasY.coerceIn(-0.5, 0.5)
        val left = activeLeft + (slackX * (0.5 + bx)).toInt().coerceIn(0, slackX)
        val top = activeTop + (slackY * (0.5 + by)).toInt().coerceIn(0, slackY)
        return intArrayOf(left, top, cropW, cropH)
    }

    fun displayZoom(value: Double): String {
        val rounded = if (value >= 9.95) value else Math.round(value * 10.0) / 10.0
        return if (abs(rounded - Math.round(rounded)) < 0.05) {
            "${Math.round(rounded)}×"
        } else {
            String.format(java.util.Locale.US, "%.1f×", rounded)
        }
    }

    /** Set of zoom-type labels that are truthful for a given lens/zoom. */
    fun zoomTypeLabel(lensEquiv: Double, withinLens: Double, isTeleLens: Boolean): String {
        return when {
            withinLens <= 1.06 && isTeleLens -> "Optical tele"
            withinLens <= 1.06 -> "Optical main"
            else -> "Sensor crop + multi-frame SR"
        }
    }
}
