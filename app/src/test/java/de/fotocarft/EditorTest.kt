package de.fotocarft

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import de.fotocarft.engine.Adjustments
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

    @Test
    fun a_photo_is_opened_brightened_and_reset() {
        val uri = Uri.parse("content://test/foto.jpg")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(photo()) }
        val model = EditorViewModel(app)
        compose.setContent { FotoCarftTheme { EditorScreen(model, null) {} } }
        compose.onNodeWithText("Aus der Galerie").assertIsDisplayed()
        screenshot("start")

        model.open(uri)
        waitFor(model) { it.busy == null }
        assertEquals(null, model.state.value.message)
        val before = brightnessOf(model.state.value.preview!!)
        compose.onNodeWithContentDescription("Foto").assertIsDisplayed()

        val slider = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        compose.onNode(slider and hasContentDescription("Helligkeit"))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(60f) }
        waitFor(model) { it.adjustments.brightness == 60f && brightnessOf(it.preview!!) > before + 5 }
        assertTrue(model.state.value.unsaved)
        screenshot("editor")

        compose.onNodeWithText("Zurücksetzen").performClick()
        waitFor(model) { brightnessOf(it.preview!!) == before }
    }

    @Test
    fun a_photo_is_exported_at_full_size() {
        Photo.open("a.jpg", photo()).use { photo ->
            for (format in listOf("jpg", "png")) {
                Photo.open("b.$format", photo.export(Adjustments(contrast = 20f), format)).use {
                    assertEquals(photo.width to photo.height, it.width to it.height)
                }
            }
        }
    }

    @Test
    fun a_file_the_engine_cannot_read_is_an_exception() {
        assertThrows(EngineException::class.java) { Photo.open("a.jpg", "kein Foto".toByteArray()) }
    }
}
