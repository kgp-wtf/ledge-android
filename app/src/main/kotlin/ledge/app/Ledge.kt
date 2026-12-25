package ledge.app

import android.content.SharedPreferences
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.io.File
import java.util.Calendar
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ledge.core.Native

/** The phone's own storage, or a card. */
data class Storage(val path: String, val name: String, val card: Boolean, val free: Long, val total: Long)
data class Shortcut(val path: String, val name: String, val icon: Glyph)

enum class Page { Start, Folder, Zip, Settings, Trash }

/** A place on screen: a folder, or [inside] the ZIP file [path], or a page without a path. */
class Place(val page: Page, val path: String? = null, val inside: String = "") {
    val scroll = LazyListState()
    val gridScroll = LazyGridState()
    var files by mutableStateOf<List<FileItem>?>(null)
    var problem by mutableStateOf<String?>(null)
    var closed by mutableStateOf(emptySet<String>())
    internal var loading: Job? = null
}

enum class Sort(val label: String) { Name("Name"), Modified("Date"), Size("Size"), Type("Type") }
enum class Group(val label: String) { None("None"), Date("Date"), Type("Type"), Size("Size"), Name("Name") }
enum class Action { Copy, Move, Delete, Compress, Extract, ExtractSome, Trash, Restore }
enum class Theme(val label: String) { System("System"), Light("Light"), Dark("Dark") }

/** Something in the trash. [folder] is where it was, [path] where it is now. */
data class TrashItem(val path: String, val kind: Kind, val size: Long, val deleted: Long, val name: String, val folder: String)

/** Waiting for a folder to go into. For [Action.ExtractSome] the first path is the ZIP file. */
data class Held(val action: Action, val paths: List<String>) {
    val count get() = if (action == Action.ExtractSome) paths.size - 1 else paths.size
}
data class Work(val text: String, val part: Float = 0f, val stopping: Boolean = false)

sealed interface Ask {
    data object NewFolder : Ask
    data object View : Ask
    data class Rename(val file: FileItem) : Ask
    data class Delete(val files: List<FileItem>) : Ask
    data class More(val files: List<FileItem>) : Ask
}

private val PART = Regex("""\.ledge-part-\d+-\d+""")

/** Everything the screens show, and what they can do. */
class Ledge(
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val downloads: String,
    /** For files out of a ZIP that are only looked at. */
    private val cache: File,
    private val readStorages: () -> Pair<List<Storage>, List<Shortcut>>,
    private val background: CoroutineDispatcher = Dispatchers.IO,
) {
    val history = mutableStateListOf(Place(Page.Start))
    val here get() = history.last()
    var forward by mutableStateOf(true)
        private set

    var storages by mutableStateOf(emptyList<Storage>())
        private set
    var shortcuts by mutableStateOf(emptyList<Shortcut>())
        private set

    var selected by mutableStateOf(emptySet<String>())
    var search by mutableStateOf<String?>(null)
    var held by mutableStateOf<Held?>(null)
    var work by mutableStateOf<Work?>(null)
        private set
    var ask by mutableStateOf<Ask?>(null)
    var message by mutableStateOf<String?>(null)

    var showHidden by mutableStateOf(prefs.getBoolean("hidden", false))
        private set
    var showExtensions by mutableStateOf(prefs.getBoolean("extensions", false))
        private set
    var sort by mutableStateOf(Sort.entries.getOrElse(prefs.getInt("sort", 0)) { Sort.Name })
        private set
    var descending by mutableStateOf(prefs.getBoolean("descending", false))
        private set
    private var groups by mutableStateOf(0)

    // ---- places ----

    fun open(path: String) = go(Page.Folder, path)

    fun openZip(path: String, inside: String = "") = go(Page.Zip, path, inside)

    fun openPage(page: Page) = go(page, null)

    private fun go(page: Page, path: String?, inside: String = "") {
        leave()
        val at = history.indexOfFirst { it.page == page && it.path == path && it.inside == inside }
        forward = at < 0
        if (at < 0) history.add(Place(page, path, inside)) else while (history.lastIndex > at) history.removeAt(history.lastIndex)
        refresh()
    }

    fun home() {
        leave()
        forward = false
        while (history.size > 1) history.removeAt(history.lastIndex)
        refresh()
    }

    /** False when there is nothing left to go back to. */
    fun back(): Boolean {
        when {
            selected.isNotEmpty() -> selected = emptySet()
            search != null -> search = null
            history.size > 1 -> {
                forward = false
                history.removeAt(history.lastIndex)
                refresh()
            }
            else -> return false
        }
        return true
    }

    val canGoBack get() = selected.isNotEmpty() || search != null || history.size > 1

    private fun leave() {
        selected = emptySet()
        search = null
    }

    /** Reads the place on screen again. What was there stays until then. */
    fun refresh(): Job {
        val place = here
        place.loading?.cancel()
        val job = scope.launch {
            if (place.page == Page.Start || storages.isEmpty()) {
                val (found, quick) = withContext(background) { readStorages() }
                storages = found
                shortcuts = quick
            }
            if (place.page == Page.Start) {
                val all = favorites.all.toList()
                favoriteFolders = withContext(background) { all.filter { File(it).isDirectory } }
            }
            if (place.page == Page.Trash) {
                val tops = storages.map { it.path }
                val (items, problem) = withContext(background) { readTrash(tops) }
                trashed = items
                if (problem != null) message = problem
            }
            val path = place.path ?: return@launch
            val (hidden, down) = showHidden to descending
            val (order, group) = sort.ordinal to groupOf(path).ordinal
            // The week starts on 1 for Sunday here, on 6 in Rust.
            val firstDay = (Calendar.getInstance().firstDayOfWeek + 5) % 7
            val (files, problem) = withContext(background) {
                val text = if (place.page == Page.Zip) Native.listZip(path, place.inside, hidden, order, down)
                else Native.list(path, hidden, order, down, group, firstDay)
                when (val answer = Answer.of(text)) {
                    is Answer.Ok -> filesOf(answer) to null
                    is Answer.Problem -> emptyList<FileItem>() to answer.text
                    Answer.Stopped -> emptyList<FileItem>() to null
                }
            }
            place.files = files
            place.problem = problem
            if (place === here && selected.isNotEmpty()) {
                selected = selected intersect files.mapTo(HashSet()) { it.name }
            }
        }
        place.loading = job
        return job
    }

    /** Null until it has been read. */
    var trashed by mutableStateOf<List<TrashItem>?>(null)
        private set

    private fun readTrash(tops: List<String>): Pair<List<TrashItem>, String?> {
        var problem: String? = null
        val items = tops.flatMap { top ->
            when (val answer = Answer.of(Native.listTrash(top))) {
                is Answer.Ok -> trashOf(top, answer)
                is Answer.Problem -> emptyList<TrashItem>().also { problem = answer.text }
                Answer.Stopped -> emptyList()
            }
        }
        return items.sortedByDescending { it.deleted } to problem
    }

    val favorites = Favorites(prefs)
    /** Those that are there now; a card may be out. */
    var favoriteFolders by mutableStateOf(emptyList<String>())
        private set

    // ---- views ----

    /** Details, except in folders the user switched to a grid. */
    fun gridOf(path: String): Boolean {
        groups
        return prefs.getBoolean("grid:$path", false)
    }

    fun grid(on: Boolean) {
        val path = here.path ?: return
        prefs.edit { if (on) putBoolean("grid:$path", true) else remove("grid:$path") }
        groups++
    }

    /** Downloads are grouped by date unless the user chose otherwise. */
    fun groupOf(path: String): Group {
        groups // so that a change redraws
        val usual = if (path == downloads) Group.Date else Group.None
        return Group.entries.getOrElse(prefs.getInt("group:$path", usual.ordinal)) { usual }
    }

    fun groupBy(group: Group) {
        val path = here.path ?: return
        prefs.edit { putInt("group:$path", group.ordinal) }
        groups++
        here.closed = emptySet()
        refresh()
    }

    /** Choosing the same order again turns it around. */
    fun sortBy(by: Sort) {
        descending = if (by == sort) !descending else by == Sort.Modified || by == Sort.Size
        sort = by
        prefs.edit { putInt("sort", by.ordinal).putBoolean("descending", descending) }
        refresh()
    }

    fun hidden(show: Boolean) {
        showHidden = show
        prefs.edit { putBoolean("hidden", show) }
        refresh()
    }

    fun extensions(show: Boolean) {
        showExtensions = show
        prefs.edit { putBoolean("extensions", show) }
    }

    var theme by mutableStateOf(Theme.entries.getOrElse(prefs.getInt("theme", 0)) { Theme.System })
        private set

    fun theme(to: Theme) {
        theme = to
        prefs.edit { putInt("theme", to.ordinal) }
    }

    /** Whether Delete asks nothing and uses the trash. Off means for good, after a question. */
    var trash by mutableStateOf(prefs.getBoolean("trash", true))
        private set

    fun trash(on: Boolean) {
        trash = on
        prefs.edit { putBoolean("trash", on) }
    }

    fun fold(group: String) {
        here.closed = if (group in here.closed) here.closed - group else here.closed + group
    }

    // ---- selection ----

    fun toggle(file: FileItem) {
        selected = if (file.name in selected) selected - file.name else selected + file.name
    }

    fun shown(place: Place): List<FileItem> {
        val text = if (place === here) search?.trim().orEmpty() else ""
        val files = place.files.orEmpty()
        return if (text.isEmpty()) files else files.filter { it.name.contains(text, ignoreCase = true) }
    }

    fun chosen(): List<FileItem> = here.files.orEmpty().filter { it.name in selected }

    fun pathOf(file: FileItem) = "${here.path}/${file.name}"

    // ---- actions ----

    fun hold(action: Action) {
        val place = here
        val paths = if (action == Action.ExtractSome) listOf(place.path!!) + chosen().map { insideOf(place, it) } else chosen().map(::pathOf)
        held = Held(action, paths)
        selected = emptySet()
    }

    fun insideOf(place: Place, file: FileItem) = if (place.inside.isEmpty()) file.name else "${place.inside}/${file.name}"

    /** Takes one file out of the ZIP on screen, just to look at it. */
    fun peek(file: FileItem, open: (String) -> Unit) {
        val folder = File(cache, "opened/${System.nanoTime()}")
        if (!folder.mkdirs()) {
            message = "There is no room to open this."
            return
        }
        val target = folder.path.replace('\\', '/')
        run(Action.ExtractSome, listOf(here.path!!, insideOf(here, file)), target, "Opening ${file.name}", "") { made ->
            val path = "$target/${made.firstOrNull() ?: return@run}"
            if (extensionOf(path) == "zip") openZip(path) else open(path)
        }
    }

    fun paste() {
        val held = held ?: return
        val into = here.path?.takeIf { here.page == Page.Folder } ?: return
        val what = items(held.count)
        val (doing, did) = when (held.action) {
            Action.Move -> "Moving" to "Moved"
            Action.Copy -> "Copying" to "Copied"
            else -> "Extracting" to "Extracted"
        }
        run(held.action, held.paths, into, "$doing $what", "$did $what") { made ->
            this.held = null
            if (held.action == Action.Move) {
                // Under a new name it can't be told which is which, so those stay as they are.
                for (path in held.paths) if (nameOf(path) in made && parentOf(path) != into) favorites.moved(path, "$into/${nameOf(path)}")
            }
        }
    }

    fun storageOf(path: String) =
        storages.filter { path == it.path || path.startsWith(it.path + "/") }.maxByOrNull { it.path.length }

    /** To the trash, or for good after a question. */
    fun askDelete(files: List<FileItem>) {
        val top = here.path?.let(::storageOf)?.path
        if (!trash || top == null) {
            ask = Ask.Delete(files)
            return
        }
        val paths = files.map(::pathOf)
        run(Action.Trash, paths, top, "Moving ${items(files.size)} to the trash", "Moved ${items(files.size)} to the trash") {
            paths.forEach(favorites::removed)
        }
    }

    fun delete(files: List<FileItem>) {
        val paths = files.map(::pathOf)
        run(Action.Delete, paths, "", "Deleting ${items(files.size)}", "Deleted ${items(files.size)}") { paths.forEach(favorites::removed) }
    }

    fun restore(items: List<TrashItem>) =
        run(Action.Restore, items.map { it.path }, "", "Restoring ${items(items.size)}", "Restored ${items(items.size)}")

    fun deleteForGood(items: List<TrashItem>) =
        run(Action.Delete, items.map { it.path }, "", "Deleting ${items(items.size)}", "Deleted ${items(items.size)}")

    fun compress(files: List<FileItem>) =
        run(Action.Compress, files.map(::pathOf), here.path.orEmpty(), "Compressing ${items(files.size)}", null)

    fun extract(zip: String) = run(Action.Extract, listOf(zip), "", "Extracting ${nameOf(zip)}", null)

    private fun run(action: Action, paths: List<String>, target: String, doing: String, done: String?, after: (made: List<String>) -> Unit = {}) {
        if (work != null) {
            message = "Please wait until this is finished."
            return
        }
        work = Work(doing)
        selected = emptySet()
        val into = target.ifEmpty { parentOf(paths.first()) }
        prefs.edit(commit = true) { putString("unfinished", into) }
        scope.launch {
            val watch = launch {
                while (true) {
                    delay(120)
                    work = work?.copy(part = Native.progress() / 1000f)
                }
            }
            val answer = withContext(background) { Answer.of(Native.run(action.ordinal, paths.toTypedArray(), target)) }
            watch.cancel()
            work = null
            prefs.edit { remove("unfinished") }
            message = when (answer) {
                is Answer.Ok -> {
                    after(answer.fields.drop(1))
                    val skipped = answer.fields.firstOrNull()?.toIntOrNull() ?: 0
                    val text = done ?: "Made \u201C${answer.fields.getOrNull(1)}\u201D"
                    if (skipped > 0) "$text. Links were left out." else text.ifEmpty { null }
                }
                is Answer.Problem -> answer.text
                Answer.Stopped -> "Stopped"
            }
            refresh()
        }
    }

    /**
     * Takes away the hidden half-made copy that stays when Android closes Ledge
     * in the middle of something. The originals are still where they were.
     */
    fun tidy() {
        if (work != null) return
        // Files that were only looked at, from an earlier day.
        scope.launch(background) {
            File(cache, "opened").listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.deleteRecursively() }
        }
        val folder = prefs.getString("unfinished", null) ?: return
        scope.launch {
            withContext(background) {
                val parts = File(folder).list { _, name -> PART.matches(name) }.orEmpty()
                if (parts.isNotEmpty()) Native.run(Action.Delete.ordinal, parts.map { "$folder/$it" }.toTypedArray(), "")
            }
            prefs.edit { remove("unfinished") }
            refresh()
        }
    }

    fun stop() {
        work = work?.copy(stopping = true)
        Native.stop()
    }

    fun rename(file: FileItem, name: String) {
        val path = pathOf(file)
        quick({ favorites.moved(path, "${parentOf(path)}/${name.trim()}") }) { Native.rename(path, name) }
    }

    fun newFolder(name: String) {
        val path = here.path ?: return
        quick({}) { Native.newFolder(path, name) }
    }

    private fun quick(after: () -> Unit, call: () -> String) {
        selected = emptySet()
        scope.launch {
            val answer = withContext(background) { Answer.of(call()) }
            if (answer is Answer.Problem) message = answer.text else after()
            refresh()
        }
    }
}
