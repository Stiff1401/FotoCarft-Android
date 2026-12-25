package de.fotocarft

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException

/** Reads photos other apps offer and writes results to the gallery. */
class PhotoFiles(private val resolver: ContentResolver) {
    fun name(uri: Uri): String =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: uri.lastPathSegment
            ?: "foto"

    fun read(uri: Uri): ByteArray =
        resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException(uri.toString())

    /** A copy of [uri] in [folder], for the engine to read by its path. */
    fun copyTo(folder: File, uri: Uri): File {
        val file = File.createTempFile("bild", "." + name(uri).substringAfterLast('.', "jpg"), folder)
        file.writeBytes(read(uri))
        return file
    }

    /** Saves to Pictures/FotoCarft and returns the file's name, which Android makes unique. */
    fun saveToGallery(name: String, extension: String, bytes: ByteArray): String {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.$extension")
            put(MediaStore.Images.Media.MIME_TYPE, MIME_TYPES.getValue(extension))
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FotoCarft")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("MediaStore")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException(uri.toString())).use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
        return name(uri)
    }

    private companion object {
        val MIME_TYPES = mapOf("jpg" to "image/jpeg", "png" to "image/png", "psd" to "image/vnd.adobe.photoshop")
    }
}
