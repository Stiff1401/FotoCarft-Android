package de.fotocarft.engine

import android.graphics.Bitmap
import org.json.JSONObject
import java.nio.ByteBuffer

data class Adjustments(val brightness: Float = 0f, val contrast: Float = 0f) {
    companion object {
        val BRIGHTNESS = -150f..150f
        val CONTRAST = -50f..100f
    }
}

/** A photo open in the PhotoCraft engine. Its calls block, so make them from one background thread. */
class Photo private constructor(private var handle: Long) : AutoCloseable {
    val width: Int
    val height: Int
    private val previewWidth: Int
    private val previewHeight: Int
    private val pixels: ByteBuffer

    init {
        val info = JSONObject(NativeEngine.info(handle))
        width = info.getInt("width")
        height = info.getInt("height")
        previewWidth = info.getInt("previewWidth")
        previewHeight = info.getInt("previewHeight")
        pixels = ByteBuffer.allocateDirect(previewWidth * previewHeight * 4)
    }

    fun render(adjustments: Adjustments): Bitmap {
        NativeEngine.render(handle, adjustments.brightness, adjustments.contrast, pixels)
        pixels.rewind()
        return Bitmap.createBitmap(previewWidth, previewHeight, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
    }

    /** The full-size photo as a file; [extension] is `jpg` or `png`. */
    fun export(adjustments: Adjustments, extension: String): ByteArray =
        NativeEngine.export(handle, adjustments.brightness, adjustments.contrast, extension, JPEG_QUALITY)

    override fun close() {
        NativeEngine.close(handle)
        handle = 0
    }

    companion object {
        private const val JPEG_QUALITY = 95

        fun open(name: String, bytes: ByteArray) = Photo(NativeEngine.open(name, bytes))
    }
}
