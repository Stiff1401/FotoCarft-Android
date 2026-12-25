package de.fotocarft

import android.view.InputDevice
import android.view.MotionEvent

/** One reading for [Native.pointer]. */
data class Reading(
    val tool: Int, val phase: Int, val id: Int, val x: Float, val y: Float,
    val pressure: Float, val tilt: Float, val orientation: Float, val buttons: Int, val time: Long,
)

/** Takes Android's motion events apart: every pen, finger and mouse reading in the order it was made. */
object Touches {
    const val FINGER = 0
    const val PEN = 1
    const val ERASER = 2
    const val MOUSE = 3

    const val DOWN = 0
    const val MOVE = 1
    const val UP = 2
    const val CANCEL = 3
    const val HOVER = 4
    const val HOVER_EXIT = 5

    const val SECONDARY = 1
    const val MIDDLE = 2

    // Samsung reports the S Pen with its button held as actions of its own.
    private const val PEN_BUTTON_DOWN = 211
    private const val PEN_BUTTON_UP = 212
    private const val PEN_BUTTON_MOVE = 213
    private const val PEN_BUTTON_CANCEL = 214

    /** The readings of [event]; [left] and [top] is where the picture starts in the window. */
    fun readings(event: MotionEvent, left: Float = 0f, top: Float = 0f): List<Reading> {
        val action = event.actionMasked
        val phase = when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, PEN_BUTTON_DOWN -> DOWN
            MotionEvent.ACTION_MOVE, PEN_BUTTON_MOVE -> MOVE
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, PEN_BUTTON_UP -> UP
            MotionEvent.ACTION_CANCEL, PEN_BUTTON_CANCEL -> CANCEL
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> HOVER
            MotionEvent.ACTION_HOVER_EXIT -> HOVER_EXIT
            else -> return emptyList()
        }
        var buttons = 0
        val state = event.buttonState
        if (state and (MotionEvent.BUTTON_SECONDARY or MotionEvent.BUTTON_STYLUS_PRIMARY) != 0 || action in PEN_BUTTON_DOWN..PEN_BUTTON_CANCEL) buttons = buttons or SECONDARY
        if (state and MotionEvent.BUTTON_TERTIARY != 0) buttons = buttons or MIDDLE

        val pointers = if (phase == DOWN || phase == UP) event.actionIndex..event.actionIndex else 0 until event.pointerCount
        val readings = ArrayList<Reading>()
        if (phase == MOVE || phase == HOVER) {
            // A brush stroke is only as smooth as its readings, so none is left out.
            for (past in 0 until event.historySize) for (at in pointers) {
                readings += Reading(
                    tool(event, at), phase, event.getPointerId(at),
                    event.getHistoricalX(at, past) - left, event.getHistoricalY(at, past) - top,
                    event.getHistoricalPressure(at, past), event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, at, past),
                    event.getHistoricalOrientation(at, past), buttons, event.getHistoricalEventTime(past),
                )
            }
        }
        for (at in pointers) {
            readings += Reading(
                tool(event, at), phase, event.getPointerId(at), event.getX(at) - left, event.getY(at) - top,
                event.getPressure(at), event.getAxisValue(MotionEvent.AXIS_TILT, at), event.getOrientation(at), buttons, event.eventTime,
            )
        }
        return readings
    }

    private fun tool(event: MotionEvent, at: Int) = when (event.getToolType(at)) {
        MotionEvent.TOOL_TYPE_STYLUS -> PEN
        MotionEvent.TOOL_TYPE_ERASER -> ERASER
        MotionEvent.TOOL_TYPE_MOUSE -> MOUSE
        else -> FINGER
    }

    /** Hands [event] to PhotoCraft; false when it is nothing for the picture. */
    fun send(event: MotionEvent, left: Float, top: Float): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return false
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            Native.wheel(-event.getAxisValue(MotionEvent.AXIS_HSCROLL), event.getAxisValue(MotionEvent.AXIS_VSCROLL))
            return true
        }
        for (r in readings(event, left, top)) {
            Native.pointer(r.tool, r.phase, r.id, r.x, r.y, r.pressure, r.tilt, r.orientation, r.buttons, r.time)
        }
        return true
    }
}
