package com.pawar47.detailzoom.camera

import android.app.ActivityManager
import android.content.Context
import android.os.Build

enum class DeviceTier { LOW, MID, HIGH }

data class ProcessingProfile(
    val tier: DeviceTier,
    val label: String,
    val rawBurstFrames: Int,
    val yuvBurstFrames: Int,
    val maxOutputPixels: Int,
    val maxInputPixels: Int,
    val defaultAiEnabled: Boolean,
    val defaultAiAlpha: Float,
    val gpuAvailable: Boolean,
    val ramMb: Long,
    val cores: Int,
    val lowRamDevice: Boolean,
)

object DeviceProfileFactory {
    /** Pure classification used by unit tests. Thresholds are capability based, never device-name based. */
    fun tierFor(totalRamMb: Long, cores: Int, lowRamDevice: Boolean): DeviceTier {
        if (lowRamDevice || totalRamMb < 3_800L || cores <= 4) return DeviceTier.LOW
        if (totalRamMb < 7_000L || cores <= 6) return DeviceTier.MID
        return DeviceTier.HIGH
    }

    fun detect(context: Context, nativeInfo: String): ProcessingProfile {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val ramMb = mi.totalMem / (1024L * 1024L)
        val cores = Runtime.getRuntime().availableProcessors()
        val lowRam = am.isLowRamDevice
        val tier = tierFor(ramMb, cores, lowRam)
        val gpus = Regex("gpus=(\\d+)").find(nativeInfo)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val gpu = gpus > 0
        return when (tier) {
            DeviceTier.HIGH -> ProcessingProfile(
                tier = tier,
                label = "High capability",
                rawBurstFrames = 10,
                yuvBurstFrames = 8,
                maxOutputPixels = 12_000_000,
                maxInputPixels = 12_000_000,
                defaultAiEnabled = true,
                defaultAiAlpha = 0.35f,
                gpuAvailable = gpu,
                ramMb = ramMb,
                cores = cores,
                lowRamDevice = lowRam,
            )
            DeviceTier.MID -> ProcessingProfile(
                tier = tier,
                label = "Balanced",
                rawBurstFrames = 7,
                yuvBurstFrames = 6,
                maxOutputPixels = 8_000_000,
                maxInputPixels = 10_000_000,
                defaultAiEnabled = gpu,
                defaultAiAlpha = 0.35f,
                gpuAvailable = gpu,
                ramMb = ramMb,
                cores = cores,
                lowRamDevice = lowRam,
            )
            DeviceTier.LOW -> ProcessingProfile(
                tier = tier,
                label = "Memory saver",
                rawBurstFrames = 5,
                yuvBurstFrames = 4,
                maxOutputPixels = 6_000_000,
                maxInputPixels = 6_000_000,
                defaultAiEnabled = false,
                defaultAiAlpha = 0.35f,
                gpuAvailable = gpu,
                ramMb = ramMb,
                cores = cores,
                lowRamDevice = lowRam,
            )
        }
    }

    fun sdkSummary(): String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
}
