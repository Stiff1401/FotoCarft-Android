package de.fotocarft

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager

/** An invisible view the screen keyboard types into. What is typed goes to PhotoCraft, which shows the text itself. */
class KeyboardView(context: Context) : View(context) {
    private val keyboard = context.getSystemService(InputMethodManager::class.java)
    private var open = false

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun show(show: Boolean) {
        open = show
        if (show) {
            requestFocus()
            keyboard.restartInput(this)
            keyboard.showSoftInput(this, 0)
        } else {
            keyboard.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    override fun onCheckIsTextEditor() = open

    override fun onCreateInputConnection(info: EditorInfo): InputConnection? {
        if (!open) return null
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_DONE
        return Typing(this)
    }

    private class Typing(view: View) : BaseInputConnection(view, false) {
        /** Text the keyboard may still change. PhotoCraft already has it. */
        private var draft = ""

        private fun replaceDraft(text: String) {
            val same = draft.commonPrefixWith(text)
            repeat(draft.codePointCount(same.length, draft.length)) { Native.key(Native.BACKSPACE) }
            type(text.substring(same.length))
            draft = text
        }

        private fun type(text: String) {
            text.split('\n').forEachIndexed { line, part ->
                if (line > 0) Native.key(Native.ENTER)
                if (part.isNotEmpty()) Native.text(part)
            }
        }

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            replaceDraft(text.toString())
            draft = ""
            return true
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            replaceDraft(text.toString())
            return true
        }

        override fun finishComposingText(): Boolean {
            draft = ""
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            repeat(beforeLength) { Native.key(Native.BACKSPACE) }
            return true
        }

        override fun performEditorAction(action: Int): Boolean {
            Native.key(Native.ENTER)
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action != KeyEvent.ACTION_DOWN) return true
            when (event.keyCode) {
                KeyEvent.KEYCODE_DEL -> Native.key(Native.BACKSPACE)
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Native.key(Native.ENTER)
                else -> if (event.unicodeChar != 0) Native.text(String(Character.toChars(event.unicodeChar)))
            }
            return true
        }
    }
}
