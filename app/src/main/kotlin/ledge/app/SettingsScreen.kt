package ledge.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val SOURCE = "https://github.com/kgp-wtf/ledge-android"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(ledge: Ledge, updater: Updater, openTrash: () -> Unit, back: () -> Unit) {
    val links = LocalUriHandler.current
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        PageBar("Settings", back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 32.dp)) {
            Section("Appearance") {
                Text("Theme", Modifier.padding(top = 14.dp), look.text, fontSize = 16.sp)
                FlowRow(Modifier.padding(top = 4.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
                    for (one in Theme.entries) FilterChip(ledge.theme == one, { ledge.theme(one) }, { Text(one.label) })
                }
            }
            Section("Files") {
                Toggle("Show hidden files", ledge.showHidden, ledge::hidden)
                Toggle("Show file name extensions", ledge.showExtensions, ledge::extensions)
                Toggle("Move deleted files to the trash", ledge.trash, ledge::trash)
                if (!ledge.trash) Note("Deleted files are gone for good. Ledge asks first.")
                Link("Open the trash", openTrash)
            }
            Section("Updates") {
                Toggle("Look for updates every day", updater.automatic, updater::automatic)
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Version ${updater.installed}", Modifier.weight(1f), look.text, fontSize = 16.sp)
                    TextButton({ updater.check() }, enabled = !updater.checking && updater.part == null) {
                        Text(if (updater.checking) "Checking\u2026" else "Check for updates")
                    }
                }
            }
            Section("About") {
                Text("Ledge is free and open source, under the MIT license.", Modifier.padding(top = 14.dp), look.text, fontSize = 16.sp)
                Note("Glass effect based on rust-glass by Mohammad Amara (MIT)")
                Link("Source code on GitHub") {
                    // Not every phone has a browser.
                    runCatching { links.openUri(SOURCE) }.onFailure { ledge.message = "No app can open this link." }
                }
            }
        }
    }
}

/** The bar at the top of a page that isn't a folder. */
@Composable
internal fun PageBar(title: String, back: () -> Unit, tools: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { GlyphIcon(Glyph.Back, "Back", look.text) }
        Text(
            title, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() }, look.text,
            fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        tools()
    }

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Text(title, Modifier.padding(8.dp, 18.dp, 8.dp, 8.dp).semantics { heading() }, look.dim, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(look.card).border(0.8.dp, look.edge, shape).padding(horizontal = 16.dp, vertical = 4.dp),
        content = content,
    )
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(top = 2.dp, bottom = 8.dp), look.dim, fontSize = 14.sp)

@Composable
private fun Link(text: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f), look.text, fontSize = 16.sp)
    GlyphIcon(Glyph.Next, null, look.faint, Modifier.size(18.dp))
}
