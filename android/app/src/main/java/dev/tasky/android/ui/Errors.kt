package dev.tasky.android.ui

import android.content.res.Resources
import dev.tasky.android.R
import dev.tasky.android.api.ApiException
import dev.tasky.android.api.Compatibility
import dev.tasky.android.api.IncompatibleVersionException
import dev.tasky.api.ErrorCode
import java.net.UnknownServiceException

/** A user-facing message for anything thrown by the API client. */
fun Resources.errorMessage(e: Throwable): String = when (e) {
    is ApiException -> when (e.code) {
        ErrorCode.InvalidCredentials -> getString(R.string.error_invalid_credentials)
        ErrorCode.InvalidSetupToken -> getString(R.string.error_invalid_setup_token)
        ErrorCode.InvalidInvite -> getString(R.string.error_invalid_invite)
        ErrorCode.InvalidShareCode -> getString(R.string.error_invalid_share_code)
        ErrorCode.UsernameTaken -> getString(R.string.error_username_taken)
        else -> getString(R.string.error_server, e.message ?: e.status.toString())
    }
    is IncompatibleVersionException -> getString(
        if (e.compatibility == Compatibility.ServerOutdated) R.string.error_server_outdated else R.string.error_app_outdated,
    )
    is UnknownServiceException -> getString(R.string.error_cleartext)
    else -> getString(R.string.error_network, e.message ?: e.javaClass.simpleName)
}

/** A receipt photo that can't be decoded (or re-encoded) on this device. */
class ReceiptPhotoException(cause: Throwable? = null) : java.io.IOException("Can't open the receipt photo", cause)

/** Where a receipt error happened: scanning (any member) or setting up and testing (the owner). */
enum class ReceiptContext { Scan, Setup }

/**
 * The message for the receipt errors in docs/API.md ("Receipt scanning"), or null for anything else
 * (use [errorMessage] then). [owner]: the user can fix the setup themselves.
 */
fun receiptErrorRes(e: Throwable, context: ReceiptContext, owner: Boolean): Int? {
    if (e is ReceiptPhotoException) return R.string.receipt_error_photo
    if (e !is ApiException) return null
    val setup = context == ReceiptContext.Setup
    fun pick(setupRes: Int, ownerRes: Int, memberRes: Int) = when {
        setup -> setupRes
        owner -> ownerRes
        else -> memberRes
    }
    return when (e.code) {
        ErrorCode.ReceiptScanningNotConfigured ->
            if (owner) R.string.receipt_error_not_configured_owner else R.string.receipt_error_not_configured_member
        ErrorCode.ProviderKeyInvalid ->
            pick(R.string.receipt_error_key_invalid_setup, R.string.receipt_error_key_invalid_owner, R.string.receipt_error_key_invalid_member)
        ErrorCode.ProviderCreditsExhausted ->
            if (owner) R.string.receipt_error_credits_owner else R.string.receipt_error_credits_member
        ErrorCode.ModelUnavailable ->
            pick(R.string.receipt_error_model_setup, R.string.receipt_error_model_owner, R.string.receipt_error_model_member)
        ErrorCode.ProviderUnavailable -> if (setup) R.string.receipt_error_unavailable_setup else R.string.receipt_error_unavailable
        ErrorCode.ReceiptUnreadable -> if (setup) R.string.receipt_error_unreadable_setup else R.string.receipt_error_unreadable
        ErrorCode.Busy -> R.string.receipt_error_busy
        ErrorCode.RateLimited -> R.string.receipt_error_rate_limited
        ErrorCode.PayloadTooLarge -> R.string.receipt_error_too_large
        ErrorCode.Validation -> if (setup) null else R.string.receipt_error_validation
        ErrorCode.NotFound -> R.string.receipt_error_turned_off
        else -> null
    }
}

/** A user-facing message for a receipt scanning or setup error. */
fun Resources.receiptErrorMessage(e: Throwable, context: ReceiptContext, owner: Boolean): String =
    receiptErrorRes(e, context, owner)?.let(::getString) ?: errorMessage(e)
