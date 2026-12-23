package com.universalsync.app.sync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min

data class ProcessedAndroidImage(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val thumbnailJpegBytes: ByteArray,
)

object ImagePipeline {
    const val MAX_IMAGE_BYTES = 25 * 1024 * 1024

    fun readImageFromUri(context: Context, uri: Uri): ProcessedAndroidImage? {
        val resolver = context.contentResolver
        val rawMime = resolver.getType(uri) ?: "image/png"
        val normalizedMime = when {
            rawMime.contains("jpeg") || rawMime.contains("jpg") -> "image/jpeg"
            rawMime.contains("heic") || rawMime.contains("heif") -> "image/heic"
            rawMime.contains("webp") -> "image/webp"
            else -> "image/png"
        }

        val rawBytes = resolver.openInputStream(uri)?.use { input ->
            val buf = ByteArrayOutputStream()
            val tmp = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(tmp)
                if (read <= 0) break
                total += read
                if (total > MAX_IMAGE_BYTES) return null
                buf.write(tmp, 0, read)
            }
            buf.toByteArray()
        } ?: return null

        if (rawBytes.isEmpty()) return null

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
        val width = max(1, boundsOpts.outWidth)
        val height = max(1, boundsOpts.outHeight)
        val thumb = generateThumbnailJpeg(rawBytes, maxDim = 256)

        return ProcessedAndroidImage(
            bytes = rawBytes,
            mimeType = normalizedMime,
            width = width,
            height = height,
            thumbnailJpegBytes = thumb,
        )
    }

    fun generateThumbnailJpeg(imageBytes: ByteArray, maxDim: Int = 256): ByteArray {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, opts)
        val origW = opts.outWidth
        val origH = opts.outHeight
        if (origW <= 0 || origH <= 0) return ByteArray(0)

        var sampleSize = 1
        while (origW / sampleSize > maxDim * 2 || origH / sampleSize > maxDim * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts)
            ?: return ByteArray(0)

        val scale = min(maxDim.toFloat() / decoded.width, maxDim.toFloat() / decoded.height).coerceAtMost(1f)
        val targetW = max(1, (decoded.width * scale).toInt())
        val targetH = max(1, (decoded.height * scale).toInt())
        val scaled = if (targetW != decoded.width || targetH != decoded.height) {
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
        } else {
            decoded
        }

        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        return out.toByteArray()
    }

    fun getShareableUriForFile(context: Context, filePath: String, mimeType: String?): Uri? {
        val src = File(filePath)
        if (!src.exists()) return null
        val sharedDir = File(context.cacheDir, "shared_images").apply { mkdirs() }
        val ext = when (mimeType) {
            "image/jpeg" -> "jpg"
            "image/heic" -> "heic"
            "image/webp" -> "webp"
            else -> "png"
        }
        val dest = File(sharedDir, "${src.nameWithoutExtension}.$ext")
        if (!dest.exists() || dest.length() != src.length()) {
            src.copyTo(dest, overwrite = true)
        }
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
    }
}
