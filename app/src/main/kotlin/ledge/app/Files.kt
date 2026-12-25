package ledge.app

import android.webkit.MimeTypeMap
import java.util.Locale

enum class Kind { Folder, File, Link }

data class FileItem(
    val group: String,
    val kind: Kind,
    val size: Long,
    /** Seconds since 1970. */
    val modified: Long,
    val name: String,
)

/** What the Rust half answers. */
sealed interface Answer {
    data class Ok(val fields: List<String>) : Answer
    data object Stopped : Answer
    data class Problem(val text: String) : Answer

    companion object {
        fun of(text: String): Answer {
            val rest = text.substringAfter('/', "")
            return when (text.substringBefore('/')) {
                "ok" -> Ok(if (rest.isEmpty()) emptyList() else rest.removeSuffix("/").split('/'))
                "stopped" -> Stopped
                else -> Problem(rest.ifEmpty { "Something went wrong." })
            }
        }
    }
}

fun filesOf(answer: Answer.Ok): List<FileItem> = answer.fields.chunked(5).filter { it.size == 5 }.map { (group, kind, size, modified, name) ->
    val what = when (kind) {
        "d" -> Kind.Folder
        "l" -> Kind.Link
        else -> Kind.File
    }
    FileItem(group, what, size.toLongOrNull() ?: 0, modified.toLongOrNull() ?: 0, name)
}

fun trashOf(top: String, answer: Answer.Ok): List<TrashItem> = answer.fields.chunked(6).filter { it.size == 6 }.map { f ->
    val kind = if (f[1] == "d") Kind.Folder else if (f[1] == "l") Kind.Link else Kind.File
    TrashItem("$top/.LedgeTrash/${f[0]}", kind, f[2].toLongOrNull() ?: 0, f[3].toLongOrNull() ?: 0, f[4], f[5].replace('\u0000', '/'))
}

fun extensionOf(name: String): String {
    val dot = name.lastIndexOf('.')
    return if (dot > 0) name.substring(dot + 1).lowercase(Locale.ROOT) else ""
}

fun mimeOf(name: String): String? = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extensionOf(name))

/** The part of a name that is hidden while extensions are off, such as ".jpg". */
fun hiddenEnd(file: FileItem, showExtensions: Boolean): String {
    val known = !showExtensions && file.kind != Kind.Folder && mimeOf(file.name) != null
    return if (known) file.name.substring(file.name.lastIndexOf('.')) else ""
}

fun sizeText(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB", "PB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1023.95 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(Locale.getDefault(), if (value >= 100) "%.0f %s" else "%.1f %s", value, units[unit])
}

fun items(count: Int) = if (count == 1) "1 item" else "$count items"

fun parentOf(path: String) = path.substringBeforeLast('/')
fun nameOf(path: String) = path.substringAfterLast('/')
