package de.fotocarft

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException

/**
 * PhotoCraft works with files and folders, Android's pickers answer with content addresses. This finds the file behind
 * an address, so that saving writes to the photo itself, and copies the content only where there is no such file.
 */
class FilePaths(private val context: Context) {
    /** Where photos go when no other folder is chosen. */
    val folder: File
        get() {
            val pictures = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "FotoCraft")
            return if (pictures.isDirectory || pictures.mkdirs()) pictures else context.getExternalFilesDir(null) ?: context.filesDir
        }

    /** The file of [uri], or a copy in [folder]. Reads and writes, so not for the main thread. */
    fun file(uri: Uri): File {
        path(uri)?.let(::File)?.takeIf { it.canRead() }?.let { return it }
        val name = (column(uri, OpenableColumns.DISPLAY_NAME) ?: uri.lastPathSegment ?: "Foto").replace('/', '_')
        val copy = free(folder, name)
        (context.contentResolver.openInputStream(uri) ?: throw IOException(uri.toString())).use { from ->
            copy.outputStream().use(from::copyTo)
        }
        return copy
    }

    /** The folder of a tree address, if it is one of the device's or a memory card's. */
    fun folder(tree: Uri): File? =
        if (tree.authority == STORAGE) storagePath(DocumentsContract.getTreeDocumentId(tree))?.let(::File) else null

    private fun path(uri: Uri): String? = when {
        uri.scheme == "file" -> uri.path
        DocumentsContract.isDocumentUri(context, uri) -> {
            val id = DocumentsContract.getDocumentId(uri)
            when (uri.authority) {
                STORAGE -> storagePath(id)
                else -> if (id.startsWith("raw:")) id.removePrefix("raw:") else mediaId(id)?.let(::mediaPath) ?: data(uri)
            }
        }
        else -> data(uri)
    }

    private fun mediaPath(id: Long) = data(ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id))

    private fun data(uri: Uri) = column(uri, MediaStore.MediaColumns.DATA)

    private fun column(uri: Uri, name: String): String? = try {
        context.contentResolver.query(uri, arrayOf(name), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: RuntimeException) {
        // Providers of other apps answer an unknown column or a missing right each in their own way.
        null
    }

    companion object {
        private const val STORAGE = "com.android.externalstorage.documents"

        /** `primary:Pictures/a.jpg` or `1A2B-3C4D:DCIM/a.jpg` as a path. */
        fun storagePath(id: String): String? {
            val (volume, path) = id.split(':', limit = 2).takeIf { it.size == 2 } ?: return null
            val root = if (volume == "primary") Environment.getExternalStorageDirectory().path else "/storage/$volume"
            return if (path.isEmpty()) root else "$root/$path"
        }

        /** The number of `image:123` or `msf:123`. */
        fun mediaId(id: String): Long? = id.substringAfter(':', "").toLongOrNull()

        /** [name] in [folder], numbered if it is taken. */
        fun free(folder: File, name: String): File {
            val plain = File(folder, name)
            if (!plain.exists()) return plain
            return generateSequence(2) { it + 1 }.map { File(folder, "${plain.nameWithoutExtension} ($it).${plain.extension}") }.first { !it.exists() }
        }
    }
}
