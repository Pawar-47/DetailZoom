package com.pawar47.detailzoom.capture

import android.content.Context
import java.io.File

object ModelAssets {
    private const val MODEL_NAME = "realesr-general-x4v3"

    /** Copies bundled ncnn model assets into app files (once) and returns (param, bin). */
    fun ensureExtracted(context: Context): Pair<File, File>? {
        val dir = File(context.filesDir, "models").apply { mkdirs() }
        val param = File(dir, "$MODEL_NAME.param")
        val bin = File(dir, "$MODEL_NAME.bin")
        val ok = try {
            copyAssetIfNeeded(context, "models/$MODEL_NAME.param", param, 9_000L)
            copyAssetIfNeeded(context, "models/$MODEL_NAME.bin", bin, 4_000_000L)
            param.length() > 1_000L && bin.length() > 1_000_000L
        } catch (e: Exception) {
            false
        }
        return if (ok) param to bin else null
    }

    private fun copyAssetIfNeeded(context: Context, assetPath: String, dest: File, minSize: Long) {
        if (dest.exists() && dest.length() > minSize) return
        context.assets.open(assetPath).use { input ->
            val tmp = File(dest.parentFile, dest.name + ".tmp")
            tmp.outputStream().use { output -> input.copyTo(output) }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        }
    }
}
