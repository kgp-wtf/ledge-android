package ledge.app

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONException

/** The folders the user wants at hand, in the order they were added. */
class Favorites(private val prefs: SharedPreferences) {
    var all: List<String> by mutableStateOf(read())
        private set

    fun has(path: String) = path in all

    fun toggle(path: String) = keep(if (has(path)) all - path else all + path)

    /** A folder has a new name or place: it and the favorites inside it follow. */
    fun moved(old: String, new: String) = keep(all.map { if (within(it, old)) new + it.substring(old.length) else it }.distinct())

    /** A folder is gone, and with it the favorites inside it. */
    fun removed(path: String) = keep(all.filterNot { within(it, path) })

    private fun within(path: String, folder: String) = path == folder || path.startsWith("$folder/")

    private fun keep(new: List<String>) {
        if (new == all) return
        all = new
        prefs.edit { putString(KEY, JSONArray(new).toString()) }
    }

    /** JSON, so that a path can have any character in it. */
    private fun read(): List<String> = try {
        val list = JSONArray(prefs.getString(KEY, null) ?: "[]")
        List(list.length()) { list.getString(it) }
    } catch (_: JSONException) {
        emptyList()
    }

    private companion object {
        const val KEY = "favorites"
    }
}

/** The favorites on the start page. Nothing at all while there are none. */
@Composable
fun FavoriteTiles(favorites: List<Shortcut>, open: (String) -> Unit) {
    if (favorites.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Favorites", Modifier.padding(start = 4.dp, top = 12.dp, end = 4.dp).semantics { heading() },
            look.dim, fontSize = 14.sp, fontWeight = FontWeight.Medium,
        )
        for (pair in favorites.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (one in pair) FavoriteTile(one, Modifier.weight(1f)) { open(one.path) }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun FavoriteTile(one: Shortcut, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier.fillMaxWidth().clip(shape).background(look.card).border(0.8.dp, look.edge, shape)
            .clickable(onClick = onClick).padding(16.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        GlyphIcon(one.icon, null, if (one.icon == Glyph.Folder) look.accent else look.dim, Modifier.size(22.dp))
        Text(one.name, color = look.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
