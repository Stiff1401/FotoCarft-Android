package de.fotocarft

/** The Rust library `libfotocraft.so` with PhotoCraft in it (`rust/src/android.rs`). */
object Native {
    init {
        System.loadLibrary("fotocraft")
    }

    /** The answer to [MainActivity.pick]; empty is a cancel. */
    @JvmStatic external fun picked(id: Int, paths: Array<String>)

    /** Files another app sent. */
    @JvmStatic external fun open(paths: Array<String>)

    /** One pen, finger or mouse reading, in pixels of the picture. The numbers are in [Touches]. */
    @JvmStatic external fun pointer(
        tool: Int, phase: Int, id: Int, x: Float, y: Float,
        pressure: Float, tilt: Float, orientation: Float, buttons: Int, time: Long,
    )

    @JvmStatic external fun wheel(x: Float, y: Float)

    @JvmStatic external fun text(text: String)

    @JvmStatic external fun key(key: Int)

    const val BACKSPACE = 0
    const val ENTER = 1
    const val ESCAPE = 2
}
