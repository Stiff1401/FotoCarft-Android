package de.fotocarft.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import de.fotocarft.R

private const val MAX_ZOOM = 8f

/** The photo: two fingers zoom, one finger moves it, a double tap fits it again. [photo] identifies it. */
@Composable
fun PhotoView(bitmap: Bitmap, photo: Any?, modifier: Modifier = Modifier) {
    var zoom by remember(photo) { mutableFloatStateOf(1f) }
    var offset by remember(photo) { mutableStateOf(Offset.Zero) }

    // Keeps the view inside the zoomed area.
    fun limited(o: Offset, z: Float, size: IntSize): Offset {
        val x = size.width * (z - 1) / 2
        val y = size.height * (z - 1) / 2
        return Offset(o.x.coerceIn(-x, x), o.y.coerceIn(-y, y))
    }

    Box(
        modifier
            .clipToBounds()
            .pointerInput(photo) {
                detectTransformGestures { centroid, pan, change, _ ->
                    val next = (zoom * change).coerceIn(1f, MAX_ZOOM)
                    val fromCentre = centroid - Offset(size.width / 2f, size.height / 2f)
                    offset = limited(fromCentre - (fromCentre - offset) * (next / zoom) + pan, next, size)
                    zoom = next
                }
            }
            .pointerInput(photo) {
                detectTapGestures(onDoubleTap = {
                    zoom = 1f
                    offset = Offset.Zero
                })
            },
    ) {
        Image(
            bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.photo),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = offset.x
                translationY = offset.y
            },
        )
    }
}
