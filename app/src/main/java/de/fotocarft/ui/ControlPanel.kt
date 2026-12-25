package de.fotocarft.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.fotocarft.Editing
import de.fotocarft.R
import de.fotocarft.engine.Channel
import de.fotocarft.engine.Control
import de.fotocarft.engine.Crop
import de.fotocarft.engine.Edits
import de.fotocarft.engine.Geometry
import de.fotocarft.engine.LayerInfo
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class Tab(@param:StringRes val title: Int, val controls: List<Control> = emptyList()) {
    CROP(R.string.tab_crop),
    LIGHT(
        R.string.tab_light,
        listOf(Control.EXPOSURE, Control.BRIGHTNESS, Control.CONTRAST, Control.HIGHLIGHTS, Control.SHADOWS, Control.WHITES, Control.BLACKS),
    ),
    COLOR(R.string.tab_color, listOf(Control.TEMPERATURE, Control.TINT, Control.VIBRANCE, Control.SATURATION)),
    CURVE(R.string.tab_curve, listOf(Control.LEVELS_BLACK, Control.LEVELS_GAMMA, Control.LEVELS_WHITE)),
    DETAIL(
        R.string.tab_detail,
        listOf(Control.TEXTURE, Control.CLARITY, Control.DEHAZE, Control.SHARPEN, Control.SHARPEN_RADIUS, Control.NOISE, Control.COLOR_NOISE),
    ),
}

private val Control.label: Int
    get() = when (this) {
        Control.EXPOSURE -> R.string.exposure
        Control.BRIGHTNESS -> R.string.brightness
        Control.CONTRAST -> R.string.contrast
        Control.HIGHLIGHTS -> R.string.highlights
        Control.SHADOWS -> R.string.shadows
        Control.WHITES -> R.string.whites
        Control.BLACKS -> R.string.blacks
        Control.TEMPERATURE -> R.string.temperature
        Control.TINT -> R.string.tint
        Control.VIBRANCE -> R.string.vibrance
        Control.SATURATION -> R.string.saturation
        Control.LEVELS_BLACK -> R.string.levels_black
        Control.LEVELS_GAMMA -> R.string.levels_gamma
        Control.LEVELS_WHITE -> R.string.levels_white
        Control.TEXTURE -> R.string.texture
        Control.CLARITY -> R.string.clarity
        Control.DEHAZE -> R.string.dehaze
        Control.SHARPEN -> R.string.sharpen
        Control.SHARPEN_RADIUS -> R.string.sharpen_radius
        Control.NOISE -> R.string.noise
        Control.COLOR_NOISE -> R.string.color_noise
    }

/** A crop that keeps the whole photo is none. */
fun Edits.withCrop(crop: Crop) = copy(geometry = geometry.copy(crop = crop.takeIf { it != Crop.WHOLE }))

/** These edits without what [tab] changes. */
private fun Edits.reset(tab: Tab) = when (tab) {
    Tab.CROP -> copy(geometry = Geometry())
    Tab.CURVE -> with(look.without(tab.controls).copy(curves = emptyMap()))
    else -> with(look.without(tab.controls))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ControlPanel(
    photo: Editing,
    enabled: Boolean,
    fonts: List<String>,
    tools: Tools,
    tab: Tab,
    onTab: (Tab) -> Unit,
    ratio: Double?,
    onRatio: (Double?) -> Unit,
    actions: EditActions,
    onCompare: (Boolean) -> Unit,
    modifier: Modifier,
) {
    val background = MaterialTheme.colorScheme.surface
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable
    fun Title(@StringRes title: Int) = Text(stringResource(title), maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelMedium)

    Column(modifier.background(background)) {
        PrimaryTabRow(tools.area.ordinal, containerColor = background) {
            Area.entries.forEach {
                // The usual padding beside a tab's text would cut the longer names.
                Tab(it == tools.area, { tools.area = it }, enabled = enabled, unselectedContentColor = quiet) {
                    Box(Modifier.height(48.dp), Alignment.Center) { Title(it.title) }
                }
            }
        }
        if (tools.area == Area.ADJUST) {
            SecondaryTabRow(tab.ordinal, containerColor = background) {
                Tab.entries.forEach {
                    Tab(it == tab, { onTab(it) }, enabled = enabled, unselectedContentColor = quiet, text = { Title(it.title) })
                }
            }
        }
        // Each part starts at its top.
        key(tools.area, tab) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (tools.area) {
                    Area.ADJUST -> Adjustments(photo, enabled, tab, ratio, onRatio, actions)
                    Area.RETOUCH -> RetouchPanel(photo, enabled, tools)
                    Area.SELECT -> SelectPanel(photo, enabled, tools, actions, onEditSelection = {
                        tools.area = Area.ADJUST
                        onTab(Tab.LIGHT)
                    })
                    Area.LAYERS -> LayersPanel(photo, enabled, tools, actions)
                    Area.TEXT -> TextPanel(photo, enabled, tools, fonts, actions)
                }
            }
        }
        if (tools.area == Area.ADJUST) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    {
                        if (tab == Tab.CROP) onRatio(null)
                        actions.edit(photo.edits.reset(tab), false)
                    },
                    enabled = enabled && photo.edits.reset(tab) != photo.edits,
                ) { Text(stringResource(R.string.reset)) }
                if (tab != Tab.CROP) CompareButton(onCompare, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Adjustments(photo: Editing, enabled: Boolean, tab: Tab, ratio: Double?, onRatio: (Double?) -> Unit, actions: EditActions) {
    if (tab == Tab.CROP) return CropControls(photo, enabled, ratio, onRatio, actions)
    val layer = photo.layer
    val adjustable = enabled && layer?.kind == LayerInfo.Kind.PIXELS
    if (layer != null && photo.layers.list.size > 1) Text(stringResource(R.string.adjusts_layer, layer.name), color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (layer != null && layer.kind != LayerInfo.Kind.PIXELS) Hint(R.string.only_pixels)
    if (tab == Tab.LIGHT) Histogram(photo.picture.histogram, Modifier.fillMaxWidth().height(72.dp))
    if (tab == Tab.CURVE) {
        CurveControls(photo, adjustable, actions)
        Text(stringResource(R.string.levels), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
    }
    tab.controls.forEach { control ->
        LabelledSlider(
            stringResource(control.label), photo.edits[control], control.min, control.max, control.neutral, control.step, adjustable,
            { actions.edit(photo.edits.with(control, it), true) }, actions.dragEnded,
        )
    }
    if (tab == Tab.DETAIL) Hint(R.string.detail_hint)
}

@Composable
private fun CurveControls(photo: Editing, enabled: Boolean, actions: EditActions) {
    var channel by remember { mutableStateOf(Channel.ALL) }
    val titles = listOf(R.string.curve_all, R.string.curve_red, R.string.curve_green, R.string.curve_blue)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Channel.entries.forEach {
            FilterChip(it == channel, { channel = it }, { Text(stringResource(titles[it.ordinal]), color = it.color) })
        }
    }
    CurveEditor(
        channel, photo.edits.curve(channel), photo.picture.histogram, enabled,
        { points, dragging -> actions.edit(photo.edits.with(channel, points), dragging) },
    )
    Hint(R.string.curve_hint)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CropControls(photo: Editing, enabled: Boolean, ratio: Double?, onRatio: (Double?) -> Unit, actions: EditActions) {
    val geometry = photo.edits.geometry
    val crop = geometry.crop ?: Crop.WHOLE
    val limits = geometry.limits(photo.width, photo.height)
    fun apply(next: Geometry, dragging: Boolean = false) = actions.edit(photo.edits.copy(geometry = next), dragging)
    fun choose(next: Double?) {
        onRatio(next)
        if (next != null) actions.edit(photo.edits.withCrop(limits.withRatio(crop, next)), false)
    }

    Text(stringResource(R.string.ratio), style = MaterialTheme.typography.titleMedium)
    // Chosen as wide; a tall photo gets them tall.
    val tall = limits.ratio(crop) < 1
    val original = limits.width / limits.height
    val ratios = listOf("1:1" to 1.0, "5:4" to 5.0 / 4, "4:3" to 4.0 / 3, "3:2" to 3.0 / 2, "16:9" to 16.0 / 9)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(ratio == null, { choose(null) }, { Text(stringResource(R.string.ratio_free)) }, enabled = enabled)
        FilterChip(same(ratio, original), { choose(original) }, { Text(stringResource(R.string.ratio_original)) }, enabled = enabled)
        ratios.forEach { (name, value) ->
            FilterChip(
                same(ratio, value) || same(ratio, 1 / value), { choose(if (tall) 1 / value else value) }, { Text(name) }, enabled = enabled,
            )
        }
    }
    if (ratio != null && !same(ratio, 1.0)) {
        TextButton({ choose(1 / ratio) }, enabled = enabled) { Text(stringResource(R.string.swap_ratio)) }
    }

    // The frame before the slider moved: turning back gives it its size again.
    var before by remember { mutableStateOf<Crop?>(null) }
    LabelledSlider(
        stringResource(R.string.straighten), crop.angle.toFloat(), -Crop.MAX_ANGLE.toFloat(), Crop.MAX_ANGLE.toFloat(), 0f, 0.1f, enabled,
        {
            val start = before ?: crop.also { c -> before = c }
            apply(photo.edits.withCrop(limits.shrunk(start.copy(angle = (it * 10).roundToInt() / 10.0))).geometry, true)
        },
        {
            before = null
            actions.dragEnded()
        },
        unit = "°",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(
            {
                ratio?.let { onRatio(1 / it) }
                apply(geometry.turned())
            },
            Modifier.weight(1f), enabled,
        ) { Text(stringResource(R.string.turn)) }
        OutlinedButton({ apply(geometry.mirrored()) }, Modifier.weight(1f), enabled) { Text(stringResource(R.string.mirror)) }
    }
}

private fun same(a: Double?, b: Double) = a != null && abs(a - b) < 1e-6

@Composable
internal fun Hint(@StringRes text: Int) =
    Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

/** A slider with its name and value. A tap on the value sets it back to [neutral]. */
@Composable
internal fun LabelledSlider(
    name: String,
    value: Float,
    min: Float,
    max: Float,
    neutral: Float,
    step: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
    onEnd: () -> Unit,
    unit: String = "",
) {
    val change by rememberUpdatedState(onChange)
    val end by rememberUpdatedState(onEnd)
    // Fewer decimals than the step would hide that the value changed.
    val decimals = if (step >= 1f) 0 else if (step >= 0.1f) 1 else 2
    val text = String.format(Locale.GERMANY, "%.${decimals}f", value).let { if (neutral == 0f && min < 0 && value > 0) "+$it" else it } + unit
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f))
            Text(
                text,
                Modifier.widthIn(min = 56.dp).pointerInput(neutral, enabled) {
                    detectTapGestures {
                        if (enabled) {
                            change(neutral)
                            end()
                        }
                    }
                },
                color = if (value == neutral) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.End,
            )
        }
        Slider(
            value,
            { onChange(if (abs(it - neutral) < step / 2) neutral else ((it / step).roundToInt() * step).coerceIn(min, max)) },
            Modifier.height(36.dp).semantics { contentDescription = name },
            enabled,
            min..max,
            onValueChangeFinished = onEnd,
        )
    }
}

/** Shows the original while it is held down. */
@Composable
private fun CompareButton(onCompare: (Boolean) -> Unit, modifier: Modifier) {
    Text(
        stringResource(R.string.compare),
        modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(24.dp))
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    onCompare(true)
                    try {
                        tryAwaitRelease()
                    } finally {
                        onCompare(false)
                    }
                })
            }
            .padding(vertical = 12.dp),
        textAlign = TextAlign.Center,
    )
}
