package de.fotocarft.engine

import java.nio.ByteBuffer

class EngineException(message: String) : Exception(message)

/** The functions of rust/src/lib.rs. Use [Photo] instead. */
internal object NativeEngine {
    init {
        System.loadLibrary("fotocarft")
    }

    @JvmStatic external fun open(name: String, bytes: ByteArray): Long
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun info(handle: Long): String
    @JvmStatic external fun render(handle: Long, brightness: Float, contrast: Float, pixels: ByteBuffer)
    @JvmStatic external fun export(handle: Long, brightness: Float, contrast: Float, extension: String, quality: Int): ByteArray
}
