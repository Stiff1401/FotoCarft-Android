package de.fotocarft.engine

import android.graphics.Bitmap
import org.json.JSONObject
import java.nio.ByteBuffer

/** The photo with some edits. [histogram] holds 256 counts each of red, green and blue. */
class Picture(val bitmap: Bitmap, val histogram: IntArray)

/** A photo open in the PhotoCraft engine. Its calls block, so make them from one background thread. */
class Photo private constructor(private var handle: Long) : AutoCloseable {
    val width: Int
    val height: Int

    init {
        val info = JSONObject(NativeEngine.info(handle))
        width = info.getInt("width")
        height = info.getInt("height")
    }

    /** A [draft] is smaller and quicker, for while a control moves. */
    fun draw(edits: Edits, draft: Boolean = false): Picture {
        val size = IntArray(2)
        val histogram = IntArray(3 * 256)
        val pixels = NativeEngine.draw(handle, edits.toJson(), draft, size, histogram)
        val bitmap = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
        return Picture(bitmap, histogram)
    }

    /** The full-size photo as a file; [extension] is `jpg` or `png`. */
    fun export(edits: Edits, extension: String): ByteArray =
        NativeEngine.export(handle, edits.toJson(), extension, JPEG_QUALITY)

    override fun close() {
        NativeEngine.close(handle)
        handle = 0
    }

    companion object {
        private const val JPEG_QUALITY = 95

        fun open(name: String, bytes: ByteArray) = Photo(NativeEngine.open(name, bytes))
    }
}
