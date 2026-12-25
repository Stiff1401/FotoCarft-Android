package de.fotocarft.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.fotocarft.Mark
import de.fotocarft.R
import de.fotocarft.engine.Spot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MAX_ZOOM = 16f

/** What one finger does on the photo. */
class CanvasTool(
    val draws: Draws,
    /** The width of a stroke, as a fraction of the photo's longest side. */
    val size: Float = 0f,
    val color: Color = Color.White,
    /** The finger moved by this fraction of the photo since it came down. */
    val onDrag: (Spot) -> Unit = {},
    /** The finger was lifted after this. */
    val onDone: (List<Spot>) -> Unit,
) {
    enum class Draws { STROKE, OUTLINE, RECTANGLE, ELLIPSE, POINT, NOTHING }
}

/** Where the photo lies on screen. */
private class PhotoLayout(view: Size, photo: IntSize, zoom: Float, offset: Offset) {
    private val fit = min(view.width / photo.width, view.height / photo.height)
    val size = Size(photo.width * fit * zoom, photo.height * fit * zoom)
    val corner = Offset((view.width - size.width) / 2, (view.height - size.height) / 2) + offset

    fun spot(at: Offset) = Spot((at.x - corner.x) / size.width, (at.y - corner.y) / size.height)
    fun place(spot: Spot) = Offset(corner.x + spot.x * size.width, corner.y + spot.y * size.height)
    fun length(fraction: Float) = fraction * max(size.width, size.height)
}

/**
 * The photo: two fingers zoom and move it. One finger uses [tool]; without one it moves the photo,
 * and a double tap fits it again. [photo] identifies what is shown: another one starts unzoomed.
 */
@Composable
fun PhotoView(
    bitmap: Bitmap,
    photo: Any?,
    modifier: Modifier = Modifier,
    overlay: Bitmap? = null,
    marks: List<Mark> = emptyList(),
    /** A place to point out, such as where the clone stamp copies from. */
    source: Spot? = null,
    tool: CanvasTool? = null,
) {
    var zoom by remember(photo) { mutableFloatStateOf(1f) }
    var offset by remember(photo) { mutableStateOf(Offset.Zero) }
    var stroke by remember(photo) { mutableStateOf(emptyList<Spot>()) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val cover = remember(overlay) { overlay?.asImageBitmap() }
    val current by rememberUpdatedState(tool)
    val shape by rememberUpdatedState(IntSize(bitmap.width, bitmap.height))
    val name = stringResource(R.string.photo)

    // Keeps the view inside the zoomed area.
    fun limited(o: Offset, z: Float, size: IntSize): Offset {
        val x = size.width * (z - 1) / 2
        val y = size.height * (z - 1) / 2
        return Offset(o.x.coerceIn(-x, x), o.y.coerceIn(-y, y))
    }

    Canvas(
        modifier
            .clipToBounds()
            .semantics { contentDescription = name }
            .pointerInput(photo) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val using = current
                    val layout = PhotoLayout(Size(size.width.toFloat(), size.height.toFloat()), shape, zoom, offset)
                    val start = layout.spot(down.position)
                    var drawing = using != null
                    if (drawing) stroke = listOf(start)
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        // A second finger means zooming: what was drawn so far was not meant.
                        if (drawing && pressed.size > 1) {
                            drawing = false
                            stroke = emptyList()
                            using?.onDrag?.invoke(Spot(0f, 0f))
                        }
                        if (pressed.isEmpty()) break
                        if (drawing) {
                            val change = pressed[0]
                            if (change.positionChanged()) {
                                val at = change.historical.map { layout.spot(it.position) } + layout.spot(change.position)
                                stroke = stroke + at
                                using?.onDrag?.invoke(Spot(at.last().x - start.x, at.last().y - start.y))
                            }
                        } else if (event.calculateCentroidSize() > 0 || using == null) {
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (centroid != Offset.Unspecified) {
                                val next = (zoom * event.calculateZoom()).coerceIn(1f, MAX_ZOOM)
                                val fromCentre = centroid - Offset(size.width / 2f, size.height / 2f)
                                offset = limited(fromCentre - (fromCentre - offset) * (next / zoom) + event.calculatePan(), next, size)
                                zoom = next
                            }
                        }
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                    if (drawing) using?.onDone?.invoke(stroke)
                    stroke = emptyList()
                }
            }
            .pointerInput(photo, tool == null) {
                if (tool == null) {
                    detectTapGestures(onDoubleTap = {
                        zoom = 1f
                        offset = Offset.Zero
                    })
                }
            },
    ) {
        val layout = PhotoLayout(size, IntSize(bitmap.width, bitmap.height), zoom, offset)
        picture(image, layout)
        cover?.let { picture(it, layout) }
        marks.forEach { line(layout, it.points, it.size, Color(it.color)) }
        if (tool != null && stroke.isNotEmpty()) preview(layout, tool, stroke)
        source?.let {
            val at = layout.place(it)
            val arm = 12.dp.toPx()
            for ((color, width) in listOf(Color.Black to 4.dp.toPx(), Color.White to 2.dp.toPx())) {
                drawLine(color, at - Offset(arm, 0f), at + Offset(arm, 0f), width)
                drawLine(color, at - Offset(0f, arm), at + Offset(0f, arm), width)
            }
        }
    }
}

private fun DrawScope.picture(image: ImageBitmap, layout: PhotoLayout) = drawImage(
    image,
    dstOffset = IntOffset(layout.corner.x.roundToInt(), layout.corner.y.roundToInt()),
    dstSize = IntSize(layout.size.width.roundToInt(), layout.size.height.roundToInt()),
    filterQuality = FilterQuality.Medium,
)

private fun path(layout: PhotoLayout, spots: List<Spot>) = Path().apply {
    spots.forEachIndexed { i, spot ->
        val at = layout.place(spot)
        if (i == 0) moveTo(at.x, at.y) else lineTo(at.x, at.y)
    }
}

private fun DrawScope.line(layout: PhotoLayout, spots: List<Spot>, size: Float, color: Color) {
    val width = layout.length(size)
    if (spots.distinct().size == 1) drawCircle(color, width / 2, layout.place(spots[0]))
    else drawPath(path(layout, spots), color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.preview(layout: PhotoLayout, tool: CanvasTool, spots: List<Spot>) {
    val dashes = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))
    fun outlined(draw: (Color, Stroke) -> Unit) {
        draw(Color.Black, Stroke(2.dp.toPx()))
        draw(Color.White, Stroke(2.dp.toPx(), pathEffect = dashes))
    }
    val frame = layout.place(spots.first()).let { a ->
        val b = layout.place(spots.last())
        Rect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
    }
    when (tool.draws) {
        CanvasTool.Draws.STROKE -> {
            line(layout, spots, tool.size, tool.color)
            drawCircle(Color.White, layout.length(tool.size) / 2, layout.place(spots.last()), style = Stroke(1.5.dp.toPx()))
        }
        CanvasTool.Draws.OUTLINE -> outlined { color, stroke -> drawPath(path(layout, spots), color, style = stroke) }
        CanvasTool.Draws.RECTANGLE -> outlined { color, stroke -> drawRect(color, frame.topLeft, frame.size, style = stroke) }
        CanvasTool.Draws.ELLIPSE -> outlined { color, stroke -> drawOval(color, frame.topLeft, frame.size, style = stroke) }
        CanvasTool.Draws.POINT -> drawCircle(Color.White, 10.dp.toPx(), layout.place(spots.last()), style = Stroke(2.dp.toPx()))
        CanvasTool.Draws.NOTHING -> {}
    }
}
