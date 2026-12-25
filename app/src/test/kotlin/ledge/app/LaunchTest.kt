package ledge.app

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Opens the app as a phone does. The test tool has no "All files access", so only before Android 11. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 29])
class LaunchTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun asksForAccess() {
        ActivityScenario.launch(MainActivity::class.java).use { rule.onNodeWithText("Allow access").assertIsDisplayed() }
    }

    @Test fun opens() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("ledge", 0).edit().putBoolean("updates", false).commit()
        shadowOf(app).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        ActivityScenario.launch(MainActivity::class.java).use {
            rule.waitUntil(8000) { rule.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().isNotEmpty() }
        }
    }
}
