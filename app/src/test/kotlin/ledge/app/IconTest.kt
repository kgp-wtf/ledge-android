package ledge.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws the icon with Android's own code. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28, 36], qualifiers = "xxxhdpi")
class IconTest {
    @Test fun icon() {
        val app = RuntimeEnvironment.getApplication()
        val icon = app.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
        val picture = Bitmap.createBitmap(288, 288, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, 288, 288)
        icon.draw(Canvas(picture))
        File("build/shots").mkdirs()
        File("build/shots/icon-${android.os.Build.VERSION.SDK_INT}.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // A light background, the light L on the left, and the dark folder in the middle.
        fun light(x: Int, y: Int) = android.graphics.Color.luminance(picture.getPixel(x, y))
        assertTrue(light(144, 20) > 0.8f)
        assertTrue(light(60, 144) > 0.35f)
        assertTrue(light(160, 130) < 0.1f)
    }
}
