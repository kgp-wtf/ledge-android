package ledge.app

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Line icons on a 24 by 24 grid. */
enum class Glyph(private val path: String, private val filled: Boolean = false) {
    Back("M15 5 L8 12 L15 19"),
    Next("M9.5 6 L15.5 12 L9.5 18"),
    Down("M6 9.5 L12 15.5 L18 9.5"),
    Up("M12 19 V5 M6 11 L12 5 L18 11"),
    Close("M6 6 L18 18 M18 6 L6 18"),
    Check("M5 12.5 L10 17.5 L19 7.5"),
    Search("M17 11 A6 6 0 1 1 5 11 A6 6 0 1 1 17 11 M15.5 15.5 L20 20"),
    View("M4 7 H13 M18 7 H20 M4 17 H6 M11 17 H20 M18 7 A2.5 2.5 0 1 1 13 7 A2.5 2.5 0 1 1 18 7 M11 17 A2.5 2.5 0 1 1 6 17 A2.5 2.5 0 1 1 11 17"),
    NewFolder("M20 11 V9 A2 2 0 0 0 18 7 H12 L10 4.5 H5 A2 2 0 0 0 3 6.5 V17 A2 2 0 0 0 5 19 H12 M18 14 V21 M14.5 17.5 H21.5"),
    Copy("M9 9 H18 A2 2 0 0 1 20 11 V19 A2 2 0 0 1 18 21 H10 A2 2 0 0 1 8 19 V11 A2 2 0 0 1 10 9 M5 15 A2 2 0 0 1 4 13 V5 A2 2 0 0 1 6 3 H14 A2 2 0 0 1 16 5"),
    Move("M3 17 V6.5 A2 2 0 0 1 5 4.5 H10 L12 7 H19 A2 2 0 0 1 21 9 V17 A2 2 0 0 1 19 19 H5 A2 2 0 0 1 3 17 M8 13 H16 M13 10 L16 13 L13 16"),
    Share("M12 15 V3.5 M8 7 L12 3 L16 7 M6 11 H5 V20 H19 V11 H18"),
    Delete("M4.5 7 H19.5 M9 7 V4.5 H15 V7 M6.5 7 L7.5 20 H16.5 L17.5 7 M10 11 V16 M14 11 V16"),
    More("M5 12 H5.01 M12 12 H12.01 M19 12 H19.01"),
    SelectAll("M4 6 A2 2 0 0 1 6 4 H18 A2 2 0 0 1 20 6 V18 A2 2 0 0 1 18 20 H6 A2 2 0 0 1 4 18 Z M8 12.3 L11 15.3 L16 9.3"),
    Rename("M4 20 L5 16 L16 5 L19 8 L8 19 Z M14 7 L17 10"),
    Zip("M6 3 H14 L19 8 V21 H6 Z M10 3 V5 M10 7 V9 M10 11 V13 M9 15 H11 V18 H9 Z"),
    Phone("M8 2.5 H16 A2 2 0 0 1 18 4.5 V19.5 A2 2 0 0 1 16 21.5 H8 A2 2 0 0 1 6 19.5 V4.5 A2 2 0 0 1 8 2.5 M11 18.5 H13"),
    Card("M9 2.5 H17 A2 2 0 0 1 19 4.5 V19.5 A2 2 0 0 1 17 21.5 H7 A2 2 0 0 1 5 19.5 V6.5 Z M9.5 6 V9 M12.5 6 V9 M15.5 6 V9"),
    Download("M12 4 V15 M7 10.5 L12 15.5 L17 10.5 M5 20 H19"),
    Camera("M4 8 H8 L9.5 5.5 H14.5 L16 8 H20 V19 H4 Z M15.5 13 A3.5 3.5 0 1 1 8.5 13 A3.5 3.5 0 1 1 15.5 13"),
    Picture("M4 5 H20 V19 H4 Z M4 16 L9 11.5 L13 15 L16 12.5 L20 16 M16.5 9 A1 1 0 1 1 14.5 9 A1 1 0 1 1 16.5 9"),
    Music("M9 17.5 V5.5 L19 3.5 V15.5 M9 17.5 A2.5 2.5 0 1 1 4 17.5 A2.5 2.5 0 1 1 9 17.5 M19 15.5 A2.5 2.5 0 1 1 14 15.5 A2.5 2.5 0 1 1 19 15.5"),
    Video("M3 6 H15 V18 H3 Z M15 11 L21 7.5 V16.5 L15 13"),
    Document("M6 3 H14 L19 8 V21 H6 Z M14 3 V8 H19 M9 12.5 H16 M9 16.5 H14"),
    Page("M6 3 H14 L19 8 V21 H6 Z M14 3 V8 H19"),
    App("M4 4 H10.5 V10.5 H4 Z M13.5 4 H20 V10.5 H13.5 Z M4 13.5 H10.5 V20 H4 Z M13.5 13.5 H20 V20 H13.5 Z"),
    Link("M10 14 A4 4 0 0 0 15.7 14 L19 10.7 A4 4 0 0 0 13.3 5 L12 6.3 M14 10 A4 4 0 0 0 8.3 10 L5 13.3 A4 4 0 0 0 10.7 19 L12 17.7"),
    Star("M12 3.5 L14.6 8.9 L20.5 9.7 L16.2 13.8 L17.3 19.7 L12 16.9 L6.7 19.7 L7.8 13.8 L3.5 9.7 L9.4 8.9 Z"),
    Settings("M12 8.8 A3.2 3.2 0 1 1 12 15.2 A3.2 3.2 0 1 1 12 8.8 M10.4 3 H13.6 L14.2 5.6 L16 6.6 L18.5 5.8 L20.1 8.6 L18.2 10.4 V13.6 L20.1 15.4 L18.5 18.2 L16 17.4 L14.2 18.4 L13.6 21 H10.4 L9.8 18.4 L8 17.4 L5.5 18.2 L3.9 15.4 L5.8 13.6 V10.4 L3.9 8.6 L5.5 5.8 L8 6.6 L9.8 5.6 Z"),
    Grid("M4 4 H10 V10 H4 Z M14 4 H20 V10 H14 Z M4 14 H10 V20 H4 Z M14 14 H20 V20 H14 Z"),
    Extract("M3 18 V6.5 A1.5 1.5 0 0 1 4.5 5 H9 L11 7.5 H19.5 A1.5 1.5 0 0 1 21 9 V18 A1.5 1.5 0 0 1 19.5 19.5 H4.5 A1.5 1.5 0 0 1 3 18 Z M12 10 V16.5 M9.2 13.8 L12 16.5 L14.8 13.8"),
    Folder("M3 18 V6 A2 2 0 0 1 5 4 H9.6 A2 2 0 0 1 11.1 4.7 L12.6 6.5 H19 A2 2 0 0 1 21 8.5 V18 A2 2 0 0 1 19 20 H5 A2 2 0 0 1 3 18 Z", filled = true);

    val image: ImageVector by lazy {
        val ink = SolidColor(Color.Black)
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
            pathData = addPathNodes(path),
            fill = ink.takeIf { filled },
            stroke = ink.takeUnless { filled },
            strokeLineWidth = if (this == More) 2.6f else 1.7f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()
    }
}

@Composable
fun GlyphIcon(glyph: Glyph, label: String?, tint: Color, modifier: Modifier = Modifier) = Icon(glyph.image, label, modifier, tint)

fun glyphOf(file: FileItem): Glyph {
    if (file.kind == Kind.Folder) return Glyph.Folder
    if (file.kind == Kind.Link) return Glyph.Link
    val mime = mimeOf(file.name).orEmpty()
    return when (extensionOf(file.name)) {
        "zip", "7z", "rar", "tar", "gz", "xz", "zst" -> Glyph.Zip
        "apk", "apks", "xapk" -> Glyph.App
        "pdf", "doc", "docx", "odt", "xls", "xlsx", "ppt", "pptx", "epub", "md", "csv" -> Glyph.Document
        else -> when (mime.substringBefore('/')) {
            "image" -> Glyph.Picture
            "video" -> Glyph.Video
            "audio" -> Glyph.Music
            "text" -> Glyph.Document
            else -> Glyph.Page
        }
    }
}
