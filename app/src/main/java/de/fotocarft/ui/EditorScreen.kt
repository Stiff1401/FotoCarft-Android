package de.fotocarft.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.fotocarft.EditorState
import de.fotocarft.EditorViewModel
import de.fotocarft.R
import de.fotocarft.engine.Adjustments
import kotlin.math.roundToInt

@Composable
fun EditorScreen(model: EditorViewModel, incoming: Uri?, onIncomingTaken: () -> Unit) {
    val state by model.state.collectAsState()
    val activity = LocalActivity.current
    val snackbar = remember { SnackbarHostState() }
    // What to do once the person agrees to lose unsaved changes.
    var discarding by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun leavePhoto(action: () -> Unit) = if (state.unsaved) discarding = action else action()

    val gallery = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> uri?.let(model::open) }
    val document = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let(model::open) }

    LaunchedEffect(incoming, state.busy) {
        if (incoming != null && state.busy == null) {
            onIncomingTaken()
            leavePhoto { model.open(incoming) }
        }
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            model.messageShown()
        }
    }
    BackHandler(state.unsaved) { discarding = { activity?.finish() } }

    EditorContent(
        state = state,
        snackbar = snackbar,
        onGallery = { leavePhoto { gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) } },
        // RAW and PSD files often have no image type, so every file can be chosen.
        onFile = { leavePhoto { document.launch(arrayOf("*/*")) } },
        onSave = model::save,
        onAdjust = model::adjust,
    )

    discarding?.let { action ->
        AlertDialog(
            onDismissRequest = { discarding = null },
            title = { Text(stringResource(R.string.discard_title)) },
            text = { Text(stringResource(R.string.discard_text)) },
            confirmButton = {
                TextButton({
                    discarding = null
                    action()
                }) { Text(stringResource(R.string.discard)) }
            },
            dismissButton = { TextButton({ discarding = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
fun EditorContent(
    state: EditorState,
    snackbar: SnackbarHostState,
    onGallery: () -> Unit,
    onFile: () -> Unit,
    onSave: (String) -> Unit,
    onAdjust: (Adjustments) -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.safeDrawingPadding()) {
            if (state.hasPhoto) {
                Column {
                    TopBar(state, onGallery, onFile, onSave)
                    Workspace(state, onAdjust)
                }
            } else {
                StartScreen(state.busy == null, onGallery, onFile)
            }
            state.busy?.let { BusyOverlay(stringResource(it)) }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun StartScreen(enabled: Boolean, onGallery: () -> Unit, onFile: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.open_photo), style = MaterialTheme.typography.headlineMedium)
        Text(
            stringResource(R.string.start_hint),
            Modifier.widthIn(max = 420.dp).padding(bottom = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onGallery, enabled = enabled) { Text(stringResource(R.string.open_gallery)) }
        OutlinedButton(onFile, enabled = enabled) { Text(stringResource(R.string.open_file)) }
    }
}

@Composable
private fun TopBar(state: EditorState, onGallery: () -> Unit, onFile: () -> Unit, onSave: (String) -> Unit) {
    val enabled = state.busy == null
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MenuButton(
            R.string.open, enabled, primary = false,
            listOf(R.string.open_gallery to onGallery, R.string.open_file to onFile),
        )
        Column(Modifier.weight(1f)) {
            Text(state.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(
                "${state.width} × ${state.height}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        MenuButton(
            R.string.save, enabled, primary = true,
            listOf(R.string.save_jpg to { onSave("jpg") }, R.string.save_png to { onSave("png") }),
        )
    }
}

@Composable
private fun MenuButton(label: Int, enabled: Boolean, primary: Boolean, items: List<Pair<Int, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        if (primary) {
            Button({ open = true }, enabled = enabled) { Text(stringResource(label)) }
        } else {
            OutlinedButton({ open = true }, enabled = enabled) { Text(stringResource(label)) }
        }
        DropdownMenu(open, { open = false }) {
            items.forEach { (text, action) ->
                DropdownMenuItem({ Text(stringResource(text)) }, {
                    open = false
                    action()
                })
            }
        }
    }
}

/** The photo with its controls: beside it on a wide screen, below it on a tall one. */
@Composable
private fun Workspace(state: EditorState, onAdjust: (Adjustments) -> Unit) {
    var comparing by remember { mutableStateOf(false) }
    val shown = (if (comparing) state.original else state.preview) ?: return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) {
            Row {
                PhotoView(shown, state.original, Modifier.weight(1f).fillMaxHeight().padding(8.dp))
                Controls(state, onAdjust, { comparing = it }, Modifier.width(340.dp).fillMaxHeight())
            }
        } else {
            Column {
                PhotoView(shown, state.original, Modifier.weight(1f).fillMaxWidth().padding(8.dp))
                Controls(state, onAdjust, { comparing = it }, Modifier.fillMaxWidth().heightIn(max = 340.dp))
            }
        }
    }
}

@Composable
private fun Controls(state: EditorState, onAdjust: (Adjustments) -> Unit, onCompare: (Boolean) -> Unit, modifier: Modifier) {
    val a = state.adjustments
    val enabled = state.busy == null
    Column(
        modifier.background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.light), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            TextButton({ onAdjust(Adjustments()) }, enabled = enabled && a != Adjustments()) { Text(stringResource(R.string.reset)) }
        }
        Adjustment(R.string.brightness, a.brightness, Adjustments.BRIGHTNESS, enabled) { onAdjust(a.copy(brightness = it)) }
        Adjustment(R.string.contrast, a.contrast, Adjustments.CONTRAST, enabled) { onAdjust(a.copy(contrast = it)) }
        CompareButton(onCompare)
    }
}

@Composable
private fun Adjustment(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean, onChange: (Float) -> Unit) {
    val name = stringResource(label)
    Column {
        Row {
            Text(name, Modifier.weight(1f))
            Text(value.roundToInt().let { if (it > 0) "+$it" else "$it" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Whole steps, as in PhotoCraft.
        Slider(value, { onChange(it.roundToInt().toFloat()) }, Modifier.semantics { contentDescription = name }, enabled, range)
    }
}

/** Shows the original while it is held down. */
@Composable
private fun CompareButton(onCompare: (Boolean) -> Unit) {
    Text(
        stringResource(R.string.compare),
        Modifier
            .fillMaxWidth()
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
            .padding(vertical = 14.dp),
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun BusyOverlay(text: String) {
    Column(
        Modifier.fillMaxSize().background(Color(0x99000000)).pointerInput(Unit) { detectTapGestures { } },
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Text(text)
    }
}
