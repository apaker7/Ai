package com.example.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_INLINE_FILE_BYTES = 12 * 1024 * 1024L // 12 MB safety ceiling (< 20MB limit)
private const val MAX_IMAGE_DIMENSION = 1600
private const val MAX_TEXT_CHARS = 60_000

object FileAttachmentHelper {

    fun loadAttachment(context: Context, uri: Uri): Result<PendingAttachment> = runCatching {
        val resolver = context.contentResolver
        var displayName = "attachment"
        var sizeBytes = 0L

        resolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIndex >= 0) {
                    displayName = cursor.getString(nameIndex) ?: displayName
                }
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    sizeBytes = cursor.getLong(sizeIndex)
                }
            }
        }

        val mimeType = resolver.getType(uri) ?: inferMimeFromName(displayName)
        if (sizeBytes > MAX_INLINE_FILE_BYTES) {
            error("File is too large (${sizeBytes / (1024 * 1024)} MB). Please choose a file under 12 MB.")
        }

        when {
            mimeType.startsWith("image/") -> {
                val bitmap = decodeScaledBitmap(context, uri)
                    ?: error("Could not decode image file.")
                PendingAttachment(
                    displayName = displayName,
                    mimeType = mimeType,
                    bitmap = bitmap,
                    sizeBytes = sizeBytes
                )
            }
            mimeType.equals("application/pdf", ignoreCase = true) -> {
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Unable to read PDF file.")
                if (bytes.size > MAX_INLINE_FILE_BYTES) {
                    error("PDF exceeds 12 MB limit.")
                }
                PendingAttachment(
                    displayName = displayName,
                    mimeType = "application/pdf",
                    rawBytes = bytes,
                    sizeBytes = bytes.size.toLong()
                )
            }
            else -> {
                val text = resolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    val buffer = CharArray(MAX_TEXT_CHARS)
                    val read = reader.read(buffer)
                    if (read > 0) String(buffer, 0, read) else ""
                } ?: error("Unable to read text content from file.")
                if (text.isBlank()) {
                    error("The selected file appears to be empty.")
                }
                PendingAttachment(
                    displayName = displayName,
                    mimeType = mimeType,
                    extractedText = text,
                    sizeBytes = text.length.toLong()
                )
            }
        }
    }

    private fun decodeScaledBitmap(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val maxDim = max(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (maxDim / sampleSize > MAX_IMAGE_DIMENSION) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        val currentMax = max(decoded.width, decoded.height)
        if (currentMax <= MAX_IMAGE_DIMENSION) return decoded

        val scale = MAX_IMAGE_DIMENSION.toFloat() / currentMax.toFloat()
        val targetW = (decoded.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (decoded.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
    }

    private fun inferMimeFromName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".csv") -> "text/csv"
            lower.endsWith(".md") -> "text/markdown"
            else -> "text/plain"
        }
    }

    fun saveGeneratedImageToAppFiles(context: Context, messageId: String, bitmap: Bitmap): File {
        val dir = File(context.filesDir, "nadi_images").apply { mkdirs() }
        val file = File(dir, "$messageId.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        return file
    }

    fun loadGeneratedImageFromAppFiles(context: Context, messageId: String): Bitmap? {
        val file = File(File(context.filesDir, "nadi_images"), "$messageId.png")
        if (!file.exists()) return null
        return BitmapFactory.decodeFile(file.absolutePath)
    }

    fun saveBitmapToGallery(context: Context, bitmap: Bitmap, filenamePrefix: String = "NadiAI"): Result<String> =
        runCatching {
            val filename = "${filenamePrefix}_${System.currentTimeMillis()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NadiAI")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create gallery entry.")
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            } ?: error("Could not open gallery output stream.")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            filename
        }
}
