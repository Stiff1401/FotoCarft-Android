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
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import de.fotocarft.engine.Action
import de.fotocarft.engine.Brush
import de.fotocarft.engine.Channel
import de.fotocarft.engine.Control
import de.fotocarft.engine.Edits
import de.fotocarft.engine.EngineException
import de.fotocarft.engine.Photo
import de.fotocarft.engine.Placing
import de.fotocarft.engine.SelectMode
import de.fotocarft.engine.Shape
import de.fotocarft.engine.Spot
import de.fotocarft.engine.TextStyle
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

    private val Photo.size get() = layers(0).run { width to height }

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
        waitFor(model) { it.photo!!.edits.looks.isEmpty() && brightnessOf(it.photo!!.picture.bitmap) == before }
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
                Photo.open("b.$format", photo.export(Edits(layer = photo.firstLayer).with(Control.CONTRAST, 20f), format)).use {
                    assertEquals(photo.size, it.size)
                }
            }
        }
    }

    /** The engine refuses what it does not know, so this catches a misspelt or misplaced control. */
    @Test
    fun the_engine_accepts_every_control_at_both_ends() {
        Photo.open("a.jpg", photo()).use { photo ->
            for (control in Control.entries) for (value in listOf(control.min, control.max)) {
                photo.draw(Edits(layer = photo.firstLayer).with(control, value), draft = true)
            }
        }
    }

    /** The engine refuses what it does not know, so this catches a misspelt step. */
    @Test
    fun the_engine_accepts_every_step() {
        val picture = File.createTempFile("bild", ".jpg").apply { writeBytes(photo()) }
        val points = listOf(Spot(0.4f, 0.4f), Spot(0.5f, 0.5f))
        Photo.open("a.jpg", photo()).use { photo ->
            var edits = Edits(layer = photo.firstLayer)
            fun take(action: Action) {
                edits = edits.after(photo.apply(edits, action, listOf(edits.revision)))
            }
            for (brush in Brush.entries - Brush.HIDE - Brush.SHOW) take(Action.stroke(brush, points, 0.03f, 0.5f, 1f, "#ff0000", Spot(0.2f, 0.2f)))
            // The gradient has no motif to find.
            for (shape in Shape.entries - Shape.SUBJECT - Shape.SKY) take(Action.select(shape, points + Spot(0.5f, 0.3f), SelectMode.ADD, 0.05f, 0.1f))
            take(Action.select(Shape.RECT, points, SelectMode.REPLACE))
            take(Action.INVERT_SELECTION)
            take(Action.INVERT_SELECTION)
            take(Action.feather(0.01f))
            val selected = edits
            for (action in listOf(Action.FILL_FROM_AROUND, Action.CLEAR, Action.COPY_SELECTION, Action.EDIT_SELECTION, Action.ADD_MASK, Action.DESELECT)) {
                edits = selected
                edits = edits.after(photo.apply(edits, action, listOf(edits.revision)))
            }
            val steps = listOf(
                Action.fill("#00ff00"), Action.stroke(Brush.HIDE, points, 0.1f, 0.5f, 1f), Action.stroke(Brush.SHOW, points, 0.05f, 0.5f, 1f),
                Action.INVERT_MASK, Action.DELETE_MASK, Action.ADD_LAYER, Action.addPicture(picture.path), Action.DUPLICATE, Action.LOWER, Action.RAISE,
                Action.visible(false), Action.visible(true), Action.opacity(0.5f), Action.blend("Soft Light"),
                Action.transform(Placing(0.1f, 0.1f, 0.5f, 20f)), Action.MERGE_DOWN, Action.DELETE,
                Action.addText("Hallo", Spot(0.5f, 0.5f), TextStyle()), Action.editText("Welt", TextStyle(align = "left")),
            )
            steps.forEach(::take)
            assertEquals("Welt", photo.layers(edits.revision)[edits.layer]!!.text)
            assertTrue(Photo.fonts().contains(TextStyle().font))
            assertTrue(photo.export(edits, "psd").size > 1000)
        }
        picture.delete()
    }

    private fun swipe(first: Offset, second: Offset = Offset.Zero) = compose.onNodeWithContentDescription("Foto").performTouchInput {
        down(center)
        moveBy(first)
        if (second != Offset.Zero) moveBy(second)
        up()
    }

    private fun waitForStep(model: EditorViewModel, done: (Editing) -> Boolean) = waitFor(model) {
        val photo = it.photo!!
        !photo.working && photo.layers.revision == photo.edits.revision && photo.marks.isEmpty() && done(photo)
    }

    @Test
    fun strokes_are_taken_one_after_the_other_and_undone() {
        val model = openedModel()
        compose.onNodeWithText("Retusche").performClick()
        swipe(Offset(40f, 0f), Offset(40f, 0f))
        swipe(Offset(0f, 60f))
        waitForStep(model) { it.undo.size == 2 }
        assertEquals(1, model.editing.layers.list.size)
        screenshot("retusche")

        compose.onNodeWithText("Malen").performClick()
        swipe(Offset(200f, 0f), Offset(200f, 100f))
        waitForStep(model) { it.layers.list.size == 2 }
        val white = model.editing.picture.bitmap.run { getPixel(width / 2 + 40, height / 2) }
        assertTrue("$white", white and 0xFF > 240)
        // The next stroke goes on the same layer.
        swipe(Offset(0f, 200f))
        waitForStep(model) { it.undo.size == 5 }
        assertEquals(2, model.editing.layers.list.size)
        repeat(5) { compose.onNodeWithContentDescription("Rückgängig").performClick() }
        waitForStep(model) { it.layers.list.size == 1 && it.layers.revision == 0 }
    }

    @Test
    fun two_fingers_zoom_instead_of_painting() {
        val model = openedModel()
        compose.onNodeWithText("Retusche").performClick()
        compose.onNodeWithContentDescription("Foto").performTouchInput {
            down(0, center)
            moveBy(0, Offset(5f, 0f))
            down(1, center + Offset(100f, 0f))
            for (i in 1..5) moveBy(1, Offset(60f, 0f))
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertTrue(model.editing.undo.isEmpty() && !model.editing.working)
    }

    @Test
    fun light_changes_only_where_something_is_selected() {
        val model = openedModel()
        compose.onNodeWithText("Auswahl").performClick()
        compose.onNodeWithText("Rechteck").performClick()
        swipe(Offset(300f, 200f))
        waitForStep(model) { it.layers.selection && it.overlay != null }
        screenshot("auswahl")
        val picture = { model.editing.picture.bitmap }
        val inside = picture().run { getPixel(width / 2 + 50, height / 2 + 50) and 0xFF }
        val outside = picture().run { getPixel(width / 2 - 50, height / 2 - 50) and 0xFF }
        compose.onNodeWithText("Nur hier Licht und Farbe ändern").performScrollTo().performClick()
        waitForStep(model) { it.layers.list.size == 2 && !it.layers.selection }
        slide("Helligkeit", 80f)
        waitFor(model) { picture().run { getPixel(width / 2 + 50, height / 2 + 50) and 0xFF } > inside + 15 }
        // A draft is smaller, so its pixel lies a few levels along the gradient.
        assertEquals(outside.toFloat(), picture().run { getPixel(width / 2 - 50, height / 2 - 50) and 0xFF }.toFloat(), 4f)
        screenshot("bereich")
    }

    @Test
    fun a_text_layer_is_added_moved_and_masked() {
        val model = openedModel()
        compose.onNodeWithText("Text").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Hallo Welt")
        compose.onNodeWithText("Text hinzufügen").performScrollTo().performClick()
        waitForStep(model) { it.layer?.text == "Hallo Welt" }
        val before = model.editing.picture.bitmap
        swipe(Offset(0f, 100f), Offset(0f, 200f))
        waitForStep(model) { it.undo.size == 2 && !it.picture.bitmap.sameAs(before) }
        assertEquals(null, model.editing.pending)
        screenshot("text")

        compose.onNodeWithText("Ebenen").performClick()
        waitForStep(model) { it.thumbnails.size == 2 }
        compose.onNodeWithText("Maske hinzufügen").performScrollTo().performClick()
        waitForStep(model) { it.layer?.mask == true && it.overlay != null }
        swipe(Offset(100f, 200f))
        waitForStep(model) { it.undo.size == 4 }
        screenshot("ebenen")
        compose.onNodeWithText("Verschieben, skalieren, drehen").performScrollTo().performClick()
        slide("Größe", 150f)
        waitFor(model) { it.photo!!.pending != null }
        compose.onNodeWithText("Übernehmen").performScrollTo().performClick()
        waitForStep(model) { it.undo.size == 5 && it.pending == null }
        compose.onNodeWithContentDescription("Ebene löschen").performScrollTo().performClick()
        waitForStep(model) { it.layers.list.size == 1 }
        assertEquals(null, model.state.value.message)
    }

    @Test
    fun a_file_the_engine_cannot_read_is_an_exception() {
        assertThrows(EngineException::class.java) { Photo.open("a.jpg", "kein Foto".toByteArray()) }
    }
}
