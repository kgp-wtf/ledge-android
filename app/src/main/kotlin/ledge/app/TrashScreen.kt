package ledge.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

/** What was deleted. [items] is null while it is being read; nothing can be done while [busy]. */
@Composable
fun TrashScreen(
    items: List<TrashItem>?,
    busy: Boolean,
    restore: (List<TrashItem>) -> Unit,
    delete: (List<TrashItem>) -> Unit,
    back: () -> Unit,
) {
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var asking by remember { mutableStateOf<List<TrashItem>?>(null) }
    // What has left the trash can't stay selected.
    val chosen = items.orEmpty().filter { it.path in picked }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        PageBar(if (chosen.isEmpty()) "Trash" else "${chosen.size} selected", back) {
            if (chosen.isNotEmpty()) {
                TextButton({ picked = emptySet() }) { Text("Cancel", color = look.dim) }
            } else if (!items.isNullOrEmpty()) {
                TextButton({ asking = items }, enabled = !busy) { Text("Empty trash", color = if (busy) look.faint else look.danger) }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                items == null -> CircularProgressIndicator(
                    Modifier.align(Alignment.Center).semantics { contentDescription = "Opening the trash" }, look.accent,
                )
                items.isEmpty() -> Column(Modifier.align(Alignment.Center).padding(32.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                    GlyphIcon(Glyph.Delete, null, look.faint, Modifier.size(40.dp))
                    Text("The trash is empty", color = look.text, fontSize = 17.sp)
                    Text("Files you delete wait here until you empty it.", color = look.dim, fontSize = 14.sp, textAlign = TextAlign.Center)
                }
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 6.dp, bottom = 16.dp)) {
                    items(items, { it.path }) { item ->
                        val on = item.path in picked
                        TrashRow(item, on, !busy, Modifier.animateItem()) { picked = if (on) picked - item.path else picked + item.path }
                    }
                }
            }
        }
        if (chosen.isNotEmpty()) {
            val shape = RoundedCornerShape(22.dp)
            Row(
                Modifier.fillMaxWidth().padding(12.dp).clip(shape).background(look.menu).border(0.8.dp, look.edge, shape).padding(6.dp),
                Arrangement.SpaceEvenly,
            ) {
                TextButton({ restore(chosen); picked = emptySet() }, enabled = !busy) { Text("Restore", fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
                TextButton({ asking = chosen }, enabled = !busy) {
                    Text("Delete for good", color = if (busy) look.faint else look.danger, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    asking?.let { going ->
        val close = { asking = null }
        val all = going.size == items?.size
        val what = going.singleOrNull()?.let { "\u201C${it.name}\u201D" } ?: items(going.size)
        AlertDialog(
            close,
            {
                TextButton({ close(); picked = emptySet(); delete(going) }) {
                    Text(if (all) "Empty trash" else "Delete", color = look.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = { TextButton(close) { Text("Cancel", color = look.dim) } },
            title = { Text(if (all) "Empty the trash?" else "Delete $what for good?", fontSize = 20.sp) },
            text = { Text(if (all) "This deletes $what for good. It can't be undone." else "This can't be undone.", color = look.dim) },
        )
    }
}

@Composable
private fun TrashRow(item: TrashItem, picked: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val about = remember(item) {
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(item.deleted * 1000))
        listOf("Deleted $date", if (item.kind == Kind.File) sizeText(item.size) else "").filter { it.isNotEmpty() }.joinToString("  \u00B7  ")
    }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).clip(RoundedCornerShape(14.dp))
            .background(if (picked) look.select else look.select.copy(alpha = 0f))
            .selectable(picked, enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        val glyph = remember(item) { glyphOf(FileItem("", item.kind, item.size, item.deleted, item.name)) }
        val shape = RoundedCornerShape(11.dp)
        Box(Modifier.size(44.dp), Alignment.Center) {
            when {
                picked -> Box(Modifier.fillMaxSize().clip(shape).background(look.accent), Alignment.Center) { GlyphIcon(Glyph.Check, null, look.window) }
                item.kind == Kind.Folder -> GlyphIcon(glyph, null, look.accent, Modifier.size(42.dp))
                else -> Box(Modifier.fillMaxSize().clip(shape).background(look.card).border(0.8.dp, look.edge, shape), Alignment.Center) {
                    GlyphIcon(glyph, null, look.dim, Modifier.size(22.dp))
                }
            }
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(item.name, color = look.text, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // The end of a path says the most.
            Text("From ${shortFolder(item.folder)}", color = look.dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            Text(about, color = look.dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Leaves out the part that is the same for everything on the phone. */
internal fun shortFolder(folder: String): String {
    val phone = "/storage/emulated/0"
    return if (folder == phone) "Internal storage" else folder.removePrefix("$phone/")
}
