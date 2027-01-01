package com.pawar47.detailzoom.capture

import com.pawar47.detailzoom.camera.BurstResult
import com.pawar47.detailzoom.camera.ZoomMath
import java.io.File
import java.util.Locale

object BurstJobWriter {
    fun write(
        dir: File,
        burst: BurstResult,
        zoomWithinLens: Double,
        biasX: Double,
        biasY: Double,
        maxOutputPixels: Int,
        mode: String,
        aiEnabled: Boolean,
        aiAlpha: Float,
        aiParam: File?,
        aiBin: File?,
        maxFrames: Int,
        rotationDeg: Int,
    ): File {
        val crop = ZoomMath.cropRect(0, 0, burst.fullWidth, burst.fullHeight, zoomWithinLens, biasX, biasY)
        val lines = ArrayList<String>()
        lines.add("version=1")
        lines.add("format=${burst.format}")
        lines.add("frame.count=${burst.frames.size}")
        for ((i, f) in burst.frames.withIndex()) {
            val b = "frame.$i."
            lines.add("${b}file=${f.file.name}")
            lines.add("${b}width=${f.width}")
            lines.add("${b}height=${f.height}")
            lines.add("${b}timestamp=${f.timestampNs}")
            lines.add("${b}exposureNs=${fmt(f.exposureNs)}")
            lines.add("${b}iso=${fmt(f.iso)}")
            lines.add("${b}focusDistance=${fmt(f.focusDistance)}")
            if (burst.format == "raw") {
                lines.add("${b}black=${f.black.joinToString(",") { fmt(it) }}")
                lines.add("${b}white=${fmt(f.white)}")
                lines.add("${b}cfa=${f.cfa}")
                lines.add("${b}wb=${f.wb.joinToString(",") { fmt(it) }}")
                lines.add("${b}ccm=${f.ccm.joinToString(",") { fmt(it) }}")
            }
        }
        lines.add("crop.x=${crop[0]}")
        lines.add("crop.y=${crop[1]}")
        lines.add("crop.width=${crop[2]}")
        lines.add("crop.height=${crop[3]}")
        // The engine reconstructs on an output grid that fills the profile's pixel cap at any
        // zoom: the 2x super-resolution core is kept, and beyond 2x the remaining grid is filled
        // by guided interpolation. Fixing output scale to 2.0 used to shrink photos to ~2 MP at
        // high zoom.
        lines.add("desiredScale=256.0")
        lines.add("maxOutputPixels=$maxOutputPixels")
        lines.add("output.rotationDeg=$rotationDeg")
        lines.add("mode=$mode")
        val useAi = aiEnabled && aiParam != null && aiBin != null
        lines.add("ai.enabled=${if (useAi) 1 else 0}")
        lines.add("ai.alpha=${fmt(aiAlpha.toDouble())}")
        if (useAi) {
            lines.add("ai.param=${aiParam!!.absolutePath}")
            lines.add("ai.bin=${aiBin!!.absolutePath}")
        }
        lines.add("maxFrames=$maxFrames")
        val job = File(dir, "job.txt")
        job.writeText(lines.joinToString("\n") + "\n")
        return job
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.8g", v)
}
