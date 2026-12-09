package dev.tasky.android.ui.expenses

import android.net.Uri
import dev.tasky.android.api.ReceiptApi
import dev.tasky.api.ReceiptDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Whether the "Scan receipt" button shows, and whether it works right now. */
enum class ScanAvailability { Hidden, Offline, Ready }

/**
 * Scanning needs the household to have it set up (`receipt_scanning`) and, since the photo is read on
 * the server, a connection. Offline the button stays visible but disabled, with an explanation.
 */
fun scanAvailability(receiptScanning: Boolean, online: Boolean): ScanAvailability = when {
    !receiptScanning -> ScanAvailability.Hidden
    !online -> ScanAvailability.Offline
    else -> ScanAvailability.Ready
}

/** How a receipt photo is taken. */
enum class CaptureMethod {
    /** ML Kit's document scanner (Google Play services): crops and straightens the receipt. */
    DocumentScanner,

    /** The system photo picker or the camera app: devices without Play services, or when the scanner failed. */
    PhotoOrCamera,
}

/** The document scanner when Play services are there and it hasn't failed on this device yet. */
fun captureMethod(playServicesAvailable: Boolean, scannerFailed: Boolean): CaptureMethod =
    if (playServicesAvailable && !scannerFailed) CaptureMethod.DocumentScanner else CaptureMethod.PhotoOrCamera

sealed interface ScanPhase {
    data object Idle : ScanPhase
    /** Scaling the photo. */
    data object Preparing : ScanPhase
    /** [fraction] of the photo sent. */
    data class Uploading(val fraction: Float) : ScanPhase
    /** Sent; the server is reading it, for [seconds] since the scan started. */
    data class Reading(val seconds: Int) : ScanPhase
    data class Failed(val error: Throwable) : ScanPhase
}

/** A draft from the server; [token] tells the editor it's a new one (it applies each once). */
data class ScanResult(val token: Long, val draft: ReceiptDraft)

data class ReceiptScanState(
    /** The scaled photo being read or reviewed, in app storage; deleted with [ReceiptScanner.discard]. */
    val photo: File? = null,
    val phase: ScanPhase = ScanPhase.Idle,
    val result: ScanResult? = null,
) {
    val busy: Boolean get() = phase == ScanPhase.Preparing || phase is ScanPhase.Uploading || phase is ScanPhase.Reading
}

/** What scanning needs from the app; absent in tests and screenshots that don't scan. */
class ReceiptScanDeps(
    val api: () -> ReceiptApi?,
    val householdId: () -> String?,
    val online: StateFlow<Boolean>,
    /** Scales a captured photo into a JPEG file (see [ReceiptPhotos.prepare]). */
    val prepare: suspend (Uri) -> File,
    val delete: (File) -> Unit = { ReceiptPhotos.delete(it) },
    val now: () -> Long = System::currentTimeMillis,
)

/**
 * One receipt scan at a time: prepare the photo, upload it, wait for the draft. The photo stays
 * for reviewing until the expense is saved or abandoned ([discard]).
 */
class ReceiptScanner(private val scope: CoroutineScope, private val deps: ReceiptScanDeps) {
    private val _state = MutableStateFlow(ReceiptScanState())
    val state: StateFlow<ReceiptScanState> = _state.asStateFlow()
    private var job: Job? = null
    /** Unique across view models, so an editor restored after the app was killed never skips a new draft. */
    private var tokens = deps.now()

    fun scan(source: Uri) {
        job?.cancel()
        job = scope.launch {
            val started = deps.now()
            fun seconds() = ((deps.now() - started) / 1000).toInt()
            _state.update { it.copy(phase = ScanPhase.Preparing) }
            val ticker = launch {
                while (true) {
                    delay(1000)
                    _state.update { s -> if (s.phase is ScanPhase.Reading) s.copy(phase = ScanPhase.Reading(seconds())) else s }
                }
            }
            try {
                val photo = deps.prepare(source)
                _state.value.photo?.takeIf { it != photo }?.let(deps.delete)
                _state.update { it.copy(photo = photo, phase = ScanPhase.Uploading(0f)) }
                val api = deps.api() ?: throw IOException("Not signed in")
                val hid = deps.householdId() ?: throw IOException("Not signed in")
                val bytes = withContext(Dispatchers.IO) { photo.readBytes() }
                val draft = api.parseReceipt(hid, bytes) { fraction ->
                    _state.update { s ->
                        when {
                            s.phase !is ScanPhase.Uploading -> s
                            fraction >= 1f -> s.copy(phase = ScanPhase.Reading(seconds()))
                            else -> s.copy(phase = ScanPhase.Uploading(fraction))
                        }
                    }
                }
                _state.update { it.copy(phase = ScanPhase.Idle, result = ScanResult(++tokens, draft)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(phase = ScanPhase.Failed(e)) }
            } finally {
                ticker.cancel()
            }
        }
    }

    /** Stops waiting for the server; the photo stays for entering the expense by hand. */
    fun cancel() {
        job?.cancel()
        job = null
        _state.update { it.copy(phase = ScanPhase.Idle) }
    }

    /** The expense was saved or abandoned: stop and delete the photo. */
    fun discard() {
        job?.cancel()
        job = null
        _state.value.photo?.let(deps.delete)
        _state.value = ReceiptScanState()
    }
}
