package dev.tasky.android.ui.expenses

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.ui.ReceiptPhotoException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Scaling a captured photo for upload (real image decoding, Robolectric's native graphics). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReceiptPhotosTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun photo(name: String, width: Int, height: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
        return File(context.filesDir, name).apply { outputStream().use { bitmap.compress(format, 90, it) } }
    }

    private fun size(file: File): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        return o.outWidth to o.outHeight
    }

    @Test
    fun largePhotoIsScaledToTheLongEdgeAsAJpegInAppStorage() = runBlocking {
        val source = photo("big.png", 3000, 4000, Bitmap.CompressFormat.PNG)
        val out = ReceiptPhotos.prepare(context, Uri.fromFile(source))
        assertEquals(1200 to 1600, size(out))
        assertEquals(File(context.cacheDir, "receipts"), out.parentFile)
        // JPEG magic bytes.
        assertEquals(listOf(0xFF, 0xD8), out.readBytes().take(2).map { it.toInt() and 0xFF })
        // A photo the user picked elsewhere is left alone.
        assertTrue(source.exists())
    }

    @Test
    fun smallPhotoKeepsItsSizeAndTheCameraFileIsDeleted() = runBlocking {
        val capture = File(File(context.cacheDir, "receipts").apply { mkdirs() }, "capture-1.jpg")
        photo("small.jpg", 800, 600).copyTo(capture)
        val out = ReceiptPhotos.prepare(context, Uri.fromFile(capture))
        assertEquals(800 to 600, size(out))
        assertFalse(capture.exists())
    }

    @Test
    fun somethingThatIsntAnImageFailsWithAPhotoError() = runBlocking {
        val text = File(context.filesDir, "note.txt").apply { writeText("not a photo") }
        try {
            ReceiptPhotos.prepare(context, Uri.fromFile(text))
            fail("expected ReceiptPhotoException")
        } catch (_: ReceiptPhotoException) {
        }
    }

    @Test
    fun leftoverPhotosAreClearedAfterADay() {
        val dir = File(context.cacheDir, "receipts").apply { mkdirs() }
        val old = File(dir, "scan-old.jpg").apply { writeText("x"); setLastModified(1_000) }
        val fresh = File(dir, "scan-new.jpg").apply { writeText("x") }
        ReceiptPhotos.clearStale(context)
        assertFalse(old.exists())
        assertTrue(fresh.exists())
    }
}
