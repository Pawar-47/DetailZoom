package com.pawar47.detailzoom.engine

import java.io.File

/** Callback invoked from the native processing thread; keep the method name and signature in sync with JNI. */
interface NativeProgressCallback {
    fun onProgress(stage: String, fraction: Float)
}

data class NativeResult(
    val ok: Boolean,
    val outputWidth: Int,
    val outputHeight: Int,
    val diagnostics: Map<String, String>,
    val error: String?,
)

object NativeEngine {
    init {
        System.loadLibrary("detailzoom_core")
    }

    external fun nativeBuildInfo(): String
    external fun nativeProcess(jobPath: String, callback: NativeProgressCallback?): String

    /** Parses result.txt lines (flat key=value). */
    fun parseDiagnostics(file: File): Map<String, String> {
        if (!file.exists()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        file.forEachLine { line ->
            val idx = line.indexOf('=')
            if (idx > 0) map[line.substring(0, idx)] = line.substring(idx + 1)
        }
        return map
    }

    fun process(jobPath: String, callback: NativeProgressCallback?): NativeResult {
        val resultPath = File(jobPath).parentFile?.let { File(it, "result.txt") }
        val raw = try {
            nativeProcess(jobPath, callback)
        } catch (t: Throwable) {
            "ERROR:${t.message ?: t.javaClass.simpleName}"
        }
        val diagFile = resultPath ?: File("/nonexistent")
        val diag = parseDiagnostics(diagFile)
        if (raw.startsWith("OK:")) {
            val resultFile = File(raw.removePrefix("OK:"))
            val parsed = parseDiagnostics(resultFile)
            val w = parsed["result.outputWidth"]?.toIntOrNull() ?: 0
            val h = parsed["result.outputHeight"]?.toIntOrNull() ?: 0
            return NativeResult(true, w, h, parsed, null)
        }
        val err = raw.removePrefix("ERROR:").ifBlank { "processing failed" }
        return NativeResult(false, 0, 0, diag, err)
    }
}
