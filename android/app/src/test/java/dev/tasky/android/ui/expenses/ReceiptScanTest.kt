package dev.tasky.android.ui.expenses

import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import dev.tasky.android.api.ApiException
import dev.tasky.android.api.ReceiptApi
import dev.tasky.android.ui.ReceiptPhotoException
import dev.tasky.api.ErrorCode
import dev.tasky.api.ReceiptDraft
import dev.tasky.api.ReceiptDraftLine
import dev.tasky.api.ReceiptModel
import dev.tasky.api.ReceiptProviderSettings
import dev.tasky.api.ReceiptProviderTestResult
import dev.tasky.api.UpdateReceiptProviderRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ReceiptScanTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun scanningNeedsTheSetupAndAConnection() {
        assertEquals(ScanAvailability.Hidden, scanAvailability(receiptScanning = false, online = true))
        assertEquals(ScanAvailability.Hidden, scanAvailability(receiptScanning = false, online = false))
        assertEquals(ScanAvailability.Offline, scanAvailability(receiptScanning = true, online = false))
        assertEquals(ScanAvailability.Ready, scanAvailability(receiptScanning = true, online = true))
    }

    @Test
    fun withoutPlayServicesOrAfterTheScannerFailedThePhotoComesFromTheCameraOrPicker() {
        assertEquals(CaptureMethod.DocumentScanner, captureMethod(playServicesAvailable = true, scannerFailed = false))
        assertEquals(CaptureMethod.PhotoOrCamera, captureMethod(playServicesAvailable = false, scannerFailed = false))
        assertEquals(CaptureMethod.PhotoOrCamera, captureMethod(playServicesAvailable = true, scannerFailed = true))
    }

    @Test
    fun zoomedPhotoStaysInsideItsBoxAndZoomsAroundTheFinger() {
        val box = IntSize(400, 800)
        assertEquals(Offset.Zero, PhotoZoom.clamp(Offset(50f, -30f), 1f, box))
        assertEquals(Offset(200f, -400f), PhotoZoom.clamp(Offset(500f, -900f), 2f, box))
        assertEquals(Offset(10f, 20f), PhotoZoom.clamp(Offset(10f, 20f), 2f, box))
        // The point under the finger (100, 0 from the centre) stays put: 100 = p·2 + offset with p = 100.
        assertEquals(Offset(-100f, 0f), PhotoZoom.zoomAround(Offset.Zero, Offset(100f, 0f), 1f, 2f))
        assertEquals(Offset.Zero, PhotoZoom.zoomAround(Offset(-100f, 0f), Offset(100f, 0f), 2f, 1f))
    }

    // ---------- ReceiptScanner ----------

    private val draft = ReceiptDraft(
        merchant = "REWE", date = "2026-11-28", currency = "EUR", total_minor = 891,
        lines = listOf(ReceiptDraftLine("STEAKHUEFTE", 1016), ReceiptDraftLine("LEERGUT", -125)),
    )

    private inner class FakeApi : ReceiptApi {
        val uploads = mutableListOf<Pair<String, ByteArray>>()
        var answer: CompletableDeferred<ReceiptDraft> = CompletableDeferred()
        val sent = CompletableDeferred<Unit>()

        override suspend fun parseReceipt(householdId: String, jpeg: ByteArray, onUpload: (Float) -> Unit): ReceiptDraft {
            uploads += householdId to jpeg
            onUpload(0.5f)
            onUpload(1f)
            sent.complete(Unit)
            return answer.await()
        }
        override suspend fun receiptProvider(householdId: String) = error("unused")
        override suspend fun setReceiptProvider(householdId: String, req: UpdateReceiptProviderRequest): ReceiptProviderSettings = error("unused")
        override suspend fun removeReceiptProvider(householdId: String) = error("unused")
        override suspend fun receiptModels(householdId: String): List<ReceiptModel> = error("unused")
        override suspend fun testReceiptProvider(householdId: String): ReceiptProviderTestResult = error("unused")
    }

    private val api = FakeApi()
    private val deleted = mutableListOf<File>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var prepared = 0
    private var prepareError: Exception? = null

    private val scanner = ReceiptScanner(
        scope,
        ReceiptScanDeps(
            api = { api },
            householdId = { "h1" },
            online = MutableStateFlow(true),
            prepare = { _ ->
                prepareError?.let { throw it }
                tmp.newFile("scan-${prepared++}.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            },
            delete = { deleted += it; it.delete() },
        ),
    )

    @After
    fun tearDown() = scope.cancel()

    private fun until(check: (ReceiptScanState) -> Boolean) = runBlocking { withTimeout(5_000) { scanner.state.first(check) } }

    @Test
    fun scanUploadsThePreparedPhotoAndKeepsItForTheReview() {
        scanner.scan(Uri.parse("content://photos/1"))
        runBlocking { withTimeout(5_000) { api.sent.await() } }
        val reading = until { it.phase is ScanPhase.Reading }
        assertTrue(reading.busy)
        assertEquals("h1", api.uploads.single().first)
        assertArrayEquals(byteArrayOf(1, 2, 3), api.uploads.single().second)
        api.answer.complete(draft)
        val done = until { it.result != null }
        assertEquals(ScanPhase.Idle, done.phase)
        assertFalse(done.busy)
        assertEquals(draft, done.result!!.draft)
        assertTrue(done.photo!!.isFile)
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun eachDraftGetsANewTokenAndANewPhotoReplacesTheOldOne() {
        api.answer.complete(draft)
        scanner.scan(Uri.parse("content://photos/1"))
        val first = until { it.result != null }
        scanner.scan(Uri.parse("content://photos/2"))
        val second = until { it.result != null && it.result!!.token != first.result!!.token }
        assertEquals(listOf(first.photo), deleted)
        assertTrue(second.photo!!.isFile)
        assertTrue(second.result!!.token > first.result!!.token)
    }

    @Test
    fun serverErrorsKeepThePhotoForEnteringTheExpenseByHand() {
        api.answer.completeExceptionally(ApiException(422, ErrorCode.ReceiptUnreadable, "unreadable"))
        scanner.scan(Uri.parse("content://photos/1"))
        val failed = until { it.phase is ScanPhase.Failed }
        assertEquals(ErrorCode.ReceiptUnreadable, ((failed.phase as ScanPhase.Failed).error as ApiException).code)
        assertTrue(failed.photo!!.isFile)
        assertNull(failed.result)
    }

    @Test
    fun aPhotoThatCantBeOpenedFailsBeforeUploading() {
        prepareError = ReceiptPhotoException()
        scanner.scan(Uri.parse("content://photos/1"))
        val failed = until { it.phase is ScanPhase.Failed }
        assertTrue((failed.phase as ScanPhase.Failed).error is ReceiptPhotoException)
        assertNull(failed.photo)
        assertTrue(api.uploads.isEmpty())
    }

    @Test
    fun cancelStopsWaitingButKeepsThePhotoAndDiscardDeletesIt() {
        scanner.scan(Uri.parse("content://photos/1"))
        runBlocking { withTimeout(5_000) { api.sent.await() } }
        val photo = until { it.phase is ScanPhase.Reading }.photo!!
        scanner.cancel()
        assertEquals(ScanPhase.Idle, scanner.state.value.phase)
        assertEquals(photo, scanner.state.value.photo)
        api.answer.complete(draft) // too late: nobody waits for it any more
        Thread.sleep(50)
        assertNull(scanner.state.value.result)

        scanner.discard()
        assertEquals(listOf(photo), deleted)
        assertFalse(photo.exists())
        assertEquals(ReceiptScanState(), scanner.state.value)
    }
}
