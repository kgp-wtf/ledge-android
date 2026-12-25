package ledge.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The files of a folder as tiles. Set [real] to false for files that aren't on the phone as such, like those in a ZIP. */
@Composable
fun FileGrid(
    groups: Map<String, List<FileItem>>,
    closed: Set<String>,
    folder: String,
    picked: Set<String>,
    showExtensions: Boolean,
    state: LazyGridState,
    padding: PaddingValues,
    onFold: (String) -> Unit,
    onTap: (FileItem) -> Unit,
    onHold: (FileItem) -> Unit,
    real: Boolean = true,
) {
    val way = LocalLayoutDirection.current
    LazyVerticalGrid(
        GridCells.Adaptive(108.dp), Modifier.fillMaxSize(), state,
        PaddingValues(
            padding.calculateStartPadding(way) + 8.dp, padding.calculateTopPadding(),
            padding.calculateEndPadding(way) + 8.dp, padding.calculateBottomPadding(),
        ),
    ) {
        for ((group, members) in groups) {
            if (group.isNotEmpty()) {
                item("/$group", { GridItemSpan(maxLineSpan) }, "heading") {
                    Heading(group, members.size, group in closed, Modifier.animateItem()) { onFold(group) }
                }
            }
            if (group !in closed || group.isEmpty()) {
                items(members, { it.name }, contentType = { "file" }) { file ->
                    FileTile(folder, file, file.name in picked, showExtensions, real, Modifier.animateItem(), { onTap(file) }) { onHold(file) }
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String, count: Int, closed: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val turn by animateFloatAsState(if (closed) -90f else 0f, label = "arrow")
    Row(
        // The grid itself has 8 dp at its sides.
        modifier.fillMaxWidth().clickable(onClickLabel = if (closed) "Expand" else "Collapse", onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp).semantics { heading() },
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        GlyphIcon(Glyph.Down, null, look.dim, Modifier.size(16.dp).rotate(turn))
        Text(text, color = look.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text("$count", color = look.faint, fontSize = 13.sp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileTile(
    folder: String, file: FileItem, picked: Boolean, showExtensions: Boolean, real: Boolean,
    modifier: Modifier, onTap: () -> Unit, onHold: () -> Unit,
) {
    val touch = LocalHapticFeedback.current
    val glyph = remember(file) { glyphOf(file) }
    val name = remember(file, showExtensions) { file.name.removeSuffix(hiddenEnd(file, showExtensions)) }
    val picture by thumbnail("$folder/${file.name}", file, glyph, 320, real)
    Column(
        modifier.fillMaxWidth().padding(2.dp).clip(RoundedCornerShape(20.dp))
            .background(if (picked) look.select else look.select.copy(alpha = 0f))
            .combinedClickable(
                onLongClickLabel = "Select",
                onLongClick = {
                    touch.performHapticFeedback(HapticFeedbackType.LongPress)
                    onHold()
                },
                onClick = onTap,
            )
            .semantics { selected = picked }
            .padding(6.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
    ) {
        val shape = RoundedCornerShape(15.dp)
        val plain = file.kind == Kind.Folder || picture != null
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(shape)
                .then(if (plain) Modifier else Modifier.background(look.card).border(0.8.dp, look.edge, shape)),
            Alignment.Center,
        ) {
            when {
                picture != null -> Image(picture!!, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                file.kind == Kind.Folder -> GlyphIcon(glyph, null, look.accent, Modifier.fillMaxSize(0.92f))
                else -> GlyphIcon(glyph, null, look.dim, Modifier.size(36.dp))
            }
            if (picked) {
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp).clip(CircleShape).background(look.accent), Alignment.Center) {
                    GlyphIcon(Glyph.Check, null, look.window, Modifier.size(18.dp))
                }
            }
        }
        Text(
            // Every tile leaves room for two lines, so that rows line up.
            name, Modifier.fillMaxWidth().padding(horizontal = 2.dp), look.text, fontSize = 13.sp, lineHeight = 17.sp,
            textAlign = TextAlign.Center, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}
