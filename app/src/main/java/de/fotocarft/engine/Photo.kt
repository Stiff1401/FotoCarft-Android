package de.fotocarft.engine

import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer

/** The photo with some edits. [histogram] holds 256 counts each of red, green and blue. */
class Picture(val bitmap: Bitmap, val histogram: IntArray)

/** A photo open in the PhotoCraft engine. Its calls block, so make them from one background thread. */
class Photo private constructor(private var handle: Long) : AutoCloseable {
    /** The layer to begin with. */
    val firstLayer: Long

    init {
        firstLayer = JSONObject(NativeEngine.info(handle, 0)).getLong("firstLayer")
    }

    /** A [draft] is smaller and quicker, for while a control moves. [pending] is shown but not kept. */
    fun draw(edits: Edits, draft: Boolean = false, pending: Action? = null): Picture {
        val size = IntArray(2)
        val histogram = IntArray(3 * 256)
        val pixels = NativeEngine.draw(handle, edits.toJson(pending), draft, size, histogram)
        return Picture(bitmap(pixels, size), histogram)
    }

    /** Takes a step for good. The engine forgets the revisions not in [keep]. */
    fun apply(edits: Edits, action: Action, keep: Collection<Int>): Applied {
        val json = JSONObject(NativeEngine.apply(handle, edits.toJson(), action.toJson(edits.layer).toString(), keep.toIntArray()))
        val copied = json.getJSONArray("copied").map { getJSONArray(it).run { getLong(0) to getLong(1) } }
        return Applied(json.getInt("revision"), json.getLong("layer"), copied, json.getJSONArray("baked").map { getLong(it) })
    }

    fun layers(revision: Int): Layers {
        val json = JSONObject(NativeEngine.info(handle, revision))
        val list = json.getJSONArray("layers").map { i ->
            val layer = getJSONObject(i)
            val text = layer.optJSONObject("text")
            LayerInfo(
                layer.getLong("id"), layer.getString("name"), LayerInfo.Kind.valueOf(layer.getString("kind").uppercase()), layer.getInt("depth"),
                layer.getBoolean("visible"), layer.getDouble("opacity").toFloat(), layer.getString("blend"), layer.getBoolean("mask"),
                layer.getBoolean("background"), text?.getString("text"),
                text?.run { TextStyle(getDouble("size").toFloat(), getString("color"), getString("font"), getString("align")) },
            )
        }
        return Layers(revision, json.getInt("width"), json.getInt("height"), list, json.getBoolean("selection"))
    }

    /** Red over what is not selected, or not shown by the mask of [maskOf]; null without a selection or mask. */
    fun coverage(revision: Int, maskOf: Long?): Bitmap? {
        val size = IntArray(2)
        val shown = NativeEngine.coverage(handle, revision, maskOf ?: 0, size) ?: return null
        val pixels = IntArray(shown.size) { ((255 - (shown[it].toInt() and 0xFF)) * 3 / 5 shl 24) or 0xE03030 }
        return Bitmap.createBitmap(pixels, size[0], size[1], Bitmap.Config.ARGB_8888)
    }

    fun thumbnail(revision: Int, layer: Long): Bitmap {
        val size = IntArray(2)
        return bitmap(NativeEngine.thumbnail(handle, revision, layer, THUMBNAIL_SIDE, size), size)
    }

    private fun bitmap(pixels: ByteArray, size: IntArray) =
        Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(ByteBuffer.wrap(pixels)) }

    /** The full-size photo as a file; [extension] is `jpg`, `png`, or `psd`, which keeps the layers. */
    fun export(edits: Edits, extension: String): ByteArray =
        NativeEngine.export(handle, edits.toJson(), extension, JPEG_QUALITY)

    override fun close() {
        NativeEngine.close(handle)
        handle = 0
    }

    companion object {
        private const val JPEG_QUALITY = 95
        private const val THUMBNAIL_SIDE = 128

        /** The names of the fonts text can use. */
        fun fonts(): List<String> = JSONArray(NativeEngine.fonts()).map { getString(it) }

        fun open(name: String, bytes: ByteArray) = Photo(NativeEngine.open(name, bytes))
    }
}

private fun <T> JSONArray.map(f: JSONArray.(Int) -> T): List<T> = (0 until length()).map { f(it) }
