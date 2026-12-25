package de.fotocarft

import android.app.AlertDialog
import android.view.LayoutInflater
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import java.io.File

/** One entry of the format list: its name and its file endings. */
data class Format(val name: String, val endings: List<String>)

/** Asks for name, format and folder of a file to save. */
class SaveDialog(
    private val activity: MainActivity,
    private val formats: List<Format>,
    suggested: String,
    private var folder: File,
    private val chooseFolder: ((File) -> Unit) -> Unit,
    private val answer: (File?) -> Unit,
) {
    private val view = LayoutInflater.from(activity).inflate(R.layout.save, null)
    private val name = view.findViewById<EditText>(R.id.name)
    private val format = view.findViewById<Spinner>(R.id.format)
    private val place = view.findViewById<TextView>(R.id.place)
    private var answered = false

    init {
        name.setText(File(suggested).nameWithoutExtension)
        format.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, formats.map { it.name })
        format.setSelection(start(formats, suggested))
        place.text = folder.path
        view.findViewById<Button>(R.id.change).setOnClickListener {
            chooseFolder {
                folder = it
                place.text = it.path
            }
        }
    }

    fun show() {
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.save)
            .setView(view)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { finish(null) }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val typed = name.text.toString().trim().replace('/', '_')
            if (typed.isEmpty()) {
                name.error = activity.getString(R.string.name_missing)
                return@setOnClickListener
            }
            val file = File(folder, fileName(typed, formats.getOrNull(format.selectedItemPosition)))
            if (!file.exists()) {
                finish(file)
                dialog.dismiss()
                return@setOnClickListener
            }
            AlertDialog.Builder(activity)
                .setMessage(activity.getString(R.string.replace_question, file.name))
                .setPositiveButton(R.string.replace) { _, _ ->
                    finish(file)
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun finish(file: File?) {
        if (answered) return
        answered = true
        answer(file)
    }

    companion object {
        /** The format that fits the suggested name, else the first one. */
        fun start(formats: List<Format>, suggested: String): Int {
            val ending = File(suggested).extension.lowercase()
            return formats.indexOfFirst { ending in it.endings }.coerceAtLeast(0)
        }

        /** The name with an ending of the format: a fitting one the user typed stays. */
        fun fileName(typed: String, format: Format?): String {
            val endings = format?.endings.orEmpty()
            return if (endings.isEmpty() || File(typed).extension.lowercase() in endings) typed else "$typed.${endings.first()}"
        }
    }
}
