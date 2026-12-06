package com.agentide.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.agentide.core.common.settings.AppTheme

/**
 * AgentIDE is dark-first, with a real light palette from Phase 2.
 *
 * Palette (industrial, low-noise):
 * - dark background #0D1117, surface #161B22, borders #30363D
 * - light background #F6F8FA, surface #FFFFFF, borders #D0D7DE
 * - accent: deep green #0E5A44 (dark) / #1A7F64 (light) is reserved
 *   for primary actions and the agent "running" indicator so it reads
 *   as one system, not decoration.
 */
private val DarkColors = darkColorScheme(
    primary = Color(0xFF2EA97C),
    onPrimary = Color(0xFF06281D),
    primaryContainer = Color(0xFF0E5A44),
    onPrimaryContainer = Color(0xFFD7F5E8),
    secondary = Color(0xFF8B949E),
    onSecondary = Color(0xFF0D1117),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF161B22),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF21262D),
    onSurfaceVariant = Color(0xFF8B949E),
    outline = Color(0xFF30363D),
    error = Color(0xFFF85149),
    onError = Color(0xFFFFFFFF),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF1A7F64),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFBFE9D8),
    onPrimaryContainer = Color(0xFF06281D),
    secondary = Color(0xFF57606A),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F8FA),
    onBackground = Color(0xFF1F2328),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1F2328),
    surfaceVariant = Color(0xFFEAEEF2),
    onSurfaceVariant = Color(0xFF57606A),
    outline = Color(0xFFD0D7DE),
    error = Color(0xFFCF222E),
    onError = Color(0xFFFFFFFF),
)

/**
 * Applies the user's [theme] choice: SYSTEM follows the OS,
 * LIGHT/DARK force the matching palette.
 */
@Composable
fun AgentIDETheme(theme: AppTheme = AppTheme.SYSTEM, content: @Composable () -> Unit) {
    val darkTheme = when (theme) {
        AppTheme.SYSTEM -> isSystemInDarkTheme()
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
