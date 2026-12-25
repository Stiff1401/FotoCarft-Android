package de.fotocarft.engine

class EngineException(message: String) : Exception(message)

/** The functions of rust/src/lib.rs. Use [Photo] instead. */
internal object NativeEngine {
    init {
        System.loadLibrary("fotocarft")
    }

    @JvmStatic external fun open(name: String, bytes: ByteArray): Long
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun info(handle: Long): String
    @JvmStatic external fun draw(handle: Long, edits: String, draft: Boolean, size: IntArray, histogram: IntArray): ByteArray
    @JvmStatic external fun export(handle: Long, edits: String, extension: String, quality: Int): ByteArray
}
