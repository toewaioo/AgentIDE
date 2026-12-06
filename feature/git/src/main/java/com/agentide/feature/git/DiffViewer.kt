package com.agentide.feature.git

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Coloured unified-diff viewer (v0.15.0).
 *
 * Replaces the old plain monospace dump: every line gets the
 * background and text colour of its kind (green added, red removed,
 * blue hunk header, muted meta), with old/new line numbers in two
 * narrow columns — the same information as `git diff`, readable at
 * a glance. Long lines scroll horizontally; the whole diff scrolls
 * vertically with the Git tab (the caller caps the text at 10,000
 * chars, so a huge diff never builds thousands of rows).
 */
@Composable
fun DiffViewer(text: String, modifier: Modifier = Modifier) {
    val lines = remember(text) { parseDiff(text) }
    val hScroll = rememberScrollState()
    Box(modifier = modifier.horizontalScroll(hScroll)) {
        Column(modifier = Modifier.width(IntrinsicSize.Max)) {
            lines.forEach { line ->
                DiffRow(line)
            }
        }
    }
}

@Composable
private fun DiffRow(line: DiffLine) {
    val background = when (line.kind) {
        DiffLineKind.ADDED -> Color(0xFF2EA97C).copy(alpha = 0.14f)
        DiffLineKind.REMOVED -> Color(0xFFE5484D).copy(alpha = 0.14f)
        DiffLineKind.HUNK_HEADER -> Color(0xFF7A9CC6).copy(alpha = 0.14f)
        else -> Color.Transparent
    }
    val textColor = when (line.kind) {
        DiffLineKind.ADDED -> Color(0xFF2EA97C)
        DiffLineKind.REMOVED -> Color(0xFFE5484D)
        DiffLineKind.HUNK_HEADER -> MaterialTheme.colorScheme.primary
        DiffLineKind.FILE_HEADER -> MaterialTheme.colorScheme.onSurface
        DiffLineKind.META -> MaterialTheme.colorScheme.onSurfaceVariant
        DiffLineKind.CONTEXT -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier.fillMaxWidth().background(background),
    ) {
        LineNumber(line.oldLine)
        LineNumber(line.newLine)
        Text(
            text = line.text,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = if (line.kind == DiffLineKind.FILE_HEADER ||
                line.kind == DiffLineKind.HUNK_HEADER
            ) FontWeight.Bold else FontWeight.Normal,
            color = textColor,
            modifier = Modifier.padding(end = 8.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun LineNumber(number: Int?) {
    Text(
        text = number?.toString() ?: "",
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        textAlign = TextAlign.End,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.width(36.dp).padding(end = 6.dp),
        maxLines = 1,
    )
}
