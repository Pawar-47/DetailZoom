package com.pawar47.detailzoom.camera

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Small luminance frame (0..1) derived from a preview snapshot. */
class GrayFrame(val w: Int, val h: Int, val data: FloatArray) {
    fun downsampleTo(maxDim: Int): GrayFrame {
        val scale = max(w, h).toFloat() / maxDim
        if (scale <= 1f) return this
        val nw = max(8, (w / scale).roundToInt())
        val nh = max(8, (h / scale).roundToInt())
        val out = FloatArray(nw * nh)
        for (y in 0 until nh) {
            val sy0 = (y * h / nh).coerceIn(0, h - 1)
            val sy1 = ((y + 1) * h / nh).coerceIn(sy0 + 1, h)
            for (x in 0 until nw) {
                val sx0 = (x * w / nw).coerceIn(0, w - 1)
                val sx1 = ((x + 1) * w / nw).coerceIn(sx0 + 1, w)
                var sum = 0f
                var n = 0
                for (yy in sy0 until sy1) {
                    for (xx in sx0 until sx1) {
                        sum += data[yy * w + xx]
                        n++
                    }
                }
                out[y * nw + x] = if (n > 0) sum / n else 0f
            }
        }
        return GrayFrame(nw, nh, out)
    }

    fun sampleBilinear(nx: Float, ny: Float): Float {
        val x = (nx * (w - 1)).coerceIn(0f, (w - 1).toFloat())
        val y = (ny * (h - 1)).coerceIn(0f, (h - 1).toFloat())
        val x0 = x.toInt()
        val y0 = y.toInt()
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val fx = x - x0
        val fy = y - y0
        val top = data[y0 * w + x0] * (1 - fx) + data[y0 * w + x1] * fx
        val bot = data[y1 * w + x0] * (1 - fx) + data[y1 * w + x1] * fx
        return top * (1 - fy) + bot * fy
    }
}

data class MoonDetection(
    val detected: Boolean = false,
    val confidence: Float = 0f,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val areaFraction: Float = 0f,
    val reason: String = "",
)

/** Heuristic bright-round-object-in-dark-field detector for Moon mode hints. Manual mode always works. */
object MoonDetector {
    fun detect(frame: GrayFrame): MoonDetection {
        val f = frame.downsampleTo(80)
        val w = f.w
        val h = f.h
        val data = f.data
        if (w < 12 || h < 12) return MoonDetection(reason = "small frame")
        var peak = 0f
        var peakIdx = 0
        for (i in data.indices) {
            if (data[i] > peak) {
                peak = data[i]
                peakIdx = i
            }
        }
        if (peak < 0.70f) return MoonDetection(reason = "no bright source")
        val threshold = max(0.58f, peak * 0.72f)
        val visited = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val start = peakIdx
        var qh = 0
        var qt = 0
        queue[qt++] = start
        visited[start] = true
        var area = 0
        var minX = w
        var maxX = 0
        var minY = h
        var maxY = 0
        var sumX = 0.0
        var sumY = 0.0
        while (qh < qt) {
            val idx = queue[qh++]
            val x = idx % w
            val y = idx / w
            area++
            minX = min(minX, x); maxX = max(maxX, x)
            minY = min(minY, y); maxY = max(maxY, y)
            sumX += x; sumY += y
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val ni = ny * w + nx
                    if (!visited[ni] && data[ni] >= threshold) {
                        visited[ni] = true
                        queue[qt++] = ni
                    }
                }
            }
        }
        val areaFraction = area.toFloat() / (w * h)
        if (areaFraction > 0.35f) return MoonDetection(reason = "bright region too large")
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        val fill = area.toFloat() / (bw * bh).toFloat()
        val radiusEq = (bw + bh) / 4f
        val roundness = area.toFloat() / (Math.PI.toFloat() * radiusEq * radiusEq + 1e-4f)
        var outsideSum = 0f
        var outsideN = 0
        for (i in data.indices) {
            if (!visited[i]) {
                outsideSum += data[i]
                outsideN++
            }
        }
        val outsideMean = if (outsideN > 0) outsideSum / outsideN else 1f
        val cx = (sumX / area / w).toFloat()
        val cy = (sumY / area / h).toFloat()
        val contrast = peak - outsideMean
        val detected = areaFraction in 0.002f..0.25f && fill > 0.48f && roundness in 0.62f..1.42f &&
            contrast > 0.22f && outsideMean < 0.55f
        if (!detected) {
            return MoonDetection(false, 0f, cx, cy, areaFraction, "shape/contrast check failed")
        }
        val conf = (0.45f * ((contrast - 0.22f) / 0.5f).coerceIn(0f, 1f) +
            0.30f * (1f - abs(roundness - 1f)).coerceIn(0f, 1f) +
            0.25f * (fill.coerceIn(0f, 1f))).coerceIn(0f, 1f)
        return MoonDetection(true, conf, cx, cy, areaFraction, "bright round source")
    }
}

data class TrackResult(val found: Boolean, val x: Float, val y: Float, val score: Float)

/** Normalized cross-correlation tracker on small preview snapshots; used for subject-centred framing. */
class SubjectTracker {
    private var active = false
    private var template: FloatArray? = null
    private var templateSize = 17
    private var lastX = 0.5f
    private var lastY = 0.5f
    private var lostCount = 0
    private var frameW = 0
    private var frameH = 0

    val isActive: Boolean get() = active

    fun clear() {
        active = false
        template = null
        lostCount = 0
    }

    fun setTarget(frame: GrayFrame, nx: Float, ny: Float): Boolean {
        val f = frame.downsampleTo(160)
        val size = 17
        if (f.w < size + 4 || f.h < size + 4) return false
        val cx = (nx.coerceIn(0f, 1f) * (f.w - 1)).roundToInt()
        val cy = (ny.coerceIn(0f, 1f) * (f.h - 1)).roundToInt()
        val x0 = (cx - size / 2).coerceIn(0, f.w - size)
        val y0 = (cy - size / 2).coerceIn(0, f.h - size)
        val patch = FloatArray(size * size)
        var mean = 0f
        for (j in 0 until size) for (i in 0 until size) {
            val v = f.data[(y0 + j) * f.w + (x0 + i)]
            patch[j * size + i] = v
            mean += v
        }
        mean /= patch.size
        var energy = 0f
        for (i in patch.indices) {
            patch[i] -= mean
            energy += patch[i] * patch[i]
        }
        if (energy < 1e-4f) return false
        template = patch
        templateSize = size
        active = true
        lostCount = 0
        lastX = ((x0 + size / 2f) / f.w)
        lastY = ((y0 + size / 2f) / f.h)
        frameW = f.w
        frameH = f.h
        return true
    }

    fun update(frame: GrayFrame): TrackResult {
        val tpl = template
        if (!active || tpl == null) return TrackResult(false, lastX, lastY, 0f)
        val f = frame.downsampleTo(160)
        val size = templateSize
        val baseCx = (lastX * (f.w - 1)).roundToInt()
        val baseCy = (lastY * (f.h - 1)).roundToInt()
        val radius = max(8, (min(f.w, f.h) * 0.16f).roundToInt())
        val xMin = max(0, baseCx - radius - size / 2)
        val xMax = min(f.w - size, baseCx + radius - size / 2)
        val yMin = max(0, baseCy - radius - size / 2)
        val yMax = min(f.h - size, baseCy + radius - size / 2)
        if (xMax < xMin || yMax < yMin) return TrackResult(false, lastX, lastY, 0f)
        var bestScore = -2f
        var bestX = xMin
        var bestY = yMin
        for (y in yMin..yMax step 1) {
            for (x in xMin..xMax step 1) {
                var mean = 0f
                for (j in 0 until size) {
                    val row = (y + j) * f.w + x
                    for (i in 0 until size) mean += f.data[row + i]
                }
                mean /= (size * size)
                var dot = 0f
                var energy = 0f
                for (j in 0 until size) {
                    val row = (y + j) * f.w + x
                    for (i in 0 until size) {
                        val v = f.data[row + i] - mean
                        dot += v * tpl[j * size + i]
                        energy += v * v
                    }
                }
                val score = dot / (sqrt(energy) + 1e-5f)
                if (score > bestScore) {
                    bestScore = score
                    bestX = x
                    bestY = y
                }
            }
        }
        if (bestScore > 0.55f) {
            lostCount = 0
            lastX = (bestX + size / 2f) / f.w
            lastY = (bestY + size / 2f) / f.h
            return TrackResult(true, lastX, lastY, bestScore)
        }
        lostCount++
        if (lostCount >= 3) {
            clear()
        }
        return TrackResult(false, lastX, lastY, max(0f, bestScore))
    }
}

/** Downsample a snapshot's luminance for analysis without retaining large bitmaps. */
fun GrayFrame.Companion.fromLuma(w: Int, h: Int, luma: FloatArray): GrayFrame = GrayFrame(w, h, luma)

fun distanceNormalized(x0: Float, y0: Float, x1: Float, y1: Float): Float = hypot(x1 - x0, y1 - y0)
