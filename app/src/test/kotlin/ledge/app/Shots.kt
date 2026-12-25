package ledge.app

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.robolectric.RuntimeEnvironment

/** Robolectric qualifiers for a phone, 412 x 892 dp at 2.625 pixels per dp. */
const val PHONE = "w412dp-h892dp-420dpi"

/** Call before `setContent`: switches light and dark. */
fun night(dark: Boolean) = RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")

/** Saves what the activity shows, blur included, as app/build/shots/<name>.png. */
fun AndroidComposeTestRule<*, out ComponentActivity>.shot(name: String): File {
    waitForIdle()
    val view = activity.window.decorView
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    val thread = HandlerThread("shot").apply { start() }
    val done = CountDownLatch(1)
    var result = -1
    runOnUiThread {
        PixelCopy.request(activity.window, bitmap, { result = it; done.countDown() }, Handler(thread.looper))
    }
    check(done.await(20, TimeUnit.SECONDS) && result == PixelCopy.SUCCESS) { "No picture: $result" }
    thread.quit()
    val folder = File(System.getProperty("ledge.shots") ?: "build/shots").apply { mkdirs() }
    return File(folder, "$name.png").also { file ->
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
