package de.fotocarft.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.fotocarft.R
import de.fotocarft.engine.Crop
import de.fotocarft.engine.CropLimits
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Where the photo and the frame lie on screen. The photo turns around its own centre. */
private class CropLayout(view: Size, private val photo: Size, margin: Float, private val crop: Crop) {
    private val scale = min((view.width - 2 * margin) / photo.width, (view.height - 2 * margin) / photo.height).coerceAtLeast(0.01f)
    val centre = Offset(view.width / 2, view.height / 2)
    val drawn = Size(photo.width * scale, photo.height * scale)

    val frame: Rect
        get() {
            val a = Math.toRadians(crop.angle)
            val x = (crop.x - 0.5) * drawn.width
            val y = (crop.y - 0.5) * drawn.height
            val middle = centre + Offset((x * cos(a) - y * sin(a)).toFloat(), (x * sin(a) + y * cos(a)).toFloat())
            val half = Size((crop.width * drawn.width / 2).toFloat(), (crop.height * drawn.height / 2).toFloat())
            return Rect(middle.x - half.width, middle.y - half.height, middle.x + half.width, middle.y + half.height)
        }
}

/**
 * The whole photo with a frame to drag. [limits] are those of the full-size photo: the rounded size
 * of [photo] would let a frame that fits seem not to. With a [ratio] of width to height, the frame
 * keeps it.
 */
@Composable
fun CropView(
    photo: Bitmap,
    crop: Crop,
    limits: CropLimits,
    ratio: Double?,
    onChange: (Crop, dragging: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val image = remember(photo) { photo.asImageBitmap() }
    val current by rememberUpdatedState(crop)
    val change by rememberUpdatedState(onChange)
    val keep by rememberUpdatedState(ratio)
    val name = stringResource(R.string.crop_frame)
    val size = Size(photo.width.toFloat(), photo.height.toFloat())

    Canvas(
        modifier
            .clipToBounds()
            .semantics { contentDescription = name }
            .pointerInput(size) { dragFrame(size, limits, { current }, { keep }) { c, dragging -> change(c, dragging) } },
    ) {
        val layout = CropLayout(this.size, size, MARGIN.toPx(), crop)
        rotate(crop.angle.toFloat(), layout.centre) {
            val corner = layout.centre - Offset(layout.drawn.width / 2, layout.drawn.height / 2)
            drawImage(
                image,
                dstOffset = IntOffset(corner.x.toInt(), corner.y.toInt()),
                dstSize = IntSize(layout.drawn.width.toInt(), layout.drawn.height.toInt()),
                filterQuality = FilterQuality.Medium,
            )
        }
        val frame = layout.frame
        drawPath(
            Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, this@Canvas.size))
                addRect(frame)
            },
            Color(0xB017181A),
        )
        for (i in 1..2) {
            val (x, y) = frame.left + frame.width * i / 3 to frame.top + frame.height * i / 3
            drawLine(Color(0x80FFFFFF), Offset(x, frame.top), Offset(x, frame.bottom))
            drawLine(Color(0x80FFFFFF), Offset(frame.left, y), Offset(frame.right, y))
        }
        drawRect(Color.White, frame.topLeft, frame.size, style = Stroke(1.5.dp.toPx()))
        // Handles: a short bar on each side and an angle in each corner.
        val length = min(24.dp.toPx(), min(frame.width, frame.height) / 3)
        val thick = 4.dp.toPx()
        for ((x, inX) in listOf(frame.left to 1f, frame.right to -1f)) for ((y, inY) in listOf(frame.top to 1f, frame.bottom to -1f)) {
            drawLine(Color.White, Offset(x, y), Offset(x + inX * length, y), thick)
            drawLine(Color.White, Offset(x, y), Offset(x, y + inY * length), thick)
        }
        for (x in listOf(frame.left, frame.right)) drawLine(Color.White, Offset(x, frame.center.y - length / 2), Offset(x, frame.center.y + length / 2), thick)
        for (y in listOf(frame.top, frame.bottom)) drawLine(Color.White, Offset(frame.center.x - length / 2, y), Offset(frame.center.x + length / 2, y), thick)
    }
}

private val MARGIN = 32.dp

private suspend fun PointerInputScope.dragFrame(photo: Size, limits: CropLimits, crop: () -> Crop, ratio: () -> Double?, onChange: (Crop, Boolean) -> Unit) {
    val reach = 28.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown()
        val start = crop()
        val layout = CropLayout(Size(size.width.toFloat(), size.height.toFloat()), photo, MARGIN.toPx(), start)
        val frame = layout.frame
        if (!frame.inflate(reach).contains(down.position)) return@awaitEachGesture
        fun side(at: Float, low: Float, high: Float) = when {
            min(abs(at - low), abs(at - high)) > min(reach, (high - low) / 3) && at in low..high -> 0
            abs(at - low) < abs(at - high) -> -1
            else -> 1
        }
        val sideX = side(down.position.x, frame.left, frame.right)
        val sideY = side(down.position.y, frame.top, frame.bottom)
        down.consume()
        var last: Crop? = null
        // Counted from where the drag began, so that the frame returns with the finger.
        drag(down.id) { pointer ->
            val by = pointer.position - down.position
            val (dx, dy) = by.x / layout.drawn.width * limits.width to by.y / layout.drawn.height * limits.height
            val next = if (sideX == 0 && sideY == 0) limits.moved(start, dx, dy) else limits.resized(start, sideX, sideY, dx, dy, ratio())
            last = next
            onChange(next, true)
            pointer.consume()
        }
        last?.let { onChange(it, false) }
    }
}
