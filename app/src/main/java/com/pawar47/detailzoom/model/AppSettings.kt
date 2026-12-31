package com.pawar47.detailzoom.model

import android.content.Context
import android.content.SharedPreferences
import com.pawar47.detailzoom.camera.FormatPreference
import com.pawar47.detailzoom.camera.ProcessingProfile

enum class CaptureMode(val key: String, val title: String) {
    SUPER_RES("super", "Super Res"),
    MOON("moon", "Moon"),
    LOW_LIGHT("lowlight", "Low light"),
    TRIPOD("tripod", "Tripod"),
}

enum class CompareVariant(val title: String) {
    FINAL("Final"),
    RECON("Multi-frame"),
    ORIGINAL("Original"),
}

data class AppSettings(
    val formatPreference: FormatPreference = FormatPreference.AUTO,
    val burstFrames: Int = 0, // 0 = automatic by profile/mode
    val aiEnabled: Boolean = false,
    val aiAlpha: Float = 0.35f,
    val steadyWait: Boolean = true,
    val overviewMap: Boolean = true,
    val grid: Boolean = false,
    val autoMoonSettings: Boolean = true,
    val subjectTracking: Boolean = true,
    val evCompIndex: Int = 0, // user base EV index; mode bias is added at capture time
)

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("detailzoom_settings", Context.MODE_PRIVATE)

    fun load(profile: ProcessingProfile, aeMin: Int, aeMax: Int): AppSettings {
        val format = when (prefs.getString("format", "auto")) {
            "raw" -> FormatPreference.RAW_ONLY
            "yuv" -> FormatPreference.YUV_ONLY
            else -> FormatPreference.AUTO
        }
        val aiEnabled = if (prefs.contains("ai_enabled")) prefs.getBoolean("ai_enabled", false) else profile.defaultAiEnabled
        return AppSettings(
            formatPreference = format,
            burstFrames = prefs.getInt("burst_frames", 0).coerceIn(0, 12),
            aiEnabled = aiEnabled,
            aiAlpha = prefs.getFloat("ai_alpha", profile.defaultAiAlpha).coerceIn(0.15f, 0.5f),
            steadyWait = prefs.getBoolean("steady_wait", true),
            overviewMap = prefs.getBoolean("overview_map", true),
            grid = prefs.getBoolean("grid", false),
            autoMoonSettings = prefs.getBoolean("auto_moon", true),
            subjectTracking = prefs.getBoolean("subject_tracking", true),
            evCompIndex = prefs.getInt("ev_index", 0).coerceIn(aeMin, aeMax),
        )
    }

    fun save(settings: AppSettings) {
        val format = when (settings.formatPreference) {
            FormatPreference.AUTO -> "auto"
            FormatPreference.RAW_ONLY -> "raw"
            FormatPreference.YUV_ONLY -> "yuv"
        }
        prefs.edit()
            .putString("format", format)
            .putInt("burst_frames", settings.burstFrames)
            .putBoolean("ai_enabled", settings.aiEnabled)
            .putFloat("ai_alpha", settings.aiAlpha)
            .putBoolean("steady_wait", settings.steadyWait)
            .putBoolean("overview_map", settings.overviewMap)
            .putBoolean("grid", settings.grid)
            .putBoolean("auto_moon", settings.autoMoonSettings)
            .putBoolean("subject_tracking", settings.subjectTracking)
            .putInt("ev_index", settings.evCompIndex)
            .apply()
    }
}
