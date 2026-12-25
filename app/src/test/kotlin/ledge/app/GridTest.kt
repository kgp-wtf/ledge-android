package ledge.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = PHONE)
class GridTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var root: File
    private val tapped = mutableListOf<String>()
    private var picked by mutableStateOf(setOf("Beach.jpg"))
    private var closed by mutableStateOf(emptySet<String>())
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("grid", Context.MODE_PRIVATE)

    @Before fun files() {
        @Suppress("DEPRECATION")
        val types = shadowOf(android.webkit.MimeTypeMap.getSingleton())
        mapOf("jpg" to "image/jpeg", "png" to "image/png", "pdf" to "application/pdf", "mp3" to "audio/mpeg", "mp4" to "video/mp4")
            .forEach { (end, type) -> types.addExtensionMimeTypeMapping(end, type) }
        root = Files.createTempDirectory("ledge-grid-").toFile()
        picture("Beach.jpg", 0xff008080.toInt(), 600, 400)
        picture("Garden.png", 0xff2e8b57.toInt(), 400, 700)
    }

    @After fun clean() { root.deleteRecursively() }

    private fun picture(name: String, color: Int, w: Int, h: Int) {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).run {
            drawColor(color)
            drawCircle(w / 2f, h / 2f, 120f, Paint().apply { this.color = -1 })
        }
        val kind = if (name.endsWith("png")) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        File(root, name).outputStream().use { bitmap.compress(kind, 90, it) }
    }

    private fun item(group: String, name: String, kind: Kind = Kind.File) =
        FileItem(group, kind, File(root, name).length().coerceAtLeast(1000), 1_798_000_000, name)

    private val groups by lazy {
        listOf(
            item("Folders", "Camera", Kind.Folder), item("Folders", "Summer in the mountains 2026", Kind.Folder),
            item("Pictures", "Beach.jpg"), item("Pictures", "Garden.png"), item("Pictures", "Lost.jpg"),
            item("Other files", "Holiday song.mp3"), item("Other files", "Trip video.mp4"),
            item("Other files", "A very long name that cannot fit into two lines of a tile.pdf"), item("Other files", "Old.zip"),
        ).groupBy { it.group }
    }

    private fun show(dark: Boolean, real: Boolean = true) {
        night(dark)
        rule.setContent {
            LedgeTheme {
                Box(Modifier.fillMaxSize().glow()) {
                    FileGrid(
                        groups, closed, root.path.replace('\\', '/'), picked, false, LazyGridState(), PaddingValues(top = 40.dp, bottom = 80.dp),
                        { closed = if (it in closed) closed - it else closed + it }, { tapped += it.name },
                        { picked = if (it.name in picked) picked - it.name else picked + it.name }, real,
                    )
                }
            }
        }
        rule.waitForIdle()
        Thread.sleep(500) // for the pictures
    }

    @Test fun light() {
        show(false)
        rule.shot("grid-light")
        rule.onNodeWithText("Garden").performClick()
        assertEquals(listOf("Garden.png"), tapped)
        rule.onNodeWithText("Garden").performTouchInput { longClick() }
        assertEquals(setOf("Beach.jpg", "Garden.png"), picked)
        rule.onNodeWithText("Garden").assertIsSelected()
        rule.onNodeWithText("Pictures").performClick()
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("Garden").fetchSemanticsNodes().size)
        rule.onNodeWithText("Holiday song").assertExists()
        rule.onNodeWithText("Pictures").performClick()
        rule.onNodeWithText("Garden").assertExists()
    }

    @Test fun dark() {
        show(true)
        rule.shot("grid-dark")
    }

    /** The test tool can only decode pictures as Android 9 does, at least on Windows. */
    @Test @Config(sdk = [28]) fun pictures() {
        show(true)
        val shot = android.graphics.BitmapFactory.decodeFile(rule.shot("grid-pictures").path)
        // The green of Garden.png fills the corner of its tile, beside the white circle.
        val box = rule.onNodeWithText("Garden").fetchSemanticsNode().boundsInRoot
        assertEquals(0xff2e8b57.toInt(), shot.getPixel(box.left.toInt() + 30, box.center.y.toInt() - 40))
    }

    @Test fun insideZip() {
        show(false, real = false)
        rule.shot("grid-unreal")
    }

    @Test fun favoriteTiles() {
        val list = listOf("Trips", "Work: a rather long folder name", "Books").map { Shortcut("/x/$it", it, Glyph.Folder) }
        val opened = mutableListOf<String>()
        night(true)
        rule.setContent { LedgeTheme { Column(Modifier.fillMaxSize().glow().padding(16.dp)) { FavoriteTiles(list) { opened += it } } } }
        rule.shot("grid-favorites")
        rule.onNodeWithText("Books").performClick()
        assertEquals(listOf("/x/Books"), opened)
    }

    @Test fun favoritesAreKept() {
        val odd = "/s/a, \"b\"\n[c]|ü"
        val f = Favorites(prefs)
        listOf("/s/Trips", odd, "/s/Trips/2026", "/s/Trips 2").forEach(f::toggle)
        assertTrue(f.has(odd) && !f.has("/s"))
        f.moved("/s/Trips", "/t/Travel")
        val want = listOf("/t/Travel", odd, "/t/Travel/2026", "/s/Trips 2")
        assertEquals(want, f.all)
        assertEquals(want, Favorites(prefs).all)
        f.removed("/t/Travel")
        f.toggle(odd)
        assertEquals(listOf("/s/Trips 2"), Favorites(prefs).all)
        prefs.edit().putString("favorites", "broken").commit()
        assertEquals(emptyList<String>(), Favorites(prefs).all)
    }
}
