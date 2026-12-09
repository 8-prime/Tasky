package dev.tasky.android.ui.expenses

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import dev.tasky.android.R
import java.io.File

/** Starts taking a receipt photo; the photo arrives in [rememberReceiptCapture]'s callback. */
@Stable
class ReceiptCapture internal constructor(private val start: () -> Unit) {
    fun start() = start.invoke()
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

private fun playServicesAvailable(context: Context): Boolean = runCatching {
    GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
}.getOrDefault(false)

/**
 * Takes a receipt photo with ML Kit's document scanner (crops and straightens it, no camera
 * permission needed). Without Google Play services (the app also ships as a plain APK), or when the
 * scanner fails to start, the user takes a photo with the camera app or picks one instead.
 */
@Composable
fun rememberReceiptCapture(onPhoto: (Uri) -> Unit): ReceiptCapture {
    val context = LocalContext.current
    var scannerFailed by rememberSaveable { mutableStateOf(false) }
    var chooser by rememberSaveable { mutableStateOf(false) }
    var noCamera by rememberSaveable { mutableStateOf(false) }
    var cameraTarget by rememberSaveable { mutableStateOf<String?>(null) }

    val scanner = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pages?.firstOrNull()?.imageUri?.let(onPhoto)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(onPhoto) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val path = cameraTarget ?: return@rememberLauncherForActivityResult
        cameraTarget = null
        val file = File(path)
        if (taken && file.length() > 0) onPhoto(Uri.fromFile(file)) else file.delete()
    }

    val capture = remember(context) {
        ReceiptCapture {
            val activity = context.findActivity()
            if (activity == null || captureMethod(playServicesAvailable(context), scannerFailed) == CaptureMethod.PhotoOrCamera) {
                chooser = true
                return@ReceiptCapture
            }
            val options = GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(true)
                .setPageLimit(1)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build()
            runCatching {
                GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
                    .addOnSuccessListener { sender -> scanner.launch(IntentSenderRequest.Builder(sender).build()) }
                    .addOnFailureListener {
                        // E.g. Play services too old, or the scanner module can't be downloaded.
                        scannerFailed = true
                        chooser = true
                    }
            }.onFailure {
                scannerFailed = true
                chooser = true
            }
        }
    }

    if (chooser) {
        AlertDialog(
            onDismissRequest = { chooser = false; noCamera = false },
            title = { Text(stringResource(R.string.scan_source_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.scan_source_help), style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(
                        onClick = {
                            val (file, uri) = ReceiptPhotos.newCaptureTarget(context)
                            try {
                                cameraTarget = file.path
                                camera.launch(uri)
                                chooser = false
                            } catch (_: ActivityNotFoundException) {
                                cameraTarget = null
                                file.delete()
                                noCamera = true
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.CameraAlt, null, Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.scan_source_camera))
                    }
                    OutlinedButton(
                        onClick = {
                            chooser = false
                            noCamera = false
                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.PhotoLibrary, null, Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.scan_source_picker))
                    }
                    if (noCamera) Text(stringResource(R.string.scan_no_camera), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { chooser = false; noCamera = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    return capture
}
