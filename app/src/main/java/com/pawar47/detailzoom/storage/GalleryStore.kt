package com.pawar47.detailzoom.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

data class CaptureRecord(
    val id: String,
    val createdAt: Long,
    val modeKey: String,
    val modeTitle: String,
    val lensLabel: String,
    val overallZoom: Double,
    val withinLensZoom: Double,
    val format: String,
    val resultClass: String,
    val aiUsed: Boolean,
    val aiAlpha: Float,
    val width: Int,
    val height: Int,
    val processingMs: Long,
    val finalUri: String,
    val reconUri: String?,
    val originalUri: String?,
    val diagnostics: Map<String, String>,
) {
    val resultClassTitle: String
        get() {
            val base = when (resultClass) {
                "super_resolution" -> "Multi-frame super-resolution"
                "multi_frame_fusion" -> "Multi-frame fusion (limited diversity)"
                "single_frame_fallback" -> "Single-frame fallback (no multi-frame SR)"
                else -> resultClass.ifBlank { "Unknown" }
            }
            val upscaled = diagnostics["result.upscaled"] == "1"
            return if (upscaled && resultClass == "super_resolution") "$base (upscaled beyond 2×)" else base
        }

    val disclosure: String
        get() = if (aiUsed) {
            "AI refinement was applied to the multi-frame reconstruction at ${(aiAlpha * 100).toInt()}% blend. " +
                "It can add plausible-looking texture or sharpen edges; that added texture is not verified optical detail. " +
                "The unrefined multi-frame reconstruction and the original-frame baseline are saved separately."
        } else {
            "No AI refinement was applied to this result. The original-frame baseline is saved separately for comparison."
        }
}

class GalleryStore(private val context: Context) {
    private val indexFile = File(context.filesDir, "gallery_index.json")

    @Synchronized
    fun loadIndex(): List<CaptureRecord> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(indexFile.readText())
            val out = ArrayList<CaptureRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val diag = LinkedHashMap<String, String>()
                o.optJSONObject("diagnostics")?.let { d ->
                    val keys = d.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        diag[k] = d.optString(k)
                    }
                }
                out.add(
                    CaptureRecord(
                        id = o.getString("id"),
                        createdAt = o.getLong("createdAt"),
                        modeKey = o.optString("modeKey"),
                        modeTitle = o.optString("modeTitle"),
                        lensLabel = o.optString("lensLabel"),
                        overallZoom = o.optDouble("overallZoom", 1.0),
                        withinLensZoom = o.optDouble("withinLensZoom", 1.0),
                        format = o.optString("format"),
                        resultClass = o.optString("resultClass"),
                        aiUsed = o.optBoolean("aiUsed", false),
                        aiAlpha = o.optDouble("aiAlpha", 0.0).toFloat(),
                        width = o.optInt("width"),
                        height = o.optInt("height"),
                        processingMs = o.optLong("processingMs"),
                        finalUri = o.getString("finalUri"),
                        reconUri = if (o.isNull("reconUri")) null else o.optString("reconUri"),
                        originalUri = if (o.isNull("originalUri")) null else o.optString("originalUri"),
                        diagnostics = diag,
                    )
                )
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeIndex(records: List<CaptureRecord>) {
        val arr = JSONArray()
        for (r in records) {
            val o = JSONObject()
            o.put("id", r.id)
            o.put("createdAt", r.createdAt)
            o.put("modeKey", r.modeKey)
            o.put("modeTitle", r.modeTitle)
            o.put("lensLabel", r.lensLabel)
            o.put("overallZoom", r.overallZoom)
            o.put("withinLensZoom", r.withinLensZoom)
            o.put("format", r.format)
            o.put("resultClass", r.resultClass)
            o.put("aiUsed", r.aiUsed)
            o.put("aiAlpha", r.aiAlpha.toDouble())
            o.put("width", r.width)
            o.put("height", r.height)
            o.put("processingMs", r.processingMs)
            o.put("finalUri", r.finalUri)
            o.put("reconUri", r.reconUri ?: JSONObject.NULL)
            o.put("originalUri", r.originalUri ?: JSONObject.NULL)
            val d = JSONObject()
            for ((k, v) in r.diagnostics) d.put(k, v)
            o.put("diagnostics", d)
            arr.put(o)
        }
        val tmp = File(indexFile.parentFile, indexFile.name + ".tmp")
        tmp.writeText(arr.toString())
        if (indexFile.exists()) indexFile.delete()
        if (!tmp.renameTo(indexFile)) {
            tmp.copyTo(indexFile, overwrite = true)
            tmp.delete()
        }
    }

    fun saveSession(
        id: String,
        createdAt: Long,
        modeKey: String,
        modeTitle: String,
        lensLabel: String,
        overallZoom: Double,
        withinLensZoom: Double,
        aiAlpha: Float,
        width: Int,
        height: Int,
        finalBitmap: Bitmap,
        reconBitmap: Bitmap?,
        originalBitmap: Bitmap,
        diagnostics: Map<String, String>,
    ): CaptureRecord {
        val inserted = ArrayList<Uri>()
        try {
            val finalName = "DZ_${id}_final.jpg"
            val originalName = "DZ_${id}_original.jpg"
            val finalUri = insertImage(finalName, finalBitmap, createdAt)
                ?: throw IOException("MediaStore insert failed for final image")
            inserted.add(finalUri)
            val originalUri = insertImage(originalName, originalBitmap, createdAt)
                ?: throw IOException("MediaStore insert failed for original image")
            inserted.add(originalUri)
            val aiUsed = diagnostics["ai.used"] == "1"
            var reconUri: Uri? = null
            if (aiUsed && reconBitmap != null) {
                reconUri = insertImage("DZ_${id}_recon.jpg", reconBitmap, createdAt)
                if (reconUri != null) inserted.add(reconUri)
            }
            val record = CaptureRecord(
                id = id,
                createdAt = createdAt,
                modeKey = modeKey,
                modeTitle = modeTitle,
                lensLabel = lensLabel,
                overallZoom = overallZoom,
                withinLensZoom = withinLensZoom,
                format = diagnostics["result.format"] ?: "",
                resultClass = diagnostics["result.class"] ?: "unknown",
                aiUsed = aiUsed,
                aiAlpha = aiAlpha,
                width = width,
                height = height,
                processingMs = diagnostics["processing.milliseconds"]?.toDoubleOrNull()?.toLong() ?: 0L,
                finalUri = finalUri.toString(),
                reconUri = reconUri?.toString(),
                originalUri = originalUri.toString(),
                diagnostics = diagnostics.toMap(),
            )
            val list = loadIndex().toMutableList()
            list.add(0, record)
            writeIndex(list)
            return record
        } catch (e: Exception) {
            for (uri in inserted) {
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
            throw e
        }
    }

    private fun insertImage(displayName: String, bitmap: Bitmap, takenAt: Long): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DetailZoom")
            put(MediaStore.Images.Media.DATE_TAKEN, takenAt)
            put(MediaStore.Images.Media.DATE_ADDED, takenAt / 1000L)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: return null
        try {
            resolver.openOutputStream(uri, "w")?.use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
                    throw IOException("JPEG encode failed")
                }
            } ?: throw IOException("Cannot open MediaStore output stream")
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            return uri
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            throw e
        }
    }

    @Synchronized
    fun deleteRecord(record: CaptureRecord) {
        val resolver = context.contentResolver
        for (u in listOfNotNull(record.finalUri, record.reconUri, record.originalUri)) {
            try { resolver.delete(Uri.parse(u), null, null) } catch (_: Exception) {}
        }
        val list = loadIndex().filterNot { it.id == record.id }
        writeIndex(list)
    }

    fun loadBitmap(uriString: String, maxDim: Int? = null): Bitmap? {
        val uri = Uri.parse(uriString)
        return try {
            val resolver = context.contentResolver
            if (maxDim == null) {
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxDim || bounds.outHeight / (sample * 2) >= maxDim) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }
}
