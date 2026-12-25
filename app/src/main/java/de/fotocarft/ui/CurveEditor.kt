package de.fotocarft.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.fotocarft.R
import de.fotocarft.engine.Channel
import de.fotocarft.engine.CurvePoint
import de.fotocarft.engine.curveOutputs
import kotlin.math.roundToInt

/** Most points the engine takes. */
private const val MAX_POINTS = 16

/** Fewest levels between two points. */
private const val GAP = 4f

val Channel.color: Color
    get() = when (this) {
        Channel.ALL -> Color(0xFFE6E6E6)
        Channel.RED -> Color(0xFFFF6B60)
        Channel.GREEN -> Color(0xFF5DD27A)
        Channel.BLUE -> Color(0xFF6AA5FF)
    }

/** [points] with one more at ([input], [output]) and its index, or null where there is no room. */
internal fun withPoint(points: List<CurvePoint>, input: Float, output: Float): Pair<List<CurvePoint>, Int>? {
    if (points.size >= MAX_POINTS || points.any { kotlin.math.abs(it.input - input) < GAP }) return null
    val index = points.count { it.input < input }
    return points.toMutableList().apply { add(index, CurvePoint(input, output)) } to index
}

/** [points] with the one at [index] moved, between its neighbours and inside the square. */
internal fun withPointMoved(points: List<CurvePoint>, index: Int, input: Float, output: Float): List<CurvePoint> {
    val low = if (index == 0) 0f else points[index - 1].input + GAP
    val high = if (index == points.lastIndex) 255f else points[index + 1].input - GAP
    val moved = CurvePoint(input.roundToInt().toFloat().coerceIn(low, high), output.roundToInt().toFloat().coerceIn(0f, 255f))
    return points.toMutableList().apply { set(index, moved) }
}

/** The curve of one channel over the photo's histogram. */
@Composable
fun CurveEditor(
    channel: Channel,
    points: List<CurvePoint>,
    histogram: IntArray,
    enabled: Boolean,
    onChange: (List<CurvePoint>, dragging: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current by rememberUpdatedState(points)
    val change by rememberUpdatedState(onChange)
    val name = stringResource(R.string.tab_curve)

    fun CurvePoint.on(size: IntSize) = Offset(input / 255 * size.width, (1 - output / 255) * size.height)
    fun input(o: Offset, size: IntSize) = o.x / size.width * 255
    fun output(o: Offset, size: IntSize) = (1 - o.y / size.height) * 255

    Canvas(
        modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .semantics { contentDescription = name }
            .pointerInput(channel, enabled) {
                if (!enabled) return@pointerInput
                val reach = 24.dp.toPx()
                awaitEachGesture {
                    // The double-tap detector below has consumed the event already.
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var line = current
                    val nearest = line.indices.minBy { (line[it].on(size) - down.position).getDistance() }
                    val index = if ((line[nearest].on(size) - down.position).getDistance() <= reach) {
                        nearest
                    } else {
                        val added = withPoint(line, input(down.position, size).roundToInt().toFloat().coerceIn(0f, 255f), output(down.position, size))
                            ?: return@awaitEachGesture
                        line = withPointMoved(added.first, added.second, added.first[added.second].input, added.first[added.second].output)
                        change(line, true)
                        added.second
                    }
                    down.consume()
                    // The point keeps its distance to the finger, so that it does not jump there.
                    val grip = line[index].on(size) - down.position
                    val before = line
                    drag(down.id) { pointer ->
                        val to = pointer.position + grip
                        line = withPointMoved(before, index, input(to, size), output(to, size))
                        change(line, true)
                        pointer.consume()
                    }
                    change(line, false)
                }
            }
            .pointerInput(channel, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onDoubleTap = { at ->
                    val line = current
                    val index = line.indices.minBy { (line[it].on(size) - at).getDistance() }
                    if (index in 1 until line.lastIndex && (line[index].on(size) - at).getDistance() <= 24.dp.toPx()) {
                        change(line.toMutableList().apply { removeAt(index) }, false)
                    }
                })
            },
    ) {
        val grid = Color(0xFF3A3B3F)
        drawRect(Color(0xFF17181A))
        for (i in 1..3) {
            drawLine(grid, Offset(size.width * i / 4, 0f), Offset(size.width * i / 4, size.height))
            drawLine(grid, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4))
        }
        drawHistogram(histogram, if (channel == Channel.ALL) Channel.entries.drop(1) else listOf(channel), alpha = 0.35f)
        drawLine(grid, Offset(0f, size.height), Offset(size.width, 0f), 2f)
        val outputs = curveOutputs(points)
        val path = Path()
        outputs.forEachIndexed { i, out ->
            val (x, y) = i / 255f * size.width to (1 - out / 255) * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, channel.color, style = Stroke(2.5.dp.toPx()))
        for (p in points) {
            val at = Offset(p.input / 255 * size.width, (1 - p.output / 255) * size.height)
            drawCircle(Color(0xFF17181A), 8.dp.toPx(), at)
            drawCircle(channel.color, 6.dp.toPx(), at)
        }
    }
}

@Composable
fun Histogram(histogram: IntArray, modifier: Modifier = Modifier) {
    val name = stringResource(R.string.histogram)
    Canvas(modifier.semantics { contentDescription = name }) { drawHistogram(histogram, Channel.entries.drop(1), alpha = 0.6f) }
}

private fun DrawScope.drawHistogram(histogram: IntArray, channels: List<Channel>, alpha: Float) {
    // The ends often hold spikes of clipped tones, which would flatten all the rest.
    val top = channels.maxOf { c -> (1..254).maxOf { histogram[(c.ordinal - 1) * 256 + it] } }.coerceAtLeast(1) * 1.05f
    for (c in channels) {
        val path = Path().apply {
            moveTo(0f, size.height)
            for (i in 0..255) {
                lineTo(i / 255f * size.width, size.height * (1 - (histogram[(c.ordinal - 1) * 256 + i] / top).coerceAtMost(1f)))
            }
            lineTo(size.width, size.height)
            close()
        }
        drawPath(path, c.color, alpha, blendMode = BlendMode.Screen)
    }
}
