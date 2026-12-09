package dev.tasky.android.ui.expenses

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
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
import dev.tasky.android.R
import java.io.File

/** Starts taking a receipt photo; the photo arrives in [rememberReceiptCapture]'s callback. */
@Stable
class ReceiptCapture internal constructor(private val start: () -> Unit) {
    fun start() = start.invoke()
}

/**
 * Takes a receipt photo with the system camera app (through our FileProvider, so no camera
 * permission is needed) or picks one with the system photo picker; the user chooses in a dialog.
 */
@Composable
fun rememberReceiptCapture(onPhoto: (Uri) -> Unit): ReceiptCapture {
    val context = LocalContext.current
    var chooser by rememberSaveable { mutableStateOf(false) }
    var noCamera by rememberSaveable { mutableStateOf(false) }
    var cameraTarget by rememberSaveable { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(onPhoto) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val path = cameraTarget ?: return@rememberLauncherForActivityResult
        cameraTarget = null
        val file = File(path)
        if (taken && file.length() > 0) onPhoto(Uri.fromFile(file)) else file.delete()
    }

    val capture = remember { ReceiptCapture { chooser = true } }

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
