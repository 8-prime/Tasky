package dev.tasky.android.ui.expenses

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.tasky.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Zoom limits and steps of [ReceiptPhotoView]. */
object PhotoZoom {
    const val MIN = 1f
    const val MAX = 6f
    const val DOUBLE_TAP = 2.5f
    const val STEP = 1.5f

    /** How far the zoomed photo may be moved on one axis of [size] before its edge comes into view. */
    fun maxOffset(scale: Float, size: Float): Float = ((scale - 1f) * size / 2f).coerceAtLeast(0f)

    /** [offset] kept so the zoomed photo still fills the [size]d box. */
    fun clamp(offset: Offset, scale: Float, size: IntSize): Offset {
        val mx = maxOffset(scale, size.width.toFloat())
        val my = maxOffset(scale, size.height.toFloat())
        // `+ 0f` turns -0 into 0.
        return Offset(offset.x.coerceIn(-mx, mx) + 0f, offset.y.coerceIn(-my, my) + 0f)
    }

    /**
     * The offset after zooming from [oldScale] to [newScale] around [focus] (relative to the box's
     * centre), so the point under the finger stays where it is.
     */
    fun zoomAround(offset: Offset, focus: Offset, oldScale: Float, newScale: Float): Offset =
        (offset - focus) * (newScale / oldScale) + focus
}

/**
 * The receipt photo while reviewing a scan: pinch or the buttons to zoom, drag to move, double-tap
 * to zoom in at a spot (and out again).
 */
@Composable
fun ReceiptPhotoView(photo: File, modifier: Modifier = Modifier) {
    val bitmap by produceState<ImageBitmap?>(null, photo) {
        value = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(photo.path)?.asImageBitmap() }.getOrNull() }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember(photo) { mutableFloatStateOf(1f) }
    var offset by remember(photo) { mutableStateOf(Offset.Zero) }
    fun zoomTo(target: Float, focus: Offset = Offset.Zero) {
        val next = target.coerceIn(PhotoZoom.MIN, PhotoZoom.MAX)
        offset = PhotoZoom.clamp(PhotoZoom.zoomAround(offset, focus, scale, next), next, size)
        scale = next
    }
    val centre = { p: Offset -> p - Offset(size.width / 2f, size.height / 2f) }

    Box(
        modifier
            .clipToBounds()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .onSizeChanged { size = it },
    ) {
        val image = bitmap
        if (image == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp))
        } else {
            Image(
                bitmap = image,
                contentDescription = stringResource(R.string.scan_photo_description),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(photo) {
                        detectTapGestures(onDoubleTap = { p ->
                            if (scale > PhotoZoom.MIN) zoomTo(PhotoZoom.MIN) else zoomTo(PhotoZoom.DOUBLE_TAP, centre(p))
                        })
                    }
                    .pointerInput(photo) {
                        detectTransformGestures { focus, pan, zoom, _ ->
                            val next = (scale * zoom).coerceIn(PhotoZoom.MIN, PhotoZoom.MAX)
                            offset = PhotoZoom.clamp(PhotoZoom.zoomAround(offset, centre(focus), scale, next) + pan, next, size)
                            scale = next
                        }
                    }
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
            FilledTonalIconButton(onClick = { zoomTo(scale * PhotoZoom.STEP) }, enabled = scale < PhotoZoom.MAX) {
                Icon(Icons.Filled.ZoomIn, stringResource(R.string.scan_zoom_in))
            }
            FilledTonalIconButton(onClick = { zoomTo(scale / PhotoZoom.STEP) }, enabled = scale > PhotoZoom.MIN) {
                Icon(Icons.Filled.ZoomOut, stringResource(R.string.scan_zoom_out))
            }
        }
    }
}
