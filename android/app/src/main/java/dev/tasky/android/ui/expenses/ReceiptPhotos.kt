package dev.tasky.android.ui.expenses

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import dev.tasky.android.domain.Receipts
import dev.tasky.android.ui.ReceiptPhotoException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Receipt photos in app storage (`cache/receipts/`): the scaled JPEG that is uploaded and shown
 * while reviewing, and the camera app's full-size photo when the document scanner isn't available.
 * They only live while one expense is being entered.
 */
object ReceiptPhotos {
    private const val DIR = "receipts"
    private const val CAPTURE_PREFIX = "capture-"

    private fun dir(context: Context) = File(context.cacheDir, DIR).apply { mkdirs() }

    /** A file for the camera app to write to, shared through the app's FileProvider. */
    fun newCaptureTarget(context: Context): Pair<File, Uri> {
        val file = File(dir(context), "$CAPTURE_PREFIX${UUID.randomUUID()}.jpg")
        return file to FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }

    /**
     * The photo at [source] upright, scaled to [Receipts.MAX_EDGE] on its long edge and saved as a JPEG
     * of [Receipts.JPEG_QUALITY]. Throws [ReceiptPhotoException] if it can't be read as an image.
     * Temporary files of the capture (the camera's photo, the scanner's page) are deleted afterwards.
     */
    suspend fun prepare(context: Context, source: Uri): File = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            // With inJustDecodeBounds the decoder returns null and only fills in the size.
            (resolver.openInputStream(source) ?: throw ReceiptPhotoException()).use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw ReceiptPhotoException()
            val options = BitmapFactory.Options().apply { inSampleSize = Receipts.sampleSize(bounds.outWidth, bounds.outHeight) }
            val decoded = resolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: throw ReceiptPhotoException()
            val rotation = runCatching {
                resolver.openInputStream(source)?.use { ExifInterface(it).rotationDegrees() } ?: 0
            }.getOrDefault(0)
            val out = File(dir(context), "scan-${UUID.randomUUID()}.jpg")
            val scaled = scale(decoded, rotation)
            try {
                out.outputStream().use { stream ->
                    if (!scaled.compress(Bitmap.CompressFormat.JPEG, Receipts.JPEG_QUALITY, stream)) throw ReceiptPhotoException()
                }
            } finally {
                if (scaled !== decoded) scaled.recycle()
                decoded.recycle()
            }
            out
        } catch (e: ReceiptPhotoException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw ReceiptPhotoException(e)
        } catch (e: Exception) {
            throw ReceiptPhotoException(e)
        } finally {
            deleteIfTemporary(context, source)
        }
    }

    /** Scaled to fit [Receipts.MAX_EDGE], turned upright, on white (transparent PNGs would turn black). */
    private fun scale(bitmap: Bitmap, rotation: Int): Bitmap {
        val turned = rotation % 180 != 0
        val (w, h) = if (turned) bitmap.height to bitmap.width else bitmap.width to bitmap.height
        val (outW, outH) = Receipts.fitSize(w, h)
        val result = createBitmap(outW, outH)
        val canvas = Canvas(result)
        canvas.drawColor(Color.WHITE)
        val matrix = Matrix().apply {
            // Into the centre, turn, then scale to the output size.
            postTranslate(-bitmap.width / 2f, -bitmap.height / 2f)
            postRotate(rotation.toFloat())
            postScale(outW.toFloat() / w, outH.toFloat() / h)
            postTranslate(outW / 2f, outH / 2f)
        }
        canvas.drawBitmap(bitmap, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return result
    }

    private fun ExifInterface.rotationDegrees(): Int = when (getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
        else -> 0
    }

    /** The camera's photo (our FileProvider) or the scanner's page (a file in our cache) is no longer needed. */
    private fun deleteIfTemporary(context: Context, source: Uri) {
        runCatching {
            val file = when (source.scheme) {
                "file" -> source.path?.let(::File)
                "content" -> if (source.authority == "${context.packageName}.files") {
                    source.lastPathSegment?.let { File(dir(context), it) }?.takeIf { it.name.startsWith(CAPTURE_PREFIX) }
                } else {
                    null
                }
                else -> null
            } ?: return
            if (file.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator)) file.delete()
        }
    }

    /** Deletes the photo of a scan when it's saved or abandoned. */
    fun delete(file: File?) {
        file?.let { runCatching { it.delete() } }
    }

    /** Photos left behind, e.g. the app was closed while reviewing a receipt. */
    fun clearStale(context: Context, now: Long = System.currentTimeMillis()) {
        runCatching {
            File(context.cacheDir, DIR).listFiles()?.filter { now - it.lastModified() > STALE_MS }?.forEach { it.delete() }
        }
    }

    private const val STALE_MS = 24 * 60 * 60 * 1000L
}
