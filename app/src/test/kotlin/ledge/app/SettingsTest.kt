package ledge.app

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.MainScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = PHONE)
class SettingsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("settings-test", Context.MODE_PRIVATE)
    private fun newLedge() = Ledge(prefs, MainScope(), "x", java.io.File("unused"), { emptyList<Storage>() to emptyList() })
    private val ledge by lazy { newLedge() }
    private val updater by lazy {
        Updater(prefs, MainScope(), "0.2.0", app.cacheDir, {}, { ledge.message = it }, { throw java.io.IOException() })
    }

    private fun show(dark: Boolean, content: @Composable () -> Unit) {
        night(dark)
        rule.setContent { LedgeTheme(dark) { Box(Modifier.fillMaxSize().glow()) { content() } } }
    }
    private fun tap(text: String) = rule.onNodeWithText(text).performClick()

    @Test fun settingsAreKept() {
        val went = mutableListOf<String>()
        show(false) { SettingsScreen(ledge, updater, { went += "trash" }, { went += "back" }) }
        rule.onNodeWithText("System").assertIsSelected()
        rule.onNodeWithText("Move deleted files to the trash").assertIsOn()
        rule.shot("light-20-settings")
        tap("Dark"); tap("Show hidden files"); tap("Show file name extensions"); tap("Move deleted files to the trash")
        rule.onNodeWithText("Dark").assertIsSelected()
        rule.onNodeWithText("Deleted files are gone for good.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Look for updates every day").performScrollTo().performClick().assertIsOff()
        newLedge().run { assertTrue(theme == Theme.Dark && showHidden && showExtensions && !trash) }
        assertFalse(updater.automatic)
        rule.onNodeWithText("Open the trash").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("trash", "back"), went)
        rule.onNodeWithText("Check for updates").performScrollTo().performClick()
        rule.waitUntil(8000) { rule.waitForIdle(); ledge.message?.startsWith("Couldn't check") == true }
    }

    @Test fun settingsDark() {
        show(true) { SettingsScreen(ledge, updater, {}, {}) }
        rule.shot("dark-20-settings")
    }

    @Test fun linkWithoutBrowser() {
        val opened = mutableListOf<String>()
        val none = object : UriHandler {
            override fun openUri(uri: String) { opened += uri; throw IllegalArgumentException("no browser") }
        }
        show(false) { CompositionLocalProvider(LocalUriHandler provides none) { SettingsScreen(ledge, updater, {}, {}) } }
        rule.onNodeWithText("Source code on GitHub").performScrollTo().performClick()
        rule.shot("light-21-settings-end")
        assertEquals(listOf("https://github.com/kgp-wtf/ledge-android"), opened)
        assertEquals("No app can open this link.", ledge.message)
    }

    private fun item(n: Int, name: String, folder: String, kind: Kind = Kind.File) =
        TrashItem("/t/$n/$name", kind, 240_000L * n, 1_790_000_000L - n * 90_000, name, folder)
    private val all = listOf(
        item(1, "Invoice.pdf", "/storage/emulated/0/Download"),
        item(2, "Old photos", "/storage/emulated/0/DCIM", Kind.Folder),
        item(3, "Beach.jpg", "/storage/emulated/0"),
        item(4, "A very long name of a file that goes on and on until it needs a second line.mp4", "/storage/1234-ABCD/Movies/Holidays/Summer at the lake/Day three"),
    )
    private var items by mutableStateOf<List<TrashItem>?>(null)
    private var busy by mutableStateOf(false)
    private val done = mutableListOf<String>()

    private fun showTrash(dark: Boolean) = show(dark) {
        TrashScreen(items, busy, { done += "restore ${it.size}"; items = items!! - it.toSet() }, { done += "delete ${it.size}"; items = items!! - it.toSet() }, { done += "back" })
    }

    private fun trashTour(dark: Boolean) {
        val s = if (dark) "dark" else "light"
        rule.mainClock.autoAdvance = false // the waiting circle never rests
        showTrash(dark)
        rule.onNodeWithContentDescription("Opening the trash").assertIsDisplayed()
        items = all
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.autoAdvance = true
        rule.onNodeWithText("From Download").assertIsDisplayed()
        rule.onNodeWithText("From Internal storage").assertIsDisplayed()
        rule.shot("$s-22-trash")
        tap("Invoice.pdf"); tap("Old photos")
        rule.onNodeWithText("Invoice.pdf").assertIsSelected()
        rule.onNodeWithText("2 selected").assertIsDisplayed()
        rule.shot("$s-23-trash-selected")
        busy = true
        rule.onNodeWithText("Restore").assertIsNotEnabled()
        rule.onNodeWithText("Delete for good").assertIsNotEnabled()
        busy = false
        tap("Restore")
        assertEquals(listOf("restore 2"), done)

        tap("Beach.jpg"); tap("Delete for good")
        rule.onNodeWithText("can't be undone", substring = true).assertIsDisplayed()
        tap("Delete")
        assertEquals(listOf("restore 2", "delete 1"), done)
        rule.onNodeWithText("Trash").assertIsDisplayed()

        tap("Empty trash")
        rule.onNodeWithText("Empty the trash?").assertIsDisplayed()
        tap("Cancel")
        assertEquals(2, done.size)
        items = emptyList()
        rule.onNodeWithText("The trash is empty").assertIsDisplayed()
        rule.shot("$s-24-trash-empty")
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals("back", done.last())
    }

    @Test fun trashLight() = trashTour(false)
    @Test fun trashDark() = trashTour(true)
}
