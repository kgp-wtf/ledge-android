package ledge.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Opening and sharing need the phone, so they come from outside. */
class Doors(val open: (path: String) -> Unit, val share: (paths: List<String>) -> Unit)

private val round = RoundedCornerShape(22.dp)

@Composable
fun Screen(ledge: Ledge, doors: Doors, updater: Updater) {
    val backdrop = rememberBackdrop()
    val moving = {
        // Everything that moves behind the bars.
        ledge.here.scroll.firstVisibleItemIndex
        ledge.here.scroll.firstVisibleItemScrollOffset
        ledge.here.scroll.isScrollInProgress
        ledge.here.gridScroll.firstVisibleItemIndex
        ledge.here.gridScroll.firstVisibleItemScrollOffset
        ledge.here.files
        Unit
    }
    BackHandler(ledge.canGoBack) { ledge.back() }

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().backdrop(backdrop).glow()) {
            AnimatedContent(
                targetState = ledge.here,
                transitionSpec = {
                    val way = if (ledge.forward) 1 else -1
                    (slideInHorizontally(tween(240)) { way * it / 6 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(240)) { -way * it / 6 } + fadeOut(tween(120)))
                },
                label = "place",
            ) { place ->
                when (place.page) {
                    Page.Start -> Start(ledge, place)
                    Page.Settings -> SettingsScreen(ledge, updater, { ledge.openPage(Page.Trash) }) { ledge.back() }
                    Page.Trash -> TrashScreen(ledge.trashed, ledge.work != null, ledge::restore, ledge::deleteForGood) { ledge.back() }
                    else -> FolderList(ledge, place, doors)
                }
            }
        }
        if (ledge.here.path != null) {
            Box(Modifier.fillMaxWidth().glass(backdrop, null, moving)) { TopBar(ledge) }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(12.dp).widthIn(max = 560.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Pop(updater.found.takeIf { ledge.selected.isEmpty() && ledge.held == null && ledge.work == null }) { release ->
                Box(Modifier.fillMaxWidth().glass(backdrop, round, moving)) { UpdateBar(updater, release) }
            }
            Pop(ledge.message) { text -> Box(Modifier.fillMaxWidth().glass(backdrop, round, moving)) { Message(text) } }
            Pop(ledge.work) { work -> Box(Modifier.fillMaxWidth().glass(backdrop, round, moving)) { WorkBar(work, ledge::stop) } }
            Pop(ledge.held.takeIf { ledge.selected.isEmpty() && ledge.work == null && ledge.here.page != Page.Settings && ledge.here.page != Page.Trash }) { held ->
                Box(Modifier.fillMaxWidth().glass(backdrop, round, moving)) { PasteBar(ledge, held) }
            }
            Pop(ledge.selected.takeIf { it.isNotEmpty() }) {
                Box(Modifier.fillMaxWidth().glass(backdrop, round, moving)) { Actions(ledge, doors) }
            }
        }
    }
    LaunchedEffect(ledge.message) {
        if (ledge.message != null) {
            delay(4500)
            ledge.message = null
        }
    }
    Dialogs(ledge, doors)
}

/** Shows something while it isn't null, and keeps it for the way out. */
@Composable
private fun <T : Any> Pop(value: T?, content: @Composable (T) -> Unit) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    AnimatedVisibility(value != null, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
        last?.let { content(it) }
    }
}

// ---- top bar ----------------------------------------------------------------

private val barHeight = 100.dp

@Composable
private fun TopBar(ledge: Ledge) {
    val path = ledge.here.path ?: return
    val picking = ledge.selected.isNotEmpty()
    Column(Modifier.statusBarsPadding().height(barHeight)) {
        Row(Modifier.height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (picking) {
                Tool(Glyph.Close, "Stop selecting") { ledge.selected = emptySet() }
                Title("${ledge.selected.size} selected")
                Tool(Glyph.SelectAll, "Select all") { ledge.selected = ledge.shown(ledge.here).mapTo(HashSet()) { it.name } }
            } else {
                Tool(Glyph.Back, "Back") { ledge.back() }
                if (ledge.search != null) SearchField(ledge) else {
                    val zip = ledge.here.page == Page.Zip
                    Title(ledge.here.inside.takeIf { it.isNotEmpty() }?.let(::nameOf) ?: titleOf(ledge, path))
                    Tool(Glyph.Search, "Search this folder") { ledge.search = "" }
                    // A ZIP inside another one has no folder of its own to go to.
                    if (zip && ledge.storageOf(path) != null) Tool(Glyph.Extract, "Extract all") { ledge.extract(path) }
                    if (!zip) Tool(Glyph.NewFolder, "New folder") { ledge.ask = Ask.NewFolder }
                    Tool(Glyph.View, "Sort, group and view") { ledge.ask = Ask.View }
                }
            }
        }
        Crumbs(ledge, ledge.here, path)
    }
}

private fun titleOf(ledge: Ledge, path: String) = ledge.storages.find { it.path == path }?.name ?: nameOf(path)

@Composable
private fun RowScope.Title(text: String) = Text(
    text, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
    color = look.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
)

@Composable
private fun Tool(glyph: Glyph, label: String, onClick: () -> Unit) =
    IconButton(onClick) { GlyphIcon(glyph, label, look.text) }

@Composable
private fun RowScope.SearchField(ledge: Ledge) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    val text = ledge.search.orEmpty()
    val style = TextStyle(color = look.text, fontSize = 18.sp)
    BasicTextField(
        text, { ledge.search = it },
        Modifier.weight(1f).padding(start = 4.dp).focusRequester(focus),
        textStyle = style, singleLine = true, cursorBrush = SolidColor(look.accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions { keyboard.clearFocus() },
        decorationBox = { field ->
            if (text.isEmpty()) Text("Search this folder", style = style, color = look.faint)
            field()
        },
    )
    Tool(Glyph.Close, "Close search") { ledge.search = null }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun Crumbs(ledge: Ledge, place: Place, path: String) {
    val top = ledge.storageOf(path)?.path ?: path
    val below = path.removePrefix(top).split('/').filter { it.isNotEmpty() }
    val steps = below.runningFold(top) { at, name -> "$at/$name" }
    // Then the folders inside a ZIP file.
    val inside = place.inside.split('/').filter { it.isNotEmpty() }.runningReduce { at, name -> "$at/$name" }
    val scroll = rememberScrollState()
    LaunchedEffect(place, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Crumb("Home", false) { ledge.home() }
        for (step in steps) {
            GlyphIcon(Glyph.Next, null, look.faint, Modifier.size(14.dp))
            val last = step == path && inside.isEmpty()
            Crumb(titleOf(ledge, step), last) {
                if (!last) if (step == path) ledge.openZip(path) else ledge.open(step)
            }
        }
        for (step in inside) {
            GlyphIcon(Glyph.Next, null, look.faint, Modifier.size(14.dp))
            Crumb(nameOf(step), step == place.inside) { if (step != place.inside) ledge.openZip(path, step) }
        }
    }
}

@Composable
private fun Crumb(text: String, current: Boolean, onClick: () -> Unit) = Text(
    text, Modifier.clip(CircleShape).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 11.dp),
    color = if (current) look.text else look.dim, fontSize = 14.sp, maxLines = 1,
)

// ---- start page -------------------------------------------------------------

@Composable
private fun Start(ledge: Ledge, place: Place) {
    val edges = WindowInsets.safeDrawing.asPaddingValues()
    LazyColumn(
        Modifier.fillMaxSize(), place.scroll,
        PaddingValues(16.dp, edges.calculateTopPadding() + 24.dp, 16.dp, edges.calculateBottomPadding() + 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Ledge", Modifier.weight(1f).padding(4.dp, 0.dp, 4.dp, 8.dp).semantics { heading() }, look.text, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Tool(Glyph.Settings, "Settings") { ledge.openPage(Page.Settings) }
            }
        }
        items(ledge.storages, { it.path }) { storage ->
            Tile({ ledge.open(storage.path) }) {
                GlyphIcon(if (storage.card) Glyph.Card else Glyph.Phone, null, look.accent, Modifier.size(26.dp))
                Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                    Text(storage.name, color = look.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    if (storage.total > 0) {
                        val used = 1f - storage.free.toFloat() / storage.total
                        LinearProgressIndicator(
                            { used }, Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).clearAndSetSemantics {},
                            color = if (used > 0.92f) look.danger else look.accent, trackColor = look.line, gapSize = 0.dp, drawStopIndicator = {},
                        )
                        Text("${sizeText(storage.free)} free of ${sizeText(storage.total)}", color = look.dim, fontSize = 13.sp)
                    }
                }
            }
        }
        items(ledge.shortcuts.chunked(2), { it.first().path }) { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (one in pair) {
                    Tile({ ledge.open(one.path) }, Modifier.weight(1f)) {
                        GlyphIcon(one.icon, null, look.dim, Modifier.size(22.dp))
                        Text(one.name, color = look.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
        if (ledge.favoriteFolders.isNotEmpty()) item("/favorites") {
            FavoriteTiles(ledge.favoriteFolders.map { Shortcut(it, titleOf(ledge, it), Glyph.Star) }, ledge::open)
        }
    }
}

@Composable
private fun Tile(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(
    modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(look.card)
        .border(0.8.dp, look.edge, RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(16.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically, content,
)

// ---- files ------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderList(ledge: Ledge, place: Place, doors: Doors) {
    val scope = rememberCoroutineScope()
    var pulled by remember { mutableStateOf(false) }
    val edges = WindowInsets.safeDrawing.asPaddingValues()
    val top = edges.calculateTopPadding() + barHeight
    val files = ledge.shown(place)
    val groups = remember(files) { files.groupBy { it.group } }
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(
        pulled, {
            pulled = true
            scope.launch {
                ledge.refresh().join()
                pulled = false
            }
        },
        Modifier.fillMaxSize(), pull,
        indicator = {
            PullToRefreshDefaults.Indicator(pull, pulled, Modifier.align(Alignment.TopCenter).padding(top = top), look.menu, look.accent)
        },
    ) {
        val space = PaddingValues(top = top + 6.dp, bottom = edges.calculateBottomPadding() + 110.dp)
        val folder = place.path.orEmpty()
        if (place.page == Page.Folder && ledge.gridOf(folder)) FileGrid(
            groups, place.closed, folder, if (place === ledge.here) ledge.selected else emptySet(), ledge.showExtensions,
            place.gridScroll, space, ledge::fold, { tapped(ledge, place, it, doors) }, ledge::toggle, real = true,
        ) else LazyColumn(Modifier.fillMaxSize(), place.scroll, space) {
            for ((group, members) in groups) {
                if (group.isNotEmpty()) {
                    item("/$group", "heading") { Heading(group, members.size, group in place.closed, Modifier.animateItem()) { ledge.fold(group) } }
                }
                if (group !in place.closed || group.isEmpty()) {
                    items(members, { it.name }, { "file" }) { file -> FileRow(ledge, place, file, doors, Modifier.animateItem()) }
                }
            }
        }
        if (place.files != null && files.isEmpty()) {
            val text = place.problem ?: if (ledge.search.isNullOrBlank()) "This folder is empty" else "Nothing found in this folder"
            Text(text, Modifier.align(Alignment.Center).padding(32.dp), look.dim, fontSize = 16.sp)
        }
    }
}

@Composable
private fun Heading(text: String, count: Int, closed: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val turn by animateFloatAsState(if (closed) -90f else 0f, label = "arrow")
    Row(
        modifier.fillMaxWidth().clickable(onClickLabel = if (closed) "Expand" else "Collapse", onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp).semantics { heading() },
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        GlyphIcon(Glyph.Down, null, look.dim, Modifier.size(16.dp).rotate(turn))
        Text(text, color = look.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text("$count", color = look.faint, fontSize = 13.sp)
    }
}

private fun tapped(ledge: Ledge, place: Place, file: FileItem, doors: Doors) {
    val path = "${place.path}/${file.name}"
    val folder = file.kind == Kind.Folder
    when {
        place !== ledge.here -> {} // it is sliding away
        ledge.selected.isNotEmpty() -> ledge.toggle(file)
        place.page == Page.Zip -> if (folder) ledge.openZip(place.path!!, ledge.insideOf(place, file)) else ledge.peek(file, doors.open)
        folder -> ledge.open(path)
        extensionOf(file.name) == "zip" -> ledge.openZip(path)
        else -> doors.open(path)
    }
}

private val day: DateFormat get() = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(ledge: Ledge, place: Place, file: FileItem, doors: Doors, modifier: Modifier) {
    val picked = place === ledge.here && file.name in ledge.selected
    val touch = LocalHapticFeedback.current
    val glyph = remember(file) { glyphOf(file) }
    val name = remember(file, ledge.showExtensions) { file.name.removeSuffix(hiddenEnd(file, ledge.showExtensions)) }
    val about = remember(file) {
        val date = if (file.modified > 0) day.format(Date(file.modified * 1000)) else ""
        listOf(date, if (file.kind == Kind.File) sizeText(file.size) else "").filter { it.isNotEmpty() }.joinToString("  \u00B7  ")
    }
    val pathOf = "${place.path}/${file.name}"
    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).clip(RoundedCornerShape(14.dp))
            .background(if (picked) look.select else look.select.copy(alpha = 0f))
            .combinedClickable(
                onLongClickLabel = "Select",
                onLongClick = {
                    touch.performHapticFeedback(HapticFeedbackType.LongPress)
                    ledge.toggle(file)
                },
            ) {
                tapped(ledge, place, file, doors)
            }
            .semantics { selected = picked }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp), Alignment.Center) {
            val picture by thumbnail(pathOf, file, glyph, real = place.page == Page.Folder)
            val shape = RoundedCornerShape(11.dp)
            when {
                picked -> Box(Modifier.fillMaxSize().clip(shape).background(look.accent), Alignment.Center) {
                    GlyphIcon(Glyph.Check, null, look.window)
                }
                picture != null -> Image(picture!!, null, Modifier.fillMaxSize().clip(shape), contentScale = ContentScale.Crop)
                file.kind == Kind.Folder -> GlyphIcon(glyph, null, look.accent, Modifier.size(42.dp))
                else -> Box(Modifier.fillMaxSize().clip(shape).background(look.card).border(0.8.dp, look.edge, shape), Alignment.Center) {
                    GlyphIcon(glyph, null, look.dim, Modifier.size(22.dp))
                }
            }
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(name, color = look.text, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (about.isNotEmpty()) Text(about, color = look.dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---- bars at the bottom -----------------------------------------------------

@Composable
private fun Actions(ledge: Ledge, doors: Doors) = Row(Modifier.fillMaxWidth().padding(6.dp)) {
    val files = ledge.chosen()
    if (ledge.here.page == Page.Zip) {
        Button(Glyph.Extract, "Extract to\u2026") { ledge.hold(Action.ExtractSome) }
        return@Row
    }
    Button(Glyph.Copy, "Copy") { ledge.hold(Action.Copy) }
    Button(Glyph.Move, "Move") { ledge.hold(Action.Move) }
    Button(Glyph.Share, "Share", files.isNotEmpty() && files.all { it.kind == Kind.File }) { doors.share(files.map(ledge::pathOf)) }
    Button(Glyph.Delete, "Delete") { ledge.askDelete(files) }
    Button(Glyph.More, "More") { ledge.ask = Ask.More(files) }
}

@Composable
private fun RowScope.Button(glyph: Glyph, text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val color = if (enabled) look.text else look.faint.copy(alpha = 0.5f)
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(enabled, onClick = onClick).padding(vertical = 9.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
    ) {
        GlyphIcon(glyph, null, color, Modifier.size(22.dp))
        Text(text, color = color, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun PasteBar(ledge: Ledge, held: Held) = Row(Modifier.padding(start = 18.dp, end = 8.dp).height(58.dp), verticalAlignment = Alignment.CenterVertically) {
    val verb = if (held.action == Action.Move) "Move" else if (held.action == Action.Copy) "Copy" else "Extract"
    Text("${items(held.count)} to ${verb.lowercase()}", Modifier.weight(1f), look.text, fontSize = 15.sp, maxLines = 1)
    TextButton({ ledge.held = null }) { Text("Cancel", color = look.dim) }
    val here = ledge.here.page == Page.Folder
    TextButton(ledge::paste, enabled = here) {
        Text(if (!here) "Open a folder" else "$verb here", fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun WorkBar(work: Work, stop: () -> Unit) = Row(Modifier.padding(start = 18.dp, end = 6.dp).height(62.dp), verticalAlignment = Alignment.CenterVertically) {
    WorkLine(if (work.stopping) "Stopping\u2026" else work.text, work.part, Modifier.weight(1f))
    IconButton(stop, enabled = !work.stopping) { GlyphIcon(Glyph.Close, "Stop", look.dim) }
}

@Composable
private fun UpdateBar(updater: Updater, release: Release) {
    val part = updater.part
    if (part != null) return WorkLine("Downloading the update", part, Modifier.padding(18.dp))
    Row(Modifier.padding(start = 18.dp, end = 8.dp).height(58.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Ledge ${release.version} is out", Modifier.weight(1f), look.text, fontSize = 15.sp, maxLines = 1)
        TextButton(updater::later) { Text("Later", color = look.dim) }
        TextButton(updater::update) { Text("Update", fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
private fun WorkLine(text: String, part: Float, modifier: Modifier) {
    val at by animateFloatAsState(part, label = "progress")
    Column(modifier, Arrangement.spacedBy(8.dp)) {
        Text(text, color = look.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LinearProgressIndicator({ at }, Modifier.fillMaxWidth().height(4.dp).clip(CircleShape), color = look.accent, trackColor = look.line, gapSize = 0.dp, drawStopIndicator = {})
    }
}

@Composable
private fun Message(text: String) = Text(text, Modifier.padding(horizontal = 18.dp, vertical = 15.dp), look.text, fontSize = 15.sp)
