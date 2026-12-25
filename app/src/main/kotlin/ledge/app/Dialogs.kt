package ledge.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Dialogs(ledge: Ledge, doors: Doors) {
    val close = { ledge.ask = null }
    when (val ask = ledge.ask) {
        null -> {}
        Ask.NewFolder -> NameDialog("New folder", "New folder", "", "Create", close) { ledge.newFolder(it) }
        is Ask.Rename -> {
            val end = hiddenEnd(ask.file, ledge.showExtensions)
            NameDialog("Rename", ask.file.name.removeSuffix(end), end, "Rename", close) { typed ->
                if (typed + end != ask.file.name) ledge.rename(ask.file, typed + end)
            }
        }
        is Ask.Delete -> {
            val what = ask.files.singleOrNull()?.let { "\u201C${it.name}\u201D" } ?: items(ask.files.size)
            val inside = if (ask.files.any { it.kind == Kind.Folder }) " Everything inside folders goes too." else ""
            AlertDialog(
                close,
                { TextButton({ close(); ledge.delete(ask.files) }) { Text("Delete", color = look.danger, fontWeight = FontWeight.SemiBold) } },
                dismissButton = { TextButton(close) { Text("Cancel", color = look.dim) } },
                title = { Text("Delete $what?", fontSize = 20.sp) },
                text = { Text("This can't be undone.$inside", color = look.dim) },
            )
        }
        is Ask.More -> ModalBottomSheet(close) {
            Column(Modifier.padding(bottom = 16.dp)) {
                val one = ask.files.singleOrNull()
                if (one != null) Choice(Glyph.Rename, "Rename") { ledge.ask = Ask.Rename(one) }
                if (one?.kind == Kind.Folder) {
                    val path = ledge.pathOf(one)
                    Choice(Glyph.Star, if (ledge.favorites.has(path)) "Remove from favorites" else "Add to favorites") {
                        close()
                        ledge.favorites.toggle(path)
                        ledge.selected = emptySet()
                    }
                }
                Choice(Glyph.Zip, "Compress to ZIP file") { close(); ledge.compress(ask.files) }
                if (one != null && extensionOf(one.name) == "zip") Choice(Glyph.Folder, "Extract all") { close(); ledge.extract(ledge.pathOf(one)) }
                if (one?.kind == Kind.File) Choice(Glyph.App, "Open with\u2026") { close(); doors.open(ledge.pathOf(one)) }
            }
        }
        Ask.View -> ModalBottomSheet(close) { ViewSheet(ledge) }
    }
}

@Composable
private fun Choice(glyph: Glyph, text: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 15.dp),
    Arrangement.spacedBy(18.dp), Alignment.CenterVertically,
) {
    GlyphIcon(glyph, null, look.dim, Modifier.size(22.dp))
    Text(text, color = look.text, fontSize = 16.sp)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ViewSheet(ledge: Ledge) = Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp, 0.dp, 24.dp, 24.dp), Arrangement.spacedBy(6.dp)) {
    Label("Sort by")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (by in Sort.entries) {
            val on = ledge.sort == by
            val way = if (!on) "" else if (ledge.descending) "  \u2193" else "  \u2191"
            FilterChip(on, { ledge.sortBy(by) }, { Text(by.label + way) })
        }
    }
    val path = ledge.here.path
    if (path != null && ledge.here.page == Page.Folder) {
        Label("View this folder as")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, on) in listOf("Details" to false, "Grid" to true)) FilterChip(ledge.gridOf(path) == on, { ledge.grid(on) }, { Text(label) })
        }
        Label("Group this folder by")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (by in Group.entries) FilterChip(ledge.groupOf(path) == by, { ledge.groupBy(by) }, { Text(by.label) })
        }
    }
    Label("Show")
    Toggle("Hidden files", ledge.showHidden, ledge::hidden)
    Toggle("File name extensions", ledge.showExtensions, ledge::extensions)
}

@Composable
private fun Label(text: String) = Text(text, Modifier.padding(top = 10.dp), look.dim, fontSize = 14.sp, fontWeight = FontWeight.Medium)

@Composable
fun Toggle(text: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).heightIn(min = 52.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f), look.text, fontSize = 16.sp)
    Switch(on, null)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NameDialog(title: String, start: String, end: String, button: String, close: () -> Unit, done: (String) -> Unit) =
    BasicAlertDialog(close) {
        Surface(shape = RoundedCornerShape(28.dp), color = look.menu, contentColor = look.text) {
            NameForm(title, start, end, button, close, done)
        }
    }

/** Apart from its window, because tests can't type in dialogs. */
@Composable
fun NameForm(title: String, start: String, end: String, button: String, close: () -> Unit, done: (String) -> Unit) {
    // Everything but the extension is selected, ready to be typed over.
    val stem = if (end.isEmpty() && title == "Rename") start.lastIndexOf('.').takeIf { it > 0 } ?: start.length else start.length
    var field by remember { mutableStateOf(TextFieldValue(start, TextRange(0, stem))) }
    val focus = remember { FocusRequester() }
    val typed = field.text.trim()
    val finish = {
        if (typed.isNotEmpty()) {
            close()
            done(typed)
        }
    }
    Column(Modifier.padding(24.dp, 24.dp, 24.dp, 16.dp), Arrangement.spacedBy(18.dp)) {
        Text(title, color = look.text, fontSize = 20.sp)
        OutlinedTextField(
            field, { field = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
            suffix = if (end.isEmpty()) null else ({ Text(end, color = look.faint) }),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions { finish() },
        )
        Row(Modifier.fillMaxWidth(), Arrangement.End) {
            TextButton(close) { Text("Cancel", color = look.dim) }
            TextButton(finish, enabled = typed.isNotEmpty()) { Text(button, fontWeight = FontWeight.SemiBold) }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
