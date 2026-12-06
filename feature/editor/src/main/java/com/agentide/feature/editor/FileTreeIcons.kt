package com.agentide.feature.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.agentide.feature.git.DiffStat

/** Which icon a file-tree row shows (v0.8.2). Pure — the drawer maps it to an ImageVector. */
enum class FileIconKind {
    FOLDER,
    FOLDER_OPEN,
    CODE,
    TEXT,
    IMAGE,
    FILE,
}

/**
 * Icon for a tree entry, by name and type. Directories show an
 * open folder while expanded; files are grouped by extension so
 * code, documents and images are recognisable at a glance.
 */
fun fileIconKindFor(name: String, isDirectory: Boolean, expanded: Boolean): FileIconKind {
    if (isDirectory) return if (expanded) FileIconKind.FOLDER_OPEN else FileIconKind.FOLDER
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "go", "rs", "php",
        "html", "htm", "css", "json", "xml", "yml", "yaml", "toml", "sh",
        "c", "h", "cpp", "cs", "rb", "swift" -> FileIconKind.CODE
        "md", "txt", "text" -> FileIconKind.TEXT
        "png", "jpg", "jpeg", "gif", "webp", "svg", "bmp" -> FileIconKind.IMAGE
        else -> FileIconKind.FILE
    }
}

/**
 * Icon tint for a file, by extension (v0.20.0, VS Code style).
 * Directories are NOT tinted here — the caller uses the theme
 * primary for them. The palette is deliberately mid-tone so it
 * reads on both light and dark surfaces (a light gold like
 * #FFD43B would vanish on a white row). Plain values, so it is
 * unit-testable on the JVM.
 */
fun fileIconColorFor(name: String): Color {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "kt", "kts" -> Color(0xFF7F52FF) // Kotlin purple
        "java" -> Color(0xFFE76F00) // Java orange
        "py", "js", "jsx" -> Color(0xFFD9A404) // Python / JS gold
        "ts", "tsx" -> Color(0xFF3178C6) // TypeScript blue
        "go" -> Color(0xFF0087A8) // Go cyan, darkened
        "rs" -> Color(0xFFB7410E) // Rust orange-brown
        "php" -> Color(0xFF777BB4) // PHP purple-grey
        "html", "htm" -> Color(0xFFE34C26) // HTML orange-red
        "css" -> Color(0xFF1572B6) // CSS blue
        "json" -> Color(0xFFB58900) // JSON amber
        "xml" -> Color(0xFFE67E22) // XML orange
        "yml", "yaml" -> Color(0xFFC0392B) // YAML red
        "toml", "gradle", "properties" -> Color(0xFF2E7D32) // config green
        "sh" -> Color(0xFF43A047) // shell green
        "c", "h", "cpp" -> Color(0xFF5B7FA6) // C steel blue
        "cs" -> Color(0xFF178600) // C# green
        "rb" -> Color(0xFFCC342D) // Ruby red
        "swift" -> Color(0xFFF05138) // Swift orange
        "md" -> Color(0xFF519ABA) // Markdown blue
        "png", "jpg", "jpeg", "gif", "webp", "svg", "bmp" -> Color(0xFF26A69A) // image teal
        else -> Color(0xFF8A8A8A) // text + unknown: neutral grey
    }
}

/**
 * "+N −M" git badge (v0.20.0), shared by the editor drawer and
 * the workspace list. Shown only when something changed — clean
 * files stay bare.
 */
@Composable
fun DiffStatBadge(stats: DiffStat) {
    if (stats.added == 0 && stats.deleted == 0) return
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (stats.added > 0) {
            Text(
                "+${stats.added}",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF2EA97C),
            )
        }
        if (stats.deleted > 0) {
            Text(
                "-${stats.deleted}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/**
 * Whether the editor can preview this file as an image (v0.8.8).
 * BitmapFactory decodes png / jpg / gif / webp / bmp; SVG is
 * shown with the image icon in the tree but cannot be decoded
 * on Android, so opening one fails honestly instead of showing
 * binary garbage.
 */
fun isViewableImage(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
}
