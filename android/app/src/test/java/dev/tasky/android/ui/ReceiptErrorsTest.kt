package dev.tasky.android.ui

import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.R
import dev.tasky.android.api.ApiException
import dev.tasky.api.ErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** Every receipt error code of docs/API.md ("Receipt scanning") gets its own message. */
@RunWith(RobolectricTestRunner::class)
class ReceiptErrorsTest {
    private fun api(code: ErrorCode?, status: Int = 422) = ApiException(status, code, "server text")
    private val res get() = ApplicationProvider.getApplicationContext<android.content.Context>().resources

    private val receiptCodes = listOf(
        ErrorCode.ReceiptScanningNotConfigured, ErrorCode.ProviderKeyInvalid, ErrorCode.ProviderCreditsExhausted,
        ErrorCode.ModelUnavailable, ErrorCode.ProviderUnavailable, ErrorCode.ReceiptUnreadable, ErrorCode.Busy,
        ErrorCode.RateLimited, ErrorCode.PayloadTooLarge, ErrorCode.NotFound,
    )

    @Test
    fun everyReceiptErrorHasAMessageWhenScanning() {
        for (owner in listOf(true, false)) {
            for (code in receiptCodes + ErrorCode.Validation) {
                assertNotNull("$code owner=$owner", receiptErrorRes(api(code), ReceiptContext.Scan, owner))
            }
        }
        assertEquals(R.string.receipt_error_unavailable, receiptErrorRes(api(ErrorCode.ProviderUnavailable, 503), ReceiptContext.Scan, false))
        assertEquals(R.string.receipt_error_unreadable, receiptErrorRes(api(ErrorCode.ReceiptUnreadable), ReceiptContext.Scan, false))
        assertEquals(R.string.receipt_error_validation, receiptErrorRes(api(ErrorCode.Validation, 400), ReceiptContext.Scan, false))
        assertEquals(R.string.receipt_error_too_large, receiptErrorRes(api(ErrorCode.PayloadTooLarge, 413), ReceiptContext.Scan, true))
    }

    @Test
    fun ownersAreToldToFixTheSetupAndMembersToAskTheOwner() {
        for (code in listOf(ErrorCode.ReceiptScanningNotConfigured, ErrorCode.ProviderKeyInvalid, ErrorCode.ProviderCreditsExhausted, ErrorCode.ModelUnavailable)) {
            assertNotEquals(code.toString(), receiptErrorRes(api(code), ReceiptContext.Scan, true), receiptErrorRes(api(code), ReceiptContext.Scan, false))
        }
        assertEquals(R.string.receipt_error_key_invalid_member, receiptErrorRes(api(ErrorCode.ProviderKeyInvalid), ReceiptContext.Scan, false))
        assertTrue(res.getString(R.string.receipt_error_key_invalid_member).startsWith("The household’s OpenRouter key is invalid"))
        assertTrue(res.getString(R.string.receipt_error_credits_owner).startsWith("The household’s OpenRouter credits are used up"))
        assertTrue(res.getString(R.string.receipt_error_model_member).startsWith("The selected model is no longer available"))
    }

    @Test
    fun setupErrorsTalkAboutTheKeyAndModelBeingEntered() {
        for (code in receiptCodes) assertNotNull(code.toString(), receiptErrorRes(api(code), ReceiptContext.Setup, true))
        assertEquals(R.string.receipt_error_key_invalid_setup, receiptErrorRes(api(ErrorCode.ProviderKeyInvalid), ReceiptContext.Setup, true))
        assertEquals(R.string.receipt_error_model_setup, receiptErrorRes(api(ErrorCode.ModelUnavailable), ReceiptContext.Setup, true))
        assertEquals(R.string.receipt_error_unavailable_setup, receiptErrorRes(api(ErrorCode.ProviderUnavailable, 503), ReceiptContext.Setup, true))
        // A validation error while saving the setup (e.g. a model that can't read images) keeps the server's text.
        assertNull(receiptErrorRes(api(ErrorCode.Validation, 400), ReceiptContext.Setup, true))
        assertTrue(res.receiptErrorMessage(api(ErrorCode.Validation, 400), ReceiptContext.Setup, true).contains("server text"))
    }

    @Test
    fun otherErrorsUseTheGeneralMessages() {
        assertNull(receiptErrorRes(api(ErrorCode.Unauthorized, 401), ReceiptContext.Scan, true))
        assertNull(receiptErrorRes(IOException("timeout"), ReceiptContext.Scan, true))
        assertEquals(res.errorMessage(IOException("timeout")), res.receiptErrorMessage(IOException("timeout"), ReceiptContext.Scan, true))
        assertEquals(R.string.receipt_error_photo, receiptErrorRes(ReceiptPhotoException(), ReceiptContext.Scan, false))
    }
}
