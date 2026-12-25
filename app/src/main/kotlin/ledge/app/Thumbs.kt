package ledge.app

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ThumbnailUtils
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** An eighth of what Android lets Ledge use, within reason. */
private val room = (Runtime.getRuntime().maxMemory() / 8).coerceIn(12L shl 20, 64L shl 20).toInt()
private val kept = object : LruCache<String, Bitmap>(room) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}
private val few = Semaphore(3)

@Suppress("DEPRECATION")
private fun before10(file: File, glyph: Glyph, size: Int): Bitmap =
    if (glyph == Glyph.Picture) ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        val (w, h) = info.size.width to info.size.height
        decoder.setTargetSampleSize((minOf(w, h) / size).coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // so its size can be counted
    }
    else ThumbnailUtils.createVideoThumbnail(file.path, MediaStore.Images.Thumbnails.MINI_KIND) ?: throw IOException()

/**
 * A small picture of a photo or video, once there is one, about [size] pixels
 * wide. Files that aren't [real], such as those inside a ZIP, have none.
 */
@Composable
fun thumbnail(path: String, file: FileItem, glyph: Glyph, size: Int = 160, real: Boolean = true): State<ImageBitmap?> {
    val key = "$path/${file.modified}/${file.size}/$size"
    return produceState(if (real) kept[key]?.asImageBitmap() else null, key, real) {
        // Also takes away the picture of the file that was here before.
        value = if (real) kept[key]?.asImageBitmap() else null
        if (!real || value != null || file.size == 0L || (glyph != Glyph.Picture && glyph != Glyph.Video)) return@produceState
        val cancel = CancellationSignal()
        try {
            val made = few.withPermit {
                runInterruptible(Dispatchers.IO) {
                    val square = Size(size, size)
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) before10(File(path), glyph, size)
                    else if (glyph == Glyph.Picture) ThumbnailUtils.createImageThumbnail(File(path), square, cancel)
                    else ThumbnailUtils.createVideoThumbnail(File(path), square, cancel)
                }
            }
            kept.put(key, made)
            value = made.asImageBitmap()
        } catch (e: CancellationException) {
            cancel.cancel()
            throw e
        } catch (_: Exception) {
            // Damaged, or not a kind Android can read: the icon stays.
        }
    }
}
