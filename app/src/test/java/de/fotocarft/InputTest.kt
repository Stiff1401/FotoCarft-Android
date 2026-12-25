package de.fotocarft

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InputTest {
    private fun event(action: Int, vararg pointers: Triple<Int, Int, Float>, buttons: Int = 0, time: Long = 100): MotionEvent {
        val properties = pointers.map { (id, tool, _) -> MotionEvent.PointerProperties().apply { this.id = id; toolType = tool } }
        val coordinates = pointers.map { (_, _, x) -> coordinates(x) }
        return MotionEvent.obtain(0, time, action, pointers.size, properties.toTypedArray(), coordinates.toTypedArray(), 0, buttons, 1f, 1f, 0, 0, 0x1002, 0)
    }

    private fun coordinates(x: Float) = MotionEvent.PointerCoords().apply {
        this.x = x
        y = 50f
        pressure = 0.5f
        setAxisValue(MotionEvent.AXIS_TILT, 0.7f)
    }

    private val pen = Triple(0, MotionEvent.TOOL_TYPE_STYLUS, 10f)

    @Test
    fun aPenReadingKeepsPressureAndTiltAndStartsAtThePicture() {
        val reading = Touches.readings(event(MotionEvent.ACTION_DOWN, pen), left = 4f, top = 20f).single()
        assertEquals(Reading(Touches.PEN, Touches.DOWN, 0, 6f, 30f, 0.5f, 0.7f, 0f, 0, 100), reading)
    }

    @Test
    fun everyReadingOfAStrokeComesInOrder() {
        val move = event(MotionEvent.ACTION_MOVE, pen, time = 100)
        move.addBatch(104, arrayOf(coordinates(20f)), 0)
        move.addBatch(108, arrayOf(coordinates(30f)), 0)
        assertEquals(listOf(10f to 100L, 20f to 104L, 30f to 108L), Touches.readings(move).map { it.x to it.time })
    }

    @Test
    fun thePensButtonIsTheRightButton() {
        assertEquals(Touches.SECONDARY, Touches.readings(event(MotionEvent.ACTION_DOWN, pen, buttons = MotionEvent.BUTTON_STYLUS_PRIMARY)).single().buttons)
        // Samsung's own action for the same thing.
        val samsung = Touches.readings(event(211, pen)).single()
        assertEquals(Touches.DOWN to Touches.SECONDARY, samsung.phase to samsung.buttons)
    }

    @Test
    fun aSecondFingerComesAlone() {
        val fingers = arrayOf(Triple(0, MotionEvent.TOOL_TYPE_FINGER, 10f), Triple(3, MotionEvent.TOOL_TYPE_FINGER, 90f))
        val second = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        assertEquals(listOf(3 to 90f), Touches.readings(event(second, *fingers)).map { it.id to it.x })
        assertEquals(listOf(0, 3), Touches.readings(event(MotionEvent.ACTION_MOVE, *fingers)).map { it.id })
    }
}
