package de.fotocarft

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import de.fotocarft.engine.Channel
import de.fotocarft.engine.Control
import de.fotocarft.engine.Edits
import de.fotocarft.engine.EngineException
import de.fotocarft.engine.Photo
import de.fotocarft.ui.EditorScreen
import de.fotocarft.ui.FotoCarftTheme
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The screen of a large landscape tablet, driving the real engine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1480dp-h924dp-land-xhdpi")
class EditorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: Application = ApplicationProvider.getApplicationContext()

    /** A real photo when FOTOCARFT_TEST_PHOTO names one, else a grey gradient. */
    private fun photo(): ByteArray = System.getenv("FOTOCARFT_TEST_PHOTO")?.let { File(it).readBytes() } ?: ByteArrayOutputStream().also { out ->
        val bitmap = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
        for (x in 0 until 1200) for (y in 0 until 800) bitmap.setPixel(x, y, (0xFF000000 or (0x010101L * (40 + x / 8))).toInt())
        bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
    }.toByteArray()

    private fun brightnessOf(b: Bitmap): Double {
        var sum = 0L
        var n = 0
        for (x in 0 until b.width step 40) for (y in 0 until b.height step 40) {
            sum += b.getPixel(x, y) shr 8 and 0xFF
            n++
        }
        return sum.toDouble() / n
    }

    private fun screenshot(name: String) {
        val folder = System.getenv("FOTOCARFT_SCREENSHOTS") ?: return
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(model: EditorViewModel, done: (EditorState) -> Boolean) = compose.waitUntil(60_000) {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        done(model.state.value)
    }

    private val EditorViewModel.editing get() = state.value.photo!!

    private fun openedModel(): EditorViewModel {
        val uri = Uri.parse("content://test/foto.jpg")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(photo()) }
        val model = EditorViewModel(app)
        compose.setContent { FotoCarftTheme { EditorScreen(model, null) {} } }
        compose.onNodeWithText("Aus der Galerie").assertIsDisplayed()
        screenshot("start")
        model.open(uri)
        waitFor(model) { it.busy == null }
        assertEquals(null, model.state.value.message)
        return model
    }

    private fun slide(name: String, value: Float) =
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and hasContentDescription(name))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }

    @Test
    fun a_photo_is_brightened_and_the_change_undone_redone_and_reset() {
        val model = openedModel()
        val before = brightnessOf(model.editing.picture.bitmap)

        slide("Helligkeit", 60f)
        waitFor(model) { it.photo!!.edits[Control.BRIGHTNESS] == 60f && brightnessOf(it.photo!!.picture.bitmap) > before + 5 }
        assertTrue(model.editing.unsaved)
        screenshot("licht")

        compose.onNodeWithContentDescription("Rückgängig").performClick()
        waitFor(model) { it.photo!!.edits == Edits() && brightnessOf(it.photo!!.picture.bitmap) == before }
        compose.onNodeWithContentDescription("Wiederholen").performClick()
        waitFor(model) { it.photo!!.edits[Control.BRIGHTNESS] == 60f }
        compose.onNodeWithText("Zurücksetzen").performClick()
        waitFor(model) { brightnessOf(it.photo!!.picture.bitmap) == before }
    }

    @Test
    fun the_curve_is_dragged_with_a_finger_as_one_step() {
        val model = openedModel()
        val before = brightnessOf(model.editing.picture.bitmap)
        compose.onNodeWithText("Kurve").performClick()
        compose.onNode(hasContentDescription("Kurve")).performTouchInput {
            down(center)
            for (i in 1..8) moveBy(Offset(0f, -height / 40f))
            up()
        }
        waitFor(model) { it.photo!!.curveMoved() && brightnessOf(it.photo!!.picture.bitmap) > before + 5 }
        assertEquals(1, model.editing.undo.size)
        screenshot("kurve")
        for (tab in listOf("Farbe", "Details")) {
            compose.onNodeWithText(tab).performClick()
            screenshot(tab.lowercase())
        }
    }

    private fun Editing.curveMoved() = edits.curve(Channel.ALL).size == 3

    @Test
    fun a_crop_is_dragged_straightened_and_turned() {
        val model = openedModel()
        val (width, height) = model.editing.picture.bitmap.run { width to height }
        compose.onNodeWithText("Schnitt").performClick()
        waitFor(model) { it.photo!!.whole != null }

        compose.onNodeWithText("1:1").performClick()
        waitFor(model) { it.photo!!.edits.geometry.crop != null }
        slide("Geraderichten", 10f)
        waitFor(model) { it.photo!!.edits.geometry.crop?.angle == 10.0 }
        val straightened = model.editing.edits.geometry.crop!!
        // From the middle outwards nothing but the frame moves.
        compose.onNodeWithContentDescription("Zuschneiderahmen").performTouchInput {
            down(center)
            for (i in 1..5) moveBy(Offset(12f, 0f))
            up()
        }
        waitFor(model) { it.photo!!.edits.geometry.crop!!.x > straightened.x }
        assertEquals(straightened.width, model.editing.edits.geometry.crop!!.width, 1e-6)
        screenshot("schnitt")

        compose.onNodeWithText("Drehen").performClick()
        waitFor(model) { it.photo!!.wholeGeometry.turns == 1 }
        assertEquals(height to width, model.editing.whole!!.bitmap.run { this.width to this.height })

        compose.onNodeWithText("Licht").performClick()
        waitFor(model) { !it.photo!!.cropping && it.photo!!.picture.bitmap.run { this.width == this.height } }
        screenshot("geschnitten")
    }

    @Test
    fun a_photo_is_exported_at_full_size() {
        Photo.open("a.jpg", photo()).use { photo ->
            for (format in listOf("jpg", "png")) {
                Photo.open("b.$format", photo.export(Edits().with(Control.CONTRAST, 20f), format)).use {
                    assertEquals(photo.width to photo.height, it.width to it.height)
                }
            }
        }
    }

    /** The engine refuses what it does not know, so this catches a misspelt or misplaced control. */
    @Test
    fun the_engine_accepts_every_control_at_both_ends() {
        Photo.open("a.jpg", photo()).use { photo ->
            for (control in Control.entries) for (value in listOf(control.min, control.max)) {
                photo.draw(Edits().with(control, value), draft = true)
            }
        }
    }

    @Test
    fun a_file_the_engine_cannot_read_is_an_exception() {
        assertThrows(EngineException::class.java) { Photo.open("a.jpg", "kein Foto".toByteArray()) }
    }
}
