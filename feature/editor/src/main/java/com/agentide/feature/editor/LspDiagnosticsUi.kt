package com.agentide.feature.editor

import androidx.compose.ui.graphics.Color

/**
 * LSP diagnostics presentation (v0.14.0).
 *
 * Only the severity colour remains: Sora draws the diagnostic
 * squiggles itself (v0.23.0), so the offset mapping and
 * underline spans the old Compose editor needed are deleted.
 * The Problems sheet still uses [diagnosticColor] for its dots.
 */

/** Underline/dot colour for a severity; readable on light and dark. */
fun diagnosticColor(severity: String): Color = when (severity) {
    "error" -> Color(0xFFE5484D)
    "warning" -> Color(0xFFF5A524)
    else -> Color(0xFF7A9CC6) // info / hint: muted blue.
}
