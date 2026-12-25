package de.fotocarft.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.fotocarft.EditorState
import de.fotocarft.Editing
import de.fotocarft.Extras
import de.fotocarft.Mark
import de.fotocarft.EditorViewModel
import de.fotocarft.R
import de.fotocarft.engine.Action
import de.fotocarft.engine.Brush
import de.fotocarft.engine.Crop
import de.fotocarft.engine.Edits

@Composable
fun EditorScreen(model: EditorViewModel, incoming: Uri?, onIncomingTaken: () -> Unit) {
    val state by model.state.collectAsState()
    val activity = LocalActivity.current
    val snackbar = remember { SnackbarHostState() }
    // What to do once the person agrees to lose unsaved changes.
    var discarding by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun leavePhoto(action: () -> Unit) = if (state.photo?.unsaved == true) discarding = action else action()

    val gallery = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> uri?.let(model::open) }
    val document = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let(model::open) }
    val picture = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> uri?.let(model::addPicture) }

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
    BackHandler(state.photo?.unsaved == true) { discarding = { activity?.finish() } }

    EditorContent(
        state = state,
        snackbar = snackbar,
        onGallery = { leavePhoto { gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) } },
        // RAW and PSD files often have no image type, so every file can be chosen.
        onFile = { leavePhoto { document.launch(arrayOf("*/*")) } },
        onSave = model::save,
        actions = EditActions(
            model::edit, model::dragEnded, model::setCropping, model::undo, model::redo, model::apply, model::attempt, model::chooseLayer,
            { picture.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }, model::show,
        ),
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

/** What the controls can do; see [EditorViewModel]. */
class EditActions(
    val edit: (Edits, dragging: Boolean) -> Unit,
    val dragEnded: () -> Unit,
    val setCropping: (Boolean) -> Unit,
    val undo: () -> Unit,
    val redo: () -> Unit,
    val apply: (Action, Mark?) -> Unit,
    val attempt: (Action?) -> Unit,
    val chooseLayer: (Long) -> Unit,
    val addPicture: () -> Unit,
    val show: (Extras) -> Unit,
)

@Composable
fun EditorContent(
    state: EditorState,
    snackbar: SnackbarHostState,
    onGallery: () -> Unit,
    onFile: () -> Unit,
    onSave: (String) -> Unit,
    actions: EditActions,
) {
    val tools = remember { Tools() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.safeDrawingPadding()) {
            val photo = state.photo
            if (photo != null) {
                Column {
                    TopBar(photo, state.busy == null, onGallery, onFile, onSave, actions)
                    // Each photo starts with the controls at rest.
                    key(photo.id) { Workspace(photo, state.busy == null, state.fonts, tools, actions) }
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
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(painterResource(R.drawable.logo), stringResource(R.string.app_name), Modifier.padding(bottom = 16.dp).size(240.dp))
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
private fun TopBar(
    photo: Editing,
    enabled: Boolean,
    onGallery: () -> Unit,
    onFile: () -> Unit,
    onSave: (String) -> Unit,
    actions: EditActions,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MenuButton(
            R.string.open, enabled && !photo.working, primary = false,
            listOf(R.string.open_gallery to onGallery, R.string.open_file to onFile),
        )
        Column(Modifier.weight(1f)) {
            Text(photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(
                "${photo.width} × ${photo.height}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (photo.working) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
        IconButton(actions.undo, enabled = enabled && !photo.working && photo.undo.isNotEmpty()) {
            Icon(painterResource(R.drawable.ic_undo), stringResource(R.string.undo))
        }
        IconButton(actions.redo, enabled = enabled && !photo.working && photo.redo.isNotEmpty()) {
            Icon(painterResource(R.drawable.ic_redo), stringResource(R.string.redo))
        }
        MenuButton(
            R.string.save, enabled && !photo.working, primary = true,
            listOf(R.string.save_jpg to { onSave("jpg") }, R.string.save_png to { onSave("png") }, R.string.save_psd to { onSave("psd") }),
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
private fun Workspace(photo: Editing, enabled: Boolean, fonts: List<String>, tools: Tools, actions: EditActions) {
    var comparing by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(Tab.LIGHT) }
    var ratio by remember { mutableStateOf<Double?>(null) }
    val area = tools.area
    val cropping = area == Area.ADJUST && tab == Tab.CROP
    LaunchedEffect(cropping) { if (photo.cropping != cropping) actions.setCropping(cropping) }
    val extras = Extras(mask = area == Area.LAYERS && tools.maskBrush != null, thumbnails = area == Area.LAYERS)
    LaunchedEffect(extras) { if (photo.extras != extras) actions.show(extras) }
    // What was under way belongs to the part that was left.
    LaunchedEffect(area) {
        tools.placing = null
        tools.maskBrush = null
        if (photo.pending != null) actions.attempt(null)
    }

    @Composable
    fun Photo(modifier: Modifier) {
        val whole = photo.whole
        // The frame fits only the photo it was drawn for, turned as it is now.
        if (photo.cropping && whole != null && photo.wholeGeometry == photo.edits.geometry.copy(crop = null)) {
            CropView(
                whole.bitmap, photo.edits.geometry.crop ?: Crop.WHOLE, photo.edits.geometry.limits(photo.width, photo.height), ratio,
                { crop, dragging -> if (enabled) actions.edit(photo.edits.withCrop(crop), dragging) },
                modifier,
            )
        } else {
            val picture = if (comparing) photo.original else photo.picture
            PhotoView(
                picture.bitmap, photo.edits.geometry, modifier.padding(8.dp),
                overlay = photo.overlay.takeIf { !comparing && (area == Area.SELECT || extras.mask) },
                marks = photo.marks,
                source = tools.cloneFrom.takeIf { area == Area.RETOUCH && tools.brush == Brush.CLONE },
                tool = if (enabled) tools.onCanvas(photo, actions) else null,
            )
        }
    }

    @Composable
    fun Panel(modifier: Modifier) = ControlPanel(photo, enabled, fonts, tools, tab, { tab = it }, ratio, { ratio = it }, actions, { comparing = it }, modifier)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val panelHeight = maxHeight * 0.42f
        if (maxWidth > maxHeight) {
            Row {
                Photo(Modifier.weight(1f).fillMaxHeight())
                Panel(Modifier.width(380.dp).fillMaxHeight())
            }
        } else {
            Column {
                Photo(Modifier.weight(1f).fillMaxWidth())
                Panel(Modifier.fillMaxWidth().height(panelHeight))
            }
        }
    }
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
