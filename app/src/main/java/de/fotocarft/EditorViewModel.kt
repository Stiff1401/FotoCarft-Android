package de.fotocarft

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fotocarft.engine.Action
import de.fotocarft.engine.Edits
import de.fotocarft.engine.Geometry
import de.fotocarft.engine.EngineException
import de.fotocarft.engine.Layers
import de.fotocarft.engine.Photo
import de.fotocarft.engine.Picture
import de.fotocarft.engine.Spot
import de.fotocarft.engine.TextStyle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/** A stroke that is drawn on screen until the engine has done it: its points, its width as a fraction of the photo's longest side. */
data class Mark(val points: List<Spot>, val size: Float, val color: Long)

/** What the screen shows besides the photo. */
data class Extras(
    /** The mask of the chosen layer in place of the selection. */
    val mask: Boolean = false,
    val thumbnails: Boolean = false,
)

/** An open photo and its edits. */
data class Editing(
    val id: Long,
    val name: String,
    /** The layers of the revision [picture] shows. */
    val layers: Layers,
    /** As opened, for comparing. */
    val original: Picture,
    val picture: Picture,
    val edits: Edits,
    /** The edits of the last saved copy. */
    val saved: Edits = edits,
    /** Whether the crop is being set. */
    val cropping: Boolean = false,
    /** While it is: the photo without its crop, to put the frame on, and how that one is placed. */
    val whole: Picture? = null,
    val wholeGeometry: Geometry = Geometry(),
    val undo: List<Edits> = emptyList(),
    val redo: List<Edits> = emptyList(),
    /** A step still under way, such as a layer being moved. */
    val pending: Action? = null,
    /** Whether steps are being taken; until then nothing else changes the photo. */
    val working: Boolean = false,
    val marks: List<Mark> = emptyList(),
    val extras: Extras = Extras(),
    /** Colours what is not selected, or hidden by the mask. */
    val overlay: Bitmap? = null,
    val thumbnails: Map<Long, Bitmap> = emptyMap(),
) {
    val width get() = layers.width
    val height get() = layers.height

    // Choosing another layer changes nothing.
    val unsaved get() = edits.copy(layer = 0) != saved.copy(layer = 0)

    /** The chosen layer. */
    val layer get() = layers[edits.layer]
}

data class EditorState(
    val photo: Editing? = null,
    @param:StringRes val busy: Int? = null,
    val message: String? = null,
    val fonts: List<String> = emptyList(),
)

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val files = PhotoFiles(app.contentResolver)

    // The engine recurses deeply for some files, so its thread gets a larger stack than usual.
    private val executor = Executors.newSingleThreadExecutor { Thread(null, it, "engine", 16L shl 20) }
    private val engine: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private var photo: Photo? = null
    private var rendering = false

    private val _state = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = _state.asStateFlow()

    /** The edits before the running drag of a control, until it ends. */
    private var beforeDrag: Edits? = null
    private var opened = 0L

    /** Steps the engine has yet to take. */
    private val steps = ArrayDeque<Action>()

    fun open(uri: Uri) = work(R.string.opening, R.string.open_failed) {
        val name = files.name(uri)
        val next = Photo.open(name, files.read(uri))
        val edits = Edits(layer = next.firstLayer)
        val (picture, layers) = try {
            next.draw(edits) to next.layers(0)
        } catch (e: Throwable) {
            next.close()
            throw e
        }
        photo?.close()
        photo = next
        beforeDrag = null
        val fonts = _state.value.fonts.ifEmpty {
            // Without the device's own fonts the engine's still work.
            try { Photo.fonts() } catch (_: EngineException) { listOf(TextStyle().font) }
        }
        _state.update { it.copy(photo = Editing(++opened, name, layers, picture, picture, edits), fonts = fonts) }
    }

    fun save(extension: String) = work(R.string.saving, R.string.save_failed) {
        val editing = _state.value.photo ?: return@work
        val bytes = photo?.export(editing.edits, extension) ?: return@work
        val file = files.saveToGallery("${editing.name.substringBeforeLast('.')}_bearbeitet", extension, bytes)
        _state.update { it.copy(photo = it.photo?.copy(saved = editing.edits), message = text(R.string.saved, file)) }
    }

    /** Shows [edits]. While [dragging], quickly; the whole drag becomes one step to undo. */
    fun edit(edits: Edits, dragging: Boolean = false) {
        val editing = _state.value.photo ?: return
        if (_state.value.busy != null || editing.working) return
        val before = beforeDrag ?: editing.edits
        beforeDrag = if (dragging) before else null
        change {
            if (dragging || edits == before) it.copy(edits = edits)
            else it.copy(edits = edits, undo = (it.undo + before).takeLast(MAX_UNDO), redo = emptyList())
        }
    }

    /** The last drag is over. */
    fun dragEnded() {
        if (beforeDrag != null) _state.value.photo?.let { edit(it.edits) }
    }

    fun undo() = change {
        beforeDrag = null
        if (it.undo.isEmpty()) it else it.copy(edits = it.undo.last(), undo = it.undo.dropLast(1), redo = it.redo + it.edits, pending = null)
    }

    fun redo() = change {
        beforeDrag = null
        if (it.redo.isEmpty()) it else it.copy(edits = it.redo.last(), redo = it.redo.dropLast(1), undo = it.undo + it.edits, pending = null)
    }

    fun chooseLayer(id: Long) = change { it.copy(edits = it.edits.copy(layer = id), pending = null) }

    /** Shows [action] without taking it, or nothing under way. */
    fun attempt(action: Action?) = change { it.copy(pending = action) }

    /** Takes a step on the layers. Strokes may follow each other faster than the engine takes them. */
    fun apply(action: Action, mark: Mark? = null) {
        val editing = _state.value.photo ?: return
        if (_state.value.busy != null) return
        dragEnded()
        steps += action
        _state.update { it.copy(photo = it.photo?.run { copy(marks = marks + listOfNotNull(mark), working = true) }) }
        if (!editing.working) takeSteps()
    }

    private fun takeSteps() {
        viewModelScope.launch {
            try {
                while (steps.isNotEmpty()) {
                    val action = steps.removeFirst()
                    val before = _state.value.photo ?: break
                    val keep = (before.undo + before.edits).map { it.revision }.toSet()
                    val done = withContext(engine) { photo?.apply(before.edits, action, keep) } ?: break
                    _state.update { state ->
                        state.copy(photo = state.photo?.run {
                            copy(edits = edits.after(done), undo = trimmed(undo + edits), redo = emptyList(), pending = null)
                        })
                    }
                }
            } catch (e: Exception) {
                stepFailed(e)
            } catch (e: OutOfMemoryError) {
                stepFailed(e)
            } finally {
                _state.update { it.copy(photo = it.photo?.copy(working = false)) }
                if (!rendering) render()
            }
        }
    }

    private fun stepFailed(e: Throwable) {
        steps.clear()
        _state.update { it.copy(photo = it.photo?.copy(pending = null, marks = emptyList())) }
        fail(R.string.edit_failed, e)
    }

    /** Each revision takes memory, so fewer of them can be undone than plain edits. */
    private fun trimmed(undo: List<Edits>): List<Edits> {
        val kept = undo.map { it.revision }.distinct().takeLast(MAX_REVISIONS).toSet()
        return undo.takeLastWhile { it.revision in kept }.takeLast(MAX_UNDO)
    }

    fun addPicture(uri: Uri) {
        if (_state.value.busy != null) return
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val file = withContext(engine) {
                    // The last one was only needed until its step was done.
                    val folder = File(app.cacheDir, "bilder").apply { deleteRecursively(); mkdirs() }
                    files.copyTo(folder, uri)
                }
                apply(Action.addPicture(file.path))
            } catch (e: Exception) {
                fail(R.string.open_failed, e)
            }
        }
    }

    fun show(extras: Extras) = _state.update { it.copy(photo = it.photo?.copy(extras = extras)) }.also { if (!rendering) render() }

    /** Shows the whole photo to put a crop frame on, or the cropped one again. */
    fun setCropping(cropping: Boolean) = change { it.copy(cropping = cropping, whole = null) }

    fun messageShown() = _state.update { it.copy(message = null) }

    private fun change(f: (Editing) -> Editing) {
        if (_state.value.busy != null || _state.value.photo?.working == true) return
        _state.update { it.copy(photo = it.photo?.let(f)) }
        if (!rendering) render()
    }

    /** What has to be drawn: with a crop frame open, the photo without its crop. */
    private data class Wanted(val id: Long, val edits: Edits, val pending: Action?, val cropping: Boolean, val draft: Boolean, val extras: Extras)

    /** Nothing while steps are being taken: drawing between them would only hold them up. */
    private fun wanted() = _state.value.photo?.takeIf { !it.working }?.run {
        val shown = if (cropping) edits.copy(geometry = edits.geometry.copy(crop = null)) else edits
        Wanted(id, shown, pending, cropping, draft = beforeDrag != null || pending != null, extras)
    }

    private class Drawn(val picture: Picture, val layers: Layers, val overlay: Bitmap?, val thumbnails: Map<Long, Bitmap>)

    private var thumbnailsOf: Pair<Long, Int>? = null

    /** Runs on the engine's thread. */
    private fun drawn(wanted: Wanted): Drawn? {
        val photo = photo ?: return null
        val old = _state.value.photo ?: return null
        val edits = wanted.edits
        val picture = photo.draw(edits, wanted.draft, wanted.pending)
        val layers = if (old.layers.revision == edits.revision) old.layers else photo.layers(edits.revision)
        // They lie on the uncropped layers, and a step makes the crop part of those.
        val placed = edits.geometry == Geometry()
        val overlay = when {
            wanted.cropping || !placed -> null
            wanted.extras.mask -> photo.coverage(edits.revision, edits.layer)
            layers.selection -> photo.coverage(edits.revision, null)
            else -> null
        }
        var thumbnails = old.thumbnails
        if (wanted.extras.thumbnails && thumbnailsOf != wanted.id to edits.revision) {
            thumbnails = layers.list.associate { it.id to photo.thumbnail(edits.revision, it.id) }
            thumbnailsOf = wanted.id to edits.revision
        }
        return Drawn(picture, layers, overlay, thumbnails)
    }

    /** Draws until the screen shows the newest edits, skipping those a drag has passed. */
    private fun render() {
        rendering = true
        viewModelScope.launch {
            try {
                do {
                    val wanted = wanted() ?: break
                    val drawn = withContext(engine) { drawn(wanted) } ?: break
                    _state.update { state ->
                        val editing = state.photo?.takeIf { it.id == wanted.id && it.cropping == wanted.cropping }
                        when {
                            editing == null -> state
                            wanted.cropping -> state.copy(photo = editing.copy(whole = drawn.picture, wholeGeometry = wanted.edits.geometry, layers = drawn.layers))
                            else -> state.copy(
                                photo = editing.copy(
                                    picture = drawn.picture, layers = drawn.layers, overlay = drawn.overlay, thumbnails = drawn.thumbnails,
                                    marks = if (editing.working) editing.marks else emptyList(),
                                ),
                            )
                        }
                    }
                } while (wanted() != wanted)
            } catch (e: Exception) {
                fail(R.string.edit_failed, e)
            } catch (e: OutOfMemoryError) {
                fail(R.string.edit_failed, e)
            } finally {
                rendering = false
            }
        }
    }

    private fun work(@StringRes busy: Int, @StringRes failure: Int, block: () -> Unit) {
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = busy) }
        viewModelScope.launch {
            try {
                withContext(engine) { block() }
            } catch (e: Exception) {
                fail(failure, e)
            } catch (e: OutOfMemoryError) {
                fail(failure, e)
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    private fun fail(@StringRes failure: Int, e: Throwable) {
        val reason = if (e is OutOfMemoryError) text(R.string.out_of_memory) else e.message ?: e.javaClass.simpleName
        _state.update { it.copy(message = text(failure, reason)) }
    }

    private fun text(@StringRes id: Int, vararg args: Any) = getApplication<Application>().getString(id, *args)

    override fun onCleared() {
        executor.execute { photo?.close() }
        executor.shutdown()
    }

    private companion object {
        const val MAX_UNDO = 100
        const val MAX_REVISIONS = 25
    }
}
