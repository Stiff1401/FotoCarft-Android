package de.fotocarft.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.fotocarft.Editing
import de.fotocarft.R
import de.fotocarft.engine.Action
import de.fotocarft.engine.Brush
import de.fotocarft.engine.LayerInfo
import de.fotocarft.engine.Placing
import de.fotocarft.engine.SelectMode
import de.fotocarft.engine.Shape
import de.fotocarft.engine.Spot
import de.fotocarft.engine.TextStyle

private val COLORS = listOf(
    "#ffffff", "#b4b4b4", "#5a5a5a", "#000000", "#e53935", "#fb8c00", "#fdd835", "#43a047", "#00acc1", "#1e88e5", "#5e35b1", "#d81b60",
)

/** Names in the engine, in the order of the menu. */
private val BLEND_MODES = listOf(
    "Normal" to R.string.blend_normal, "Multiply" to R.string.blend_multiply, "Screen" to R.string.blend_screen,
    "Overlay" to R.string.blend_overlay, "Soft Light" to R.string.blend_soft_light, "Hard Light" to R.string.blend_hard_light,
    "Darken" to R.string.blend_darken, "Lighten" to R.string.blend_lighten, "Color Burn" to R.string.blend_color_burn,
    "Color Dodge" to R.string.blend_color_dodge, "Difference" to R.string.blend_difference, "Hue" to R.string.blend_hue,
    "Saturation" to R.string.blend_saturation, "Color" to R.string.blend_color, "Luminosity" to R.string.blend_luminosity,
)

@Composable
private fun Heading(@StringRes text: Int) = Text(stringResource(text), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choice(options: List<Pair<T, Int>>, chosen: T?, enabled: Boolean, onChoose: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, name) -> FilterChip(value == chosen, { onChoose(value) }, { Text(stringResource(name)) }, enabled = enabled) }
    }
}

@Composable
private fun Wide(@StringRes text: Int, enabled: Boolean, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth(), enabled) { Text(stringResource(text)) }

/** A slider in percent for a value from 0 to 1. */
@Composable
private fun Percent(@StringRes name: Int, value: Float, neutral: Float, enabled: Boolean, onEnd: () -> Unit = {}, min: Float = 0f, onChange: (Float) -> Unit) =
    LabelledSlider(stringResource(name), value * 100, min, 100f, neutral * 100, 1f, enabled, { onChange(it / 100) }, onEnd, unit = " %")

@Composable
private fun SizeSlider(tools: Tools, enabled: Boolean) =
    LabelledSlider(stringResource(R.string.brush_size), tools.size * 100, 0.2f, 20f, 3f, 0.1f, enabled, { tools.size = it / 100 }, {}, unit = " %")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Colors(chosen: String, enabled: Boolean, onChoose: (String) -> Unit) {
    val names = stringResource(R.string.color)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        COLORS.forEach { color ->
            val ring = if (color == chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Tools.parsed(color)).border(if (color == chosen) 4.dp else 1.dp, ring, CircleShape)
                    .clickable(enabled) { onChoose(color) }
                    .semantics {
                        contentDescription = "$names $color"
                        selected = color == chosen
                    },
            )
        }
    }
}

@Composable
fun RetouchPanel(photo: Editing, enabled: Boolean, tools: Tools) {
    val brush = tools.brush
    Choice(
        listOf(
            Brush.HEAL to R.string.brush_heal, Brush.REMOVE to R.string.brush_remove, Brush.CLONE to R.string.brush_clone,
            Brush.RED_EYE to R.string.brush_red_eye, Brush.PAINT to R.string.brush_paint, Brush.ERASE to R.string.brush_erase,
        ),
        brush, enabled,
    ) {
        if (it == Brush.CLONE && brush != it) tools.chooseSource()
        tools.brush = it
    }
    if (photo.layer?.kind != LayerInfo.Kind.PIXELS && brush != Brush.PAINT) Hint(R.string.only_pixels)
    Hint(
        when (brush) {
            Brush.HEAL -> R.string.hint_heal
            Brush.REMOVE -> R.string.hint_remove
            Brush.CLONE -> if (tools.choosingSource) R.string.hint_clone_source else R.string.hint_clone
            Brush.RED_EYE -> R.string.hint_red_eye
            Brush.PAINT -> R.string.hint_paint
            else -> R.string.hint_erase
        },
    )
    if (brush == Brush.CLONE) Wide(R.string.choose_source, enabled && !tools.choosingSource) { tools.chooseSource() }
    if (brush == Brush.RED_EYE) return
    SizeSlider(tools, enabled)
    Percent(R.string.hardness, tools.hardness, 0.6f, enabled) { tools.hardness = it }
    if (brush != Brush.REMOVE) Percent(R.string.opacity, tools.opacity, 1f, enabled, min = 1f) { tools.opacity = it }
    if (brush == Brush.PAINT) Colors(tools.color, enabled) { tools.color = it }
}

@Composable
fun SelectPanel(photo: Editing, enabled: Boolean, tools: Tools, actions: EditActions, onEditSelection: () -> Unit) {
    val pixels = photo.layer?.kind == LayerInfo.Kind.PIXELS
    val selected = enabled && photo.layers.selection
    fun act(action: Action) = actions.apply(action, null)

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((shape, name) in listOf(Shape.SUBJECT to R.string.shape_subject, Shape.SKY to R.string.shape_sky)) {
            Button({ act(Action.select(shape, emptyList(), SelectMode.REPLACE)) }, Modifier.weight(1f), enabled) { Text(stringResource(name)) }
        }
    }
    Choice(
        listOf(
            Shape.QUICK to R.string.shape_quick, Shape.WAND to R.string.shape_wand, Shape.LASSO to R.string.shape_lasso,
            Shape.RECT to R.string.shape_rect, Shape.ELLIPSE to R.string.shape_ellipse,
        ),
        tools.shape, enabled,
    ) { tools.shape = it }
    Choice(
        listOf(SelectMode.REPLACE to R.string.mode_new, SelectMode.ADD to R.string.mode_add, SelectMode.SUBTRACT to R.string.mode_subtract),
        tools.mode, enabled,
    ) { tools.mode = it }
    if (tools.shape == Shape.QUICK) SizeSlider(tools, enabled)
    if (tools.shape == Shape.WAND) Percent(R.string.tolerance, tools.tolerance, 0.12f, enabled) { tools.tolerance = it }
    Hint(if (photo.layers.selection) R.string.hint_selected else R.string.hint_select)
    if (!photo.layers.selection) return

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ act(Action.INVERT_SELECTION) }, Modifier.weight(1f), selected) { Text(stringResource(R.string.invert)) }
        OutlinedButton({ act(Action.DESELECT) }, Modifier.weight(1f), selected) { Text(stringResource(R.string.deselect)) }
    }
    LabelledSlider(stringResource(R.string.feather), tools.feather * 100, 0.1f, 5f, 0.5f, 0.1f, selected, { tools.feather = it / 100 }, {}, unit = " %")
    Wide(R.string.feather_apply, selected) { act(Action.feather(tools.feather)) }

    Heading(R.string.with_selection)
    Button(
        {
            act(Action.EDIT_SELECTION)
            onEditSelection()
        },
        Modifier.fillMaxWidth(), selected && pixels,
    ) { Text(stringResource(R.string.edit_selection)) }
    Wide(R.string.fill_from_around, selected && pixels) { act(Action.FILL_FROM_AROUND) }
    Wide(R.string.copy_selection, selected && pixels) { act(Action.COPY_SELECTION) }
    Wide(R.string.selection_to_mask, selected && photo.layer?.mask == false) { act(Action.ADD_MASK) }
    Wide(R.string.clear_selection, selected && pixels) { act(Action.CLEAR) }
}

@Composable
private fun Tool(@DrawableRes icon: Int, @StringRes name: Int, enabled: Boolean, onClick: () -> Unit) =
    IconButton(onClick, enabled = enabled) { Icon(painterResource(icon), stringResource(name)) }

@Composable
fun LayersPanel(photo: Editing, enabled: Boolean, tools: Tools, actions: EditActions) {
    fun act(action: Action) = actions.apply(action, null)
    val layer = photo.layer
    val placing = tools.placing
    // Something else was chosen, undone or removed.
    LaunchedEffect(photo.edits.layer, layer?.mask) { if (layer?.mask != true) tools.maskBrush = null }
    LaunchedEffect(photo.edits.layer, photo.edits.revision) { tools.placing = null }
    val free = enabled && placing == null

    var adding by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Box {
            Tool(R.drawable.ic_add, R.string.add, free) { adding = true }
            DropdownMenu(adding, { adding = false }) {
                val choices = listOf<Pair<Int, () -> Unit>>(
                    R.string.add_picture to actions.addPicture,
                    R.string.add_empty to { act(Action.ADD_LAYER) },
                    R.string.add_color to { act(Action.fill(tools.color)) },
                )
                choices.forEach { (name, action) ->
                    DropdownMenuItem({ Text(stringResource(name)) }, {
                        adding = false
                        action()
                    })
                }
            }
        }
        val index = photo.layers.list.indexOfFirst { it.id == layer?.id }
        val above = photo.layers.list.take(maxOf(index, 0)).any { it.depth == layer?.depth }
        val below = photo.layers.list.drop(index + 1).filter { it.depth == layer?.depth }
        Tool(R.drawable.ic_copy, R.string.duplicate, free && layer != null) { act(Action.DUPLICATE) }
        Tool(R.drawable.ic_up, R.string.raise, free && layer?.background == false && above) { act(Action.RAISE) }
        Tool(R.drawable.ic_down, R.string.lower, free && below.any { !it.background }) { act(Action.LOWER) }
        Tool(R.drawable.ic_merge, R.string.merge_down, free && below.isNotEmpty()) { act(Action.MERGE_DOWN) }
        Tool(R.drawable.ic_delete, R.string.delete_layer, free && photo.layers.list.size > 1 && layer != null) { act(Action.DELETE) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        photo.layers.list.forEach { LayerRow(it, photo, free, actions) }
    }
    if (layer == null) return

    Heading(R.string.layer_look)
    var opacity by remember(photo.edits, layer.opacity) { mutableStateOf(layer.opacity) }
    Percent(R.string.opacity, opacity, 1f, free, onEnd = { if (opacity != layer.opacity) act(Action.opacity(opacity)) }) {
        opacity = it
        actions.attempt(Action.opacity(it))
    }
    BlendMenu(layer, free, ::act)

    if (layer.kind == LayerInfo.Kind.PIXELS || layer.kind == LayerInfo.Kind.TEXT) {
        Heading(R.string.placing)
        if (placing == null) {
            Wide(R.string.move_layer, enabled) {
                tools.maskBrush = null
                tools.placing = Placing()
            }
        } else {
            fun place(next: Placing) {
                tools.placing = next
                actions.attempt(Action.transform(next))
            }
            Hint(R.string.hint_move)
            LabelledSlider(stringResource(R.string.scale), placing.scale * 100, 5f, 300f, 100f, 1f, enabled, { place(placing.copy(scale = it / 100)) }, {}, unit = " %")
            LabelledSlider(stringResource(R.string.angle), placing.angle, -180f, 180f, 0f, 1f, enabled, { place(placing.copy(angle = it)) }, {}, unit = "°")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    {
                        tools.placing = null
                        actions.attempt(null)
                    },
                    Modifier.weight(1f), enabled,
                ) { Text(stringResource(R.string.cancel)) }
                Button(
                    {
                        tools.placing = null
                        if (placing != Placing()) act(Action.transform(placing))
                    },
                    Modifier.weight(1f), enabled,
                ) { Text(stringResource(R.string.apply)) }
            }
        }
    }

    Heading(R.string.mask)
    if (!layer.mask) {
        Hint(R.string.hint_mask)
        Wide(R.string.add_mask, free) {
            act(Action.ADD_MASK)
            tools.maskBrush = Brush.HIDE
        }
        return
    }
    Choice(listOf(Brush.HIDE to R.string.mask_hide, Brush.SHOW to R.string.mask_show), tools.maskBrush, free) {
        tools.maskBrush = if (tools.maskBrush == it) null else it
    }
    if (tools.maskBrush != null) {
        SizeSlider(tools, free)
        Percent(R.string.hardness, tools.hardness, 0.6f, free) { tools.hardness = it }
        Percent(R.string.opacity_brush, tools.opacity, 1f, free, min = 1f) { tools.opacity = it }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ act(Action.INVERT_MASK) }, Modifier.weight(1f), free) { Text(stringResource(R.string.invert)) }
        OutlinedButton({ act(Action.DELETE_MASK) }, Modifier.weight(1f), free) { Text(stringResource(R.string.delete_mask)) }
    }
}

@Composable
private fun LayerRow(layer: LayerInfo, photo: Editing, enabled: Boolean, actions: EditActions) {
    val chosen = layer.id == photo.edits.layer
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp * layer.depth).clip(RoundedCornerShape(8.dp))
            .background(if (chosen) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
            .clickable(enabled) { if (!chosen) actions.chooseLayer(layer.id) }
            .semantics { selected = chosen }
            .padding(end = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            {
                actions.chooseLayer(layer.id)
                actions.apply(Action.visible(!layer.visible), null)
            },
            enabled = enabled,
        ) {
            Icon(
                painterResource(R.drawable.ic_visible), stringResource(if (layer.visible) R.string.hide_layer else R.string.show_layer, layer.name),
                Modifier.alpha(if (layer.visible) 1f else 0.25f),
            )
        }
        Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp))) {
            photo.thumbnails[layer.id]?.let {
                Image(remember(it) { it.asImageBitmap() }, null, Modifier.size(48.dp).padding(2.dp), contentScale = ContentScale.Fit)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(if (layer.background) stringResource(R.string.background) else layer.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val notes = listOfNotNull(
                R.string.mask.takeIf { layer.mask },
                R.string.has_look.takeIf { layer.id in photo.edits.looks },
            ).map { stringResource(it) }
            if (notes.isNotEmpty()) {
                Text(notes.joinToString(", "), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun BlendMenu(layer: LayerInfo, enabled: Boolean, act: (Action) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = BLEND_MODES.find { it.first == layer.blend }?.let { stringResource(it.second) } ?: layer.blend
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.blend_mode), Modifier.weight(1f))
        Box {
            OutlinedButton({ open = true }, enabled = enabled) { Text(name) }
            DropdownMenu(open, { open = false }) {
                BLEND_MODES.forEach { (mode, title) ->
                    DropdownMenuItem({ Text(stringResource(title)) }, {
                        open = false
                        if (mode != layer.blend) act(Action.blend(mode))
                    })
                }
            }
        }
    }
}

@Composable
fun TextPanel(photo: Editing, enabled: Boolean, tools: Tools, fonts: List<String>, actions: EditActions) {
    val layer = photo.layer?.takeIf { it.kind == LayerInfo.Kind.TEXT }
    val shownStyle = layer?.style
    if (layer == null || shownStyle == null) {
        OutlinedTextField(tools.text, { tools.text = it }, Modifier.fillMaxWidth(), enabled, label = { Text(stringResource(R.string.text)) }, minLines = 2)
        StyleControls(tools.style, fonts, enabled, {}) { style, _ -> tools.style = style }
        Button(
            {
                actions.apply(Action.addText(tools.text, Spot(0.5f, 0.5f), tools.style), null)
                tools.text = ""
            },
            Modifier.fillMaxWidth(), enabled && tools.text.isNotBlank(),
        ) { Text(stringResource(R.string.add_text)) }
        return
    }
    // Shown at once; taken when the finger lifts, or with the button after typing.
    var text by remember(layer.id, layer.text) { mutableStateOf(layer.text.orEmpty()) }
    var style by remember(layer.id, shownStyle) { mutableStateOf(shownStyle) }
    Hint(R.string.hint_text)
    OutlinedTextField(
        text,
        {
            text = it
            actions.attempt(if (it.isBlank()) null else Action.editText(it, style))
        },
        Modifier.fillMaxWidth(), enabled, label = { Text(stringResource(R.string.text)) }, minLines = 2,
    )
    if (text != layer.text) {
        Button({ actions.apply(Action.editText(text, style), null) }, Modifier.fillMaxWidth(), enabled && text.isNotBlank()) { Text(stringResource(R.string.apply)) }
    }
    StyleControls(style, fonts, enabled && text.isNotBlank(), { actions.apply(Action.editText(text, style), null) }) { next, dragging ->
        style = next
        val action = Action.editText(text, next)
        if (dragging) actions.attempt(action) else actions.apply(action, null)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StyleControls(style: TextStyle, fonts: List<String>, enabled: Boolean, onEnd: () -> Unit, onChange: (TextStyle, dragging: Boolean) -> Unit) {
    LabelledSlider(stringResource(R.string.text_size), style.size * 100, 1f, 60f, 10f, 0.5f, enabled, { onChange(style.copy(size = it / 100), true) }, onEnd, unit = " %")
    Colors(style.color, enabled) { onChange(style.copy(color = it), false) }
    Choice(
        listOf("left" to R.string.align_left, "center" to R.string.align_center, "right" to R.string.align_right),
        style.align, enabled,
    ) { onChange(style.copy(align = it), false) }
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.font), Modifier.weight(1f))
        Box {
            OutlinedButton({ open = true }, enabled = enabled) { Text(style.font) }
            DropdownMenu(open, { open = false }) {
                fonts.forEach { font ->
                    DropdownMenuItem({ Text(font) }, {
                        open = false
                        onChange(style.copy(font = font), false)
                    })
                }
            }
        }
    }
}
