package ledge.app

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onRoot
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.coroutines.MainScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The real screens on the real Rust code, in a new folder of its own. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = PHONE)
class AppTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var root: File
    private lateinit var cache: File
    private lateinit var ledge: Ledge
    private val opened = mutableListOf<String>()
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("test", Context.MODE_PRIVATE)
    private fun File.slashes() = path.replace('\\', '/')

    @Before fun files() {
        val types = shadowOf(android.webkit.MimeTypeMap.getSingleton())
        mapOf("jpg" to "image/jpeg", "pdf" to "application/pdf", "mp3" to "audio/mpeg", "mp4" to "video/mp4", "txt" to "text/plain", "zip" to "application/zip")
            .forEach { (end, type) -> types.addExtensionMimeTypeMapping(end, type) }
        root = Files.createTempDirectory("ledge-app-").toFile()
        cache = Files.createTempDirectory("ledge-cache-").toFile()
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        fun file(path: String, size: Int, age: Long) = File(root, path).run {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(size))
            setLastModified(now - age * day)
        }
        file("Download/Invoice.pdf", 240_000, 0)
        file("Download/Holiday song.mp3", 5_400_000, 0)
        file("Download/Meeting notes.txt", 1_800, 1)
        file("Download/Trip video.mp4", 9_000_000, 40)
        for (n in 1..12) file("Download/Old report $n.pdf", 50_000 * n, 400L + n)
        file("Download/.secret", 5, 2)
        file("Documents/Taxes/2025.pdf", 1000, 9)
        val picture = BufferedImage(300, 200, BufferedImage.TYPE_INT_RGB).apply {
            createGraphics().run { color = Color(0, 128, 128); fillRect(0, 0, 300, 200); color = Color.WHITE; fillOval(110, 60, 80, 80) }
        }
        ImageIO.write(picture, "jpg", File(root, "Download/Beach.jpg"))
        ledge = Ledge(prefs, MainScope(), "${root.slashes()}/Download", cache, {
            listOf(Storage(root.slashes(), "Internal storage", false, 41_000_000_000, 128_000_000_000)) to listOf(
                Shortcut("${root.slashes()}/Download", "Downloads", Glyph.Download),
                Shortcut("${root.slashes()}/Pictures", "Pictures", Glyph.Picture),
                Shortcut("${root.slashes()}/Documents", "Documents", Glyph.Document),
            )
        })
    }

    @After fun clean() { root.deleteRecursively(); cache.deleteRecursively() }

    private val answers = mutableMapOf<String, ByteArray>()
    private val installed = mutableListOf<ByteArray>()
    private val updater by lazy {
        Updater(
            prefs, MainScope(), "0.2.0", cache, { installed += it.readBytes() }, { ledge.message = it },
            { address -> answers[address.removePrefix(Updater.RELEASES)]?.let { Download(it.inputStream(), it.size.toLong()) } ?: throw java.io.IOException() },
        )
    }

    private fun release(version: String, apk: ByteArray, told: ByteArray = apk) {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(told).joinToString("") { "%02x".format(it) }
        answers["/latest/download/update.txt"] = "version=$version\nsha256=$hash\n".toByteArray()
        answers["/download/v$version/Ledge-Android-$version.apk"] = apk
    }

    @Test fun updates() {
        start()
        rule.onNodeWithContentDescription("Settings").performClick()
        waitFor("Check for updates")
        rule.onNodeWithText("Check for updates").performScrollTo().performClick(); waitFor("Couldn't check")
        release("0.2.0", byteArrayOf(1))
        rule.onNodeWithText("Check for updates").performScrollTo().performClick(); waitFor("up to date")
        release("0.10.0", ByteArray(300_000) { it.toByte() })
        rule.onNodeWithText("Check for updates").performScrollTo().performClick(); waitFor("Ledge 0.10.0 is out")
        rule.shot("light-13-update")
        tap("Update")
        until { installed.size == 1 }
        assertEquals(300_000, installed[0].size)

        // Changed on the way: not installed, and not kept.
        release("0.11.0", byteArrayOf(1, 2), told = byteArrayOf(1, 3))
        updater.later()
        rule.onNodeWithText("Check for updates").performScrollTo().performClick(); waitFor("Ledge 0.11.0 is out")
        tap("Update"); waitFor("damaged")
        assertEquals(1, installed.size)
        assertFalse(File(cache, "update.apk").exists())
    }

    @Test fun quietChecks() {
        release("0.3.0", byteArrayOf(1))
        updater.automatic(false)
        updater.checkQuietly()
        assertFalse(updater.checking)
        updater.automatic(true)
        updater.checkQuietly()
        until { updater.found?.version == "0.3.0" }
        updater.later()
        updater.checkQuietly() // already looked today
        assertFalse(updater.checking)
    }

    @Test fun readsVersions() {
        val hash = "a".repeat(64)
        assertEquals(Release("1.2.3", hash), Updater.parse("version=1.2.3\r\nsha256=$hash\r\n"))
        for (bad in listOf("", "version=1.2.3", "version=../x\nsha256=$hash", "version=1.2\nsha256=$hash", "version=1.2.3\nsha256=abc", "<html>")) {
            assertEquals(bad, null, Updater.parse(bad))
        }
        assertTrue(Updater.isNewer("0.10.0", "0.9.9") && Updater.isNewer("1.0.0", "0.99.0"))
        assertFalse(Updater.isNewer("0.2.0", "0.2.0") || Updater.isNewer("0.1.9", "0.2.0") || Updater.isNewer("x", "0.2.0"))
    }

    private fun start(dark: Boolean = false) {
        night(dark)
        rule.setContent { LedgeTheme { Screen(ledge, Doors({ opened += it }, { opened += it }), updater) } }
        ledge.refresh()
        waitFor("Internal storage")
    }

    private fun waitFor(text: String) = rule.waitUntil(8000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun until(done: () -> Boolean) = rule.waitUntil(8000) {
        rule.waitForIdle() // lets the main thread run
        done()
    }
    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun hold(text: String) = rule.onNodeWithText(text).performTouchInput { longClick() }

    private fun tour(dark: Boolean) {
        val s = if (dark) "dark" else "light"
        start(dark)
        rule.shot("$s-1-home")
        tap("Downloads")
        waitFor("Invoice")
        rule.onNodeWithText("Today").assertIsDisplayed()
        rule.onNodeWithText("Yesterday").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText(".secret").fetchSemanticsNodes().size)
        Thread.sleep(400)
        rule.shot("$s-2-downloads")
        rule.onRoot().performTouchInput { swipeUp(centerY, centerY - 330f) }
        rule.shot("$s-3-scrolled")
        hold("Meeting notes")
        tap("Trip video")
        rule.onNodeWithText("2 selected").assertIsDisplayed()
        tap("Old report 1"); tap("Old report 2")
        rule.shot("$s-4-neighbours")
        tap("Old report 1"); tap("Old report 2")
        rule.shot("$s-4-selected")
        tap("More")
        waitFor("Compress")
        rule.shot("$s-5-more")
        tap("Compress to ZIP file")
        until { File(root, "Download/Download.zip").exists() && ledge.work == null }
        waitFor("Made")
        rule.shot("$s-6-made")
    }

    @Test fun tourLight() = tour(false)
    @Test fun tourDark() = tour(true)

    @Test fun moveRenameDelete() {
        start()
        tap("Downloads"); waitFor("Invoice")
        hold("Invoice"); tap("Move")
        waitFor("1 item to move")
        rule.onNodeWithContentDescription("Back").performClick()
        tap("Documents"); waitFor("Taxes")
        rule.shot("light-7-paste")
        tap("Move here")
        until { File(root, "Documents/Invoice.pdf").exists() && ledge.work == null }
        assertFalse(File(root, "Download/Invoice.pdf").exists())
        waitFor("Invoice")
        assertEquals(null, ledge.held)

        // Robolectric can't settle a dialog with a text field; see nameForm.
        ledge.rename(ledge.here.files!!.first { it.name == "Invoice.pdf" }, "Bill.pdf")
        until { File(root, "Documents/Bill.pdf").exists() }
        waitFor("Bill")

        ledge.trash(false)
        hold("Taxes"); tap("Delete")
        waitFor("can't be undone")
        rule.shot("light-9-delete")
        tap("Cancel")
        assertTrue(File(root, "Documents/Taxes/2025.pdf").exists())
        tap("Delete")
        waitFor("can't be undone")
        rule.onAllNodesWithText("Delete")[1].performClick()
        until { !File(root, "Documents/Taxes").exists() && ledge.work == null }
        assertTrue(File(root, "Documents/Bill.pdf").exists())
    }

    @Test fun trashAndBack() {
        start()
        tap("Documents"); waitFor("Taxes")
        ledge.favorites.toggle("${root.slashes()}/Documents/Taxes")
        hold("Taxes"); tap("Delete")
        until { !File(root, "Documents/Taxes").exists() && ledge.work == null }
        waitFor("to the trash")
        assertTrue(ledge.favorites.all.isEmpty())
        ledge.openPage(Page.Trash)
        waitFor("Taxes")
        assertEquals("Documents", nameOf(ledge.trashed!!.single().folder))
        rule.shot("light-14-trash")
        ledge.restore(ledge.trashed!!)
        until { File(root, "Documents/Taxes/2025.pdf").exists() && ledge.work == null && ledge.trashed?.isEmpty() == true }
    }

    @Test fun looksIntoZip() {
        val zip = File(root, "Documents/Trip.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { out ->
            for ((name, text) in listOf("plan.txt" to "go", "photos/one.txt" to "1", "photos/day 2/two.txt" to "22")) {
                out.putNextEntry(java.util.zip.ZipEntry(name)); out.write(text.toByteArray()); out.closeEntry()
            }
        }
        start()
        tap("Documents"); waitFor("Trip")
        tap("Trip"); waitFor("plan")
        rule.shot("light-15-zip")
        tap("photos"); waitFor("day 2")
        rule.shot("light-16-zip-inside")
        tap("one")
        until { opened.size == 1 }
        assertEquals("1", File(opened[0]).readText())
        assertTrue(opened[0].startsWith(cache.slashes()))

        // One folder out of it, into another place.
        hold("day 2"); tap("Extract to\u2026")
        waitFor("1 item to extract")
        ledge.home(); waitFor("Downloads")
        tap("Downloads"); waitFor("Extract here")
        tap("Extract here")
        until { File(root, "Download/day 2/two.txt").exists() && ledge.work == null }
        assertEquals("22", File(root, "Download/day 2/two.txt").readText())

        ledge.home(); waitFor("Documents")
        tap("Documents"); waitFor("Trip")
        tap("Trip"); waitFor("plan")
        rule.onNodeWithContentDescription("Extract all").performClick()
        until { File(root, "Documents/Trip/photos/one.txt").exists() && ledge.work == null }
    }

    @Test fun favoritesAndGrid() {
        start()
        tap("Documents"); waitFor("Taxes")
        hold("Taxes"); tap("More"); waitFor("Add to favorites"); tap("Add to favorites")
        ledge.rename(ledge.here.files!!.first { it.name == "Taxes" }, "Tax papers")
        until { ledge.favorites.has("${root.slashes()}/Documents/Tax papers") }
        ledge.home(); waitFor("Favorites"); waitFor("Tax papers")
        rule.shot("light-17-favorites")
        tap("Downloads"); waitFor("Invoice")
        ledge.grid(true)
        rule.waitForIdle()
        rule.shot("light-18-grid")
        rule.onNodeWithText("Holiday song").performTouchInput { longClick() }
        assertEquals(setOf("Holiday song.mp3"), ledge.selected)
        tap("Invoice")
        rule.shot("light-19-grid-selected")
        assertFalse(ledge.gridOf("${root.slashes()}/Documents"))
    }

    @Test fun newFolderSearchAndOpen() {
        start()
        tap("Documents"); waitFor("Taxes")
        ledge.newFolder("a/b")
        waitFor("can't contain")
        ledge.newFolder("Letters")
        until { File(root, "Documents/Letters").isDirectory }
        waitFor("Letters")
        tap("Letters"); waitFor("empty")
        rule.shot("light-10-empty")
        rule.onNodeWithText("Home").performClick()
        tap("Downloads"); waitFor("Invoice")
        rule.onNodeWithContentDescription("Search this folder").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("BEACH")
        until { ledge.shown(ledge.here).size == 1 }
        rule.shot("light-11-search")
        rule.onNodeWithText("Beach").performClick()
        assertEquals(listOf("${root.slashes()}/Download/Beach.jpg"), opened)
        assertTrue(ledge.back()); assertEquals(null, ledge.search)
    }

    @Test fun viewsAreKept() {
        start()
        tap("Downloads"); waitFor("Invoice")
        tap("Today")
        rule.waitUntil(8000) { rule.onAllNodesWithText("Invoice").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithContentDescription("Sort, group and view").performClick()
        waitFor("Group this folder by")
        rule.shot("light-12-view")
        ledge.groupBy(Group.Type)
        ledge.extensions(true); ledge.hidden(true)
        until { ledge.here.files!!.any { it.name == ".secret" } }
        assertEquals(Group.Type, ledge.groupOf("${root.slashes()}/Download"))
        assertEquals(Group.None, ledge.groupOf("${root.slashes()}/Documents"))
        val again = Ledge(prefs, MainScope(), "x", cache, { emptyList<Storage>() to emptyList() })
        assertTrue(again.showHidden && again.showExtensions)
        assertEquals(Group.Type, again.groupOf("${root.slashes()}/Download"))
    }

    @Test fun tidiesOnlyItsOwnLeftovers() {
        File(root, "Documents/.ledge-part-12-3").run { mkdirs(); resolve("half").writeText("x") }
        File(root, "Documents/.ledge-part-mine").mkdirs()
        prefs.edit().putString("unfinished", "${root.slashes()}/Documents").commit()
        start()
        ledge.tidy()
        until { !File(root, "Documents/.ledge-part-12-3").exists() }
        assertTrue(File(root, "Documents/.ledge-part-mine").exists() && File(root, "Documents/Taxes/2025.pdf").exists())
    }

    @Test fun nameForm() {
        val typed = mutableListOf<String>()
        rule.setContent { LedgeTheme { NameForm("Rename", "Invoice", ".pdf", "Rename", {}) { typed += it } } }
        rule.onNodeWithText(".pdf").assertIsDisplayed()
        // The old name is selected, so typing replaces it.
        rule.onNode(hasSetTextAction()).assertIsFocused().performTextInput(" ")
        rule.onAllNodesWithText("Rename")[1].performClick()
        assertEquals(emptyList<String>(), typed)
        rule.onNode(hasSetTextAction()).performTextInput("Bill")
        rule.shot("light-8-rename")
        rule.onAllNodesWithText("Rename")[1].performClick()
        assertEquals(listOf("Bill"), typed)
    }

    @Test fun welcome() {
        rule.setContent { LedgeTheme { Welcome {} } }
        rule.shot("light-0-welcome")
    }
}
