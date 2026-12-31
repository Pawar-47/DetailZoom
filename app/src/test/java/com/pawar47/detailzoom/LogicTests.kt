package com.pawar47.detailzoom

import com.pawar47.detailzoom.camera.DeviceProfileFactory
import com.pawar47.detailzoom.camera.DeviceTier
import com.pawar47.detailzoom.camera.GrayFrame
import com.pawar47.detailzoom.camera.MoonDetector
import com.pawar47.detailzoom.camera.SubjectTracker
import com.pawar47.detailzoom.camera.ZoomMath
import com.pawar47.detailzoom.camera.cfaColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class LogicTests {
    @Test
    fun zoomMathHonestRangeFor12MP() {
        val pixels = 12_000_000L
        val maxWithin = ZoomMath.maxWithinLens(pixels)
        assertTrue(maxWithin > 4.0 && maxWithin < 5.0)
        val stops = ZoomMath.withinLensStops(1.0, pixels)
        assertEquals(1.0, stops.first(), 1e-6)
        assertEquals(maxWithin, stops.last(), 1e-6)
        for (i in 1 until stops.size) assertTrue(stops[i] > stops[i - 1])
        val teleOverall = ZoomMath.maxOverallZoom(3.0, pixels)
        assertTrue(teleOverall <= 12.0 + 1e-6)
        assertTrue(teleOverall >= 11.0)
        assertEquals(6.0, ZoomMath.overallZoom(3.0, 2.0), 1e-9)
    }

    @Test
    fun zoomMathLowerPixelsGiveSmallerRange() {
        assertTrue(ZoomMath.maxWithinLens(6_000_000L) < ZoomMath.maxWithinLens(12_000_000L))
        assertTrue(ZoomMath.maxWithinLens(2_000_000L) >= 1.35)
    }

    @Test
    fun cropRectCenteredAndBiasedWithinBounds() {
        val a = ZoomMath.cropRect(10, 20, 4000, 3000, 2.0, 0.0, 0.0)
        assertEquals(1010, a[0])
        assertEquals(770, a[1])
        assertEquals(2000, a[2])
        assertEquals(1500, a[3])
        val b = ZoomMath.cropRect(10, 20, 4000, 3000, 2.0, -0.5, 0.5)
        assertEquals(10, b[0])
        assertEquals(1520, b[1])
        assertEquals(2000, b[2])
        assertEquals(1500, b[3])
        val b2 = ZoomMath.cropRect(10, 20, 4000, 3000, 2.0, 0.5, -0.5)
        assertEquals(2010, b2[0])
        assertEquals(20, b2[1])
        val c = ZoomMath.cropRect(0, 0, 4000, 3000, 1.0, 0.9, -0.9)
        assertEquals(0, c[0]); assertEquals(0, c[1]); assertEquals(4000, c[2]); assertEquals(3000, c[3])
    }

    @Test
    fun zoomTypeLabels() {
        assertEquals("Optical tele", ZoomMath.zoomTypeLabel(3.0, 1.0, true))
        assertEquals("Optical main", ZoomMath.zoomTypeLabel(1.0, 1.0, false))
        assertTrue(ZoomMath.zoomTypeLabel(1.0, 2.0, false).contains("SR"))
    }

    @Test
    fun deviceTierClassificationIsCapabilityBased() {
        assertEquals(DeviceTier.LOW, DeviceProfileFactory.tierFor(3000, 8, false))
        assertEquals(DeviceTier.LOW, DeviceProfileFactory.tierFor(8000, 8, true))
        assertEquals(DeviceTier.LOW, DeviceProfileFactory.tierFor(8000, 4, false))
        assertEquals(DeviceTier.MID, DeviceProfileFactory.tierFor(6000, 8, false))
        assertEquals(DeviceTier.MID, DeviceProfileFactory.tierFor(8000, 6, false))
        assertEquals(DeviceTier.HIGH, DeviceProfileFactory.tierFor(8000, 8, false))
    }

    @Test
    fun cfaPatternMapping() {
        // RGGB: R at (0,0), G at (1,0) and (0,1), B at (1,1)
        assertEquals(0, cfaColor(0, 0, 0))
        assertEquals(1, cfaColor(0, 1, 0))
        assertEquals(1, cfaColor(0, 0, 1))
        assertEquals(2, cfaColor(0, 1, 1))
        // BGGR: B at (0,0), R at (1,1)
        assertEquals(2, cfaColor(3, 0, 0))
        assertEquals(0, cfaColor(3, 1, 1))
    }

    @Test
    fun moonDetectorFindsSyntheticDiskInDarkSky() {
        val w = 80; val h = 60
        val data = FloatArray(w * h) { 0.02f }
        for (y in 0 until h) for (x in 0 until w) {
            val dx = (x - 43) / 9.0
            val dy = (y - 27) / 9.0
            if (dx * dx + dy * dy <= 1.0) data[y * w + x] = 0.94f
        }
        val det = MoonDetector.detect(GrayFrame(w, h, data))
        assertTrue("expected detection: ${det.reason}", det.detected)
        assertTrue(det.confidence > 0.5f)
        assertEquals(43f / w, det.centerX, 0.03f)
        assertEquals(27f / h, det.centerY, 0.03f)
    }

    @Test
    fun moonDetectorRejectsUniformAndHugeBrightRegions() {
        val flat = FloatArray(80 * 60) { 0.85f }
        assertFalse(MoonDetector.detect(GrayFrame(80, 60, flat)).detected)
        val dark = FloatArray(80 * 60) { 0.03f }
        assertFalse(MoonDetector.detect(GrayFrame(80, 60, dark)).detected)
        val half = FloatArray(80 * 60) { i ->
            val x = i % 80; val y = i / 80
            if (x in 0..50 && y in 0..40) 0.95f else 0.03f
        }
        assertFalse(MoonDetector.detect(GrayFrame(80, 60, half)).detected)
    }

    @Test
    fun subjectTrackerFollowsShiftedPattern() {
        val w = 120; val h = 90
        fun pattern(x: Int, y: Int): Float =
            0.5f + 0.25f * sin(x * 0.62f) * cos(y * 0.53f) + 0.15f * sin((x + y) * 0.37f)
        val base = FloatArray(w * h) { i -> pattern(i % w, i / w) }
        val tracker = SubjectTracker()
        assertTrue(tracker.setTarget(GrayFrame(w, h, base), 0.5f, 0.5f))
        val shift = 6
        val shifted = FloatArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x >= shift) pattern(x - shift, y) else 0.5f
        }
        val res = tracker.update(GrayFrame(w, h, shifted))
        assertTrue("tracker did not find shifted pattern (score ${res.score})", res.found)
        assertTrue(res.score > 0.7f)
        assertTrue("tracked x did not move with pattern: ${res.x}", res.x > 0.53f)
        assertTrue(abs(res.y - 0.5f) < 0.08f)
    }
}
