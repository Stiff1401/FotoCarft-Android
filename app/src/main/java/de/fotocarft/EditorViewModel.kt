package de.fotocarft

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.fotocarft.engine.Adjustments
import de.fotocarft.engine.Photo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

data class EditorState(
    val name: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val original: Bitmap? = null,
    val preview: Bitmap? = null,
    val adjustments: Adjustments = Adjustments(),
    /** The adjustments of the last saved copy. */
    val saved: Adjustments = Adjustments(),
    @param:StringRes val busy: Int? = null,
    val message: String? = null,
) {
    val hasPhoto get() = preview != null
    val unsaved get() = hasPhoto && adjustments != saved
}

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val files = PhotoFiles(app.contentResolver)

    // The engine recurses deeply for some files, so its thread gets a larger stack than usual.
    private val executor = Executors.newSingleThreadExecutor { Thread(null, it, "engine", 16L shl 20) }
    private val engine: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private var photo: Photo? = null
    private var rendering = false

    private val _state = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = _state.asStateFlow()

    fun open(uri: Uri) = work(R.string.opening, R.string.open_failed) {
        val name = files.name(uri)
        val opened = Photo.open(name, files.read(uri))
        val original = try {
            opened.render(Adjustments())
        } catch (e: Throwable) {
            opened.close()
            throw e
        }
        photo?.close()
        photo = opened
        _state.update { EditorState(name, opened.width, opened.height, original, original, busy = it.busy) }
    }

    fun save(extension: String) = work(R.string.saving, R.string.save_failed) {
        val current = photo ?: return@work
        val (name, adjustments) = _state.value.let { (it.name ?: "foto").substringBeforeLast('.') to it.adjustments }
        val file = files.saveToGallery("${name}_bearbeitet", extension, current.export(adjustments, extension))
        _state.update { it.copy(saved = adjustments, message = text(R.string.saved, file)) }
    }

    fun adjust(adjustments: Adjustments) {
        if (_state.value.busy != null) return
        _state.update { it.copy(adjustments = adjustments) }
        if (!rendering) render()
    }

    fun messageShown() = _state.update { it.copy(message = null) }

    /** Draws until the preview shows the newest adjustments, skipping those a drag has passed. */
    private fun render() {
        rendering = true
        viewModelScope.launch {
            try {
                do {
                    val wanted = _state.value.adjustments
                    val bitmap = withContext(engine) { photo?.render(wanted) } ?: break
                    _state.update { if (it.busy == R.string.opening) it else it.copy(preview = bitmap) }
                } while (_state.value.adjustments != wanted)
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
}
