package de.fotocarft

import android.app.Application
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fotocarft.engine.Edits
import de.fotocarft.engine.Geometry
import de.fotocarft.engine.Photo
import de.fotocarft.engine.Picture
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** An open photo and its edits. */
data class Editing(
    val id: Long,
    val name: String,
    val width: Int,
    val height: Int,
    /** As opened, for comparing. */
    val original: Picture,
    val picture: Picture,
    val edits: Edits = Edits(),
    /** The edits of the last saved copy. */
    val saved: Edits = Edits(),
    /** Whether the crop is being set. */
    val cropping: Boolean = false,
    /** While it is: the photo without its crop, to put the frame on, and how that one is placed. */
    val whole: Picture? = null,
    val wholeGeometry: Geometry = Geometry(),
    val undo: List<Edits> = emptyList(),
    val redo: List<Edits> = emptyList(),
) {
    val unsaved get() = edits != saved
}

data class EditorState(
    val photo: Editing? = null,
    @param:StringRes val busy: Int? = null,
    val message: String? = null,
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

    fun open(uri: Uri) = work(R.string.opening, R.string.open_failed) {
        val name = files.name(uri)
        val next = Photo.open(name, files.read(uri))
        val picture = try {
            next.draw(Edits())
        } catch (e: Throwable) {
            next.close()
            throw e
        }
        photo?.close()
        photo = next
        beforeDrag = null
        _state.update { it.copy(photo = Editing(++opened, name, next.width, next.height, picture, picture)) }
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
        if (_state.value.busy != null) return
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
        if (it.undo.isEmpty()) it else it.copy(edits = it.undo.last(), undo = it.undo.dropLast(1), redo = it.redo + it.edits)
    }

    fun redo() = change {
        beforeDrag = null
        if (it.redo.isEmpty()) it else it.copy(edits = it.redo.last(), redo = it.redo.dropLast(1), undo = it.undo + it.edits)
    }

    /** Shows the whole photo to put a crop frame on, or the cropped one again. */
    fun setCropping(cropping: Boolean) = change { it.copy(cropping = cropping, whole = null) }

    fun messageShown() = _state.update { it.copy(message = null) }

    private fun change(f: (Editing) -> Editing) {
        if (_state.value.busy != null) return
        _state.update { it.copy(photo = it.photo?.let(f)) }
        if (!rendering) render()
    }

    /** What has to be drawn: with a crop frame open, the photo without its crop. */
    private data class Wanted(val id: Long, val edits: Edits, val cropping: Boolean, val draft: Boolean)

    private fun wanted() = _state.value.photo?.run {
        val shown = if (cropping) edits.copy(geometry = edits.geometry.copy(crop = null)) else edits
        Wanted(id, shown, cropping, draft = beforeDrag != null)
    }

    /** Draws until the screen shows the newest edits, skipping those a drag has passed. */
    private fun render() {
        rendering = true
        viewModelScope.launch {
            try {
                do {
                    val wanted = wanted() ?: break
                    val picture = withContext(engine) { photo?.draw(wanted.edits, wanted.draft) } ?: break
                    _state.update { state ->
                        val editing = state.photo?.takeIf { it.id == wanted.id && it.cropping == wanted.cropping }
                        when {
                            editing == null -> state
                            wanted.cropping -> state.copy(photo = editing.copy(whole = picture, wholeGeometry = wanted.edits.geometry))
                            else -> state.copy(photo = editing.copy(picture = picture))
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
    }
}
