package de.fotocarft

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.androidgamesdk.GameActivity
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * The window PhotoCraft draws in. PhotoCraft runs in `libfotocraft.so`; the methods marked with [Called] are what it
 * asks this activity for, from its own thread.
 */
class MainActivity : GameActivity() {
    @Retention(AnnotationRetention.SOURCE)
    private annotation class Called

    private lateinit var keyboard: KeyboardView
    private var start: View? = null
    private val paths by lazy { FilePaths(this) }

    private var filesChosen: (List<Uri>) -> Unit = {}
    private var folderChosen: (Uri?) -> Unit = {}
    private val oneFile = picker(ActivityResultContracts.OpenDocument()) { filesChosen(listOfNotNull(it)) }
    private val manyFiles = picker(ActivityResultContracts.OpenMultipleDocuments()) { filesChosen(it) }
    private val oneFolder = picker(ActivityResultContracts.OpenDocumentTree()) { folderChosen(it) }

    private fun <I, O> picker(contract: ActivityResultContract<I, O>, done: (O) -> Unit): ActivityResultLauncher<I> =
        registerForActivityResult(contract) { done(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        // PhotoCraft cannot be started twice in one process, and Android's saved state is of no use to it.
        super.onCreate(null)
        keyboard = KeyboardView(this)
        addContentView(keyboard, FrameLayout.LayoutParams(1, 1))
        start = ImageView(this).apply {
            setImageResource(R.drawable.logo)
            setBackgroundResource(R.color.background)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            // Touches wait until PhotoCraft is there.
            isClickable = true
        }
        addContentView(start, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = Native.key(Native.ESCAPE)
        })
        if (!Environment.isExternalStorageManager()) askForFiles()
        openFrom(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        // The whole screen for the picture; a swipe from the edge brings Android's bars back for a moment.
        with(WindowCompat.getInsetsController(window, window.decorView)) {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    private fun askForFiles() {
        AlertDialog.Builder(this)
            .setTitle(R.string.files_title)
            .setMessage(R.string.files_text)
            .setPositiveButton(R.string.files_allow) { _, _ ->
                val app = Uri.parse("package:$packageName")
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, app))
                } catch (_: ActivityNotFoundException) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
            .setNegativeButton(R.string.later, null)
            .show()
    }

    private fun openFrom(intent: Intent) {
        val sent = when (intent.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (sent.isNotEmpty()) toFiles(sent) { if (it.isNotEmpty()) Native.open(it) }
    }

    /** Finds or copies the files off the main thread. */
    private fun toFiles(uris: List<Uri>, done: (Array<String>) -> Unit) {
        thread {
            val files = uris.mapNotNull { uri ->
                try {
                    paths.file(uri).path
                } catch (e: IOException) {
                    failedToOpen(e)
                } catch (e: SecurityException) {
                    failedToOpen(e)
                }
            }
            done(files.toTypedArray())
        }
    }

    private fun failedToOpen(e: Exception): String? {
        runOnUiThread { Toast.makeText(this, getString(R.string.open_failed, e.message), Toast.LENGTH_LONG).show() }
        return null
    }

    // Input: the picture gets every reading itself, because the Android event loop under PhotoCraft knows neither pen
    // tilt nor hovering nor the pen's button.

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (start != null) return super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) window.decorView.requestUnbufferedDispatch(event)
        return toPicture(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        start == null && toPicture(event) || super.dispatchGenericMotionEvent(event)

    private fun toPicture(event: MotionEvent): Boolean {
        val at = IntArray(2)
        mSurfaceView.getLocationInWindow(at)
        return Touches.send(event, at[0].toFloat(), at[1].toFloat())
    }

    /** Shows the picker for one file (0), several (1), a folder (2) or a file to save (3). */
    @Called
    fun pick(id: Int, kind: Int, names: Array<String>, endings: Array<String>, folder: String, file: String) = runOnUiThread {
        when (kind) {
            0, 1 -> {
                filesChosen = { uris -> toFiles(uris) { Native.picked(id, it) } }
                // Android does not know many of PhotoCraft's formats, so all files can be chosen.
                launch(id) { (if (kind == 0) oneFile else manyFiles).launch(arrayOf("*/*")) }
            }
            2 -> {
                folderChosen = { tree -> Native.picked(id, listOfNotNull(tree?.let(paths::folder)?.path).toTypedArray()) }
                launch(id) { oneFolder.launch(null) }
            }
            else -> save(id, formats(names, endings), folder, file)
        }
    }

    private fun launch(id: Int, show: () -> Unit) = try {
        show()
    } catch (_: ActivityNotFoundException) {
        Native.picked(id, emptyArray())
    }

    private fun save(id: Int, formats: List<Format>, folder: String, file: String) {
        if (!Environment.isExternalStorageManager()) {
            askForFiles()
            Native.picked(id, emptyArray())
            return
        }
        val start = File(folder).takeIf { folder.isNotEmpty() && it.canWrite() && !it.startsWith(filesDir) } ?: paths.folder
        val chooseFolder = { chosen: (File) -> Unit ->
            folderChosen = { tree ->
                val found = tree?.let(paths::folder)
                if (found != null) chosen(found) else if (tree != null) Toast.makeText(this, R.string.folder_unusable, Toast.LENGTH_LONG).show()
            }
            oneFolder.launch(null)
        }
        SaveDialog(this, formats, file, start, chooseFolder) { Native.picked(id, listOfNotNull(it?.path).toTypedArray()) }.show()
    }

    @Called
    fun keyboard(show: Boolean) = runOnUiThread { keyboard.show(show) }

    /** A file was written: the gallery should know. */
    @Called
    fun written(path: String) = MediaScannerConnection.scanFile(this, arrayOf(path), null, null)

    @Called
    fun openUrl(url: String) = runOnUiThread {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, url, Toast.LENGTH_LONG).show()
        }
    }

    /** PhotoCraft has drawn its first pictures. */
    @Called
    fun ready() = runOnUiThread {
        start?.let { (it.parent as ViewGroup).removeView(it) }
        start = null
    }

    /** PhotoCraft was closed. */
    @Called
    fun quit() = runOnUiThread { finishAndRemoveTask() }

    @Called
    fun failed(message: String) = runOnUiThread {
        AlertDialog.Builder(this)
            .setTitle(R.string.start_failed)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener {
                finishAndRemoveTask()
                Runtime.getRuntime().exit(1)
            }
            .show()
    }

    companion object {
        /** PhotoCraft's format list as it comes over: names and comma-separated endings, some also in capitals. */
        fun formats(names: Array<String>, endings: Array<String>): List<Format> =
            names.zip(endings) { name, list -> Format(name, list.split(',').filter(String::isNotEmpty).map(String::lowercase).distinct()) }
    }
}
