package de.fotocarft

import android.os.Environment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val formats = MainActivity.formats(arrayOf("Photoshop", "JPEG"), arrayOf("psd,PSD", "jpg,jpeg,JPG"))

    @Test
    fun aPickedAddressIsTheFileItself() {
        val tablet = Environment.getExternalStorageDirectory().path
        assertEquals("$tablet/DCIM/Camera/a:b.jpg", FilePaths.storagePath("primary:DCIM/Camera/a:b.jpg"))
        assertEquals(tablet, FilePaths.storagePath("primary:"))
        assertEquals("/storage/1A2B-3C4D/x.dng", FilePaths.storagePath("1A2B-3C4D:x.dng"))
        assertNull(FilePaths.storagePath("unknown"))
        assertEquals(42L, FilePaths.mediaId("image:42"))
        assertNull(FilePaths.mediaId("image:x"))
    }

    @Test
    fun aCopyNeverReplacesAFile() {
        assertEquals("a.jpg", FilePaths.free(folder.root, "a.jpg").name)
        folder.newFile("a.jpg")
        folder.newFile("a (2).jpg")
        assertEquals("a (3).jpg", FilePaths.free(folder.root, "a.jpg").name)
    }

    @Test
    fun aSavedFileGetsTheEndingOfItsFormat() {
        assertEquals(listOf(listOf("psd"), listOf("jpg", "jpeg")), formats.map { it.endings })
        assertEquals(1, SaveDialog.start(formats, "Urlaub.JPG"))
        assertEquals(0, SaveDialog.start(formats, "Urlaub.cr3"))
        assertEquals("Urlaub.psd", SaveDialog.fileName("Urlaub", formats[0]))
        assertEquals("Urlaub.jpeg", SaveDialog.fileName("Urlaub.jpeg", formats[1]))
        assertEquals("Urlaub 2.1.jpg", SaveDialog.fileName("Urlaub 2.1", formats[1]))
    }
}
