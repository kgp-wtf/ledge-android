package ledge.app

import android.graphics.RuntimeShader
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = PHONE, sdk = [28, 31, 33, 36])
class GlassTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val api = Build.VERSION.SDK_INT

    private fun contrast(a: Color, b: Color): Float {
        val (x, y) = a.luminance() + 0.05f to b.luminance() + 0.05f
        return maxOf(x, y) / minOf(x, y)
    }

    /**
     * Robolectric's Android 13 has an older shader compiler than real phones: it refuses even
     * "behind.eval(p)". So there this shows what happens on a phone that can't compile the lens.
     */
    @Test fun rightGlassForThisAndroid() {
        assertEquals(if (api < 31) Glass.Solid else if (api < 36) Glass.Blurred else Glass.Bent, glassHere)
    }

    /** The rest of the lens is fine for the older compiler too, once it is asked in its own words. */
    @Test fun olderCompilerTakesTheLens() {
        if (api != 33) return
        assertTrue(runCatching { RuntimeShader("uniform shader behind; half4 main(float2 p) { return behind.eval(p); }") }.isFailure)
        RuntimeShader(LENS.replace("behind.eval(", "sample(behind, "))
    }

    /** Blurring and bending only move colours, so black and white are the worst there is. */
    @Test fun textStaysReadable() {
        val seen = mutableListOf<Look>()
        rule.setContent {
            LedgeTheme(true) { seen += look }
            LedgeTheme(false) { seen += look }
        }
        rule.waitForIdle()
        assertEquals(setOf(true, false), seen.map { it.dark }.toSet())
        for (l in seen) for (kind in Glass.entries) for (behind in listOf(Color.White, Color.Black, Color.Red, Color.Green, Color.Blue, Color.Yellow)) {
            val glass = tintOf(l, kind).compositeOver(behind)
            for (text in listOf(l.text, l.dim)) {
                assertTrue("dark=${l.dark} $kind over $behind: ${contrast(text, glass)}", contrast(text, glass) >= 4.5f)
            }
        }
    }

    private fun scene(dark: Boolean, scroll: LazyListState, plain: Color? = null, seen: (Look) -> Unit = {}) = rule.setContent {
        LedgeTheme(dark) {
            seen(look)
            val backdrop = rememberBackdrop()
            val moving = { scroll.firstVisibleItemScrollOffset; scroll.firstVisibleItemIndex; Unit }
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().backdrop(backdrop).glow()) {
                    val colors = listOf(Color(0xffe53935), Color(0xff1e88e5), Color.White, Color(0xff43a047), Color.Black, Color(0xfffdd835), Color(0xff8e24aa))
                    LazyColumn(Modifier.fillMaxSize(), scroll) {
                        items(60) { row ->
                            if (plain != null) Box(Modifier.fillMaxWidth().height(40.dp).background(plain))
                            else Row(Modifier.fillMaxWidth().height(40.dp).padding(3.dp), Arrangement.spacedBy(6.dp)) {
                                for (n in 0..4) Box(Modifier.weight(1f).fillMaxSize().background(colors[(row * 3 + n) % 7]))
                                Text("Row $row", color = look.text, fontSize = 18.sp)
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().glass(backdrop, null, moving).height(100.dp).padding(16.dp)) {
                    Text("Download", color = look.text, fontSize = 20.sp)
                    Text("Home  Internal storage", Modifier.padding(top = 18.dp), look.dim, fontSize = 14.sp)
                }
                Column(Modifier.align(Alignment.BottomCenter).padding(12.dp), Arrangement.spacedBy(14.dp)) {
                    for (height in listOf(58, 76)) {
                        Row(
                            Modifier.fillMaxWidth().glass(backdrop, RoundedCornerShape(22.dp), moving).height(height.dp).padding(horizontal = 18.dp),
                            Arrangement.SpaceBetween, Alignment.CenterVertically,
                        ) {
                            Text("3 items to copy", color = look.text, fontSize = 15.sp)
                            Text("Cancel", color = look.dim, fontSize = 15.sp)
                        }
                    }
                }
            }
        }
    }

    private fun tour(dark: Boolean) {
        val scroll = LazyListState()
        night(dark)
        scene(dark, scroll)
        val name = "glass-$api-${if (dark) "dark" else "light"}"
        val before = ImageIO.read(rule.shot("$name-1"))
        rule.runOnUiThread { runBlocking { scroll.scrollToItem(3, 47) } }
        val after = ImageIO.read(rule.shot("$name-2"))
        // The glass follows what moves behind it.
        val y = after.height - 60
        if (api >= 31) assertTrue((100 until 900 step 20).any { before.getRGB(it, y) != after.getRGB(it, y) })
    }

    @Test fun light() = tour(false)
    @Test fun dark() = tour(true)

    /** The drawn pixels too, from 8 dp inside the edges on: no text comes closer than that. */
    private fun measured(dark: Boolean, behind: Color) {
        lateinit var l: Look
        val scroll = LazyListState()
        night(dark)
        scene(dark, scroll, behind) { l = it }
        val image = ImageIO.read(rule.shot("glass-$api-over-${if (dark) "white" else "black"}"))
        val dp = rule.density.density
        val bottom = image.height - 12 * dp
        val rows = (0..(92 * dp).toInt()) + ((bottom - 68 * dp).toInt()..(bottom - 8 * dp).toInt())
        val worst = rows.minOf { contrast(l.dim, Color(image.getRGB(image.width / 2 + 60, it))) }
        println("glass $api dark=$dark worst contrast $worst")
        assertTrue("$worst", worst >= 4.5f)
    }

    @Test fun drawnOverWhite() = measured(true, Color.White)
    @Test fun drawnOverBlack() = measured(false, Color.Black)
}
