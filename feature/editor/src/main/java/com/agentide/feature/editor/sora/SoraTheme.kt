package com.agentide.feature.editor.sora

import android.content.Context
import androidx.core.graphics.ColorUtils
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import org.eclipse.tm4e.core.registry.IThemeSource
import java.io.ByteArrayInputStream

/**
 * Material colors the Sora editor chrome is patched to
 * (v0.23.0). Token colors (keywords, comments, strings...)
 * come from the bundled TextMate theme and are left alone.
 */
data class SoraPatchArgs(
    val isDark: Boolean,
    val editorSurface: Int,
    val surfaceContainer: Int,
    val highSurfaceContainer: Int,
    val onSurface: Int,
    val selectionBg: Int,
    val handleColor: Int,
    val gutterColor: Int,
    val currentLine: Int,
    val dividerColor: Int,
    val errorColor: Int,
)

/**
 * Builds the editor color scheme (v0.23.0). Mirrors
 * Xed-Editor's `editor/ThemeManager` + `XedColorScheme`,
 * simplified: the base theme is the bundled darcula.json
 * (dark) or quietlight.json (light) from assets, and only the
 * editor chrome colors are patched to AgentIDE's Material
 * scheme. No per-app token-color merge (Xed merges its own
 * theme's tokens; AgentIDE uses the base theme as-is).
 */
object SoraTheme {

    fun createColorScheme(
        context: Context,
        patches: SoraPatchArgs,
    ): TextMateColorScheme {
        val themeAsset =
            if (patches.isDark) "textmate/darcula.json"
            else "textmate/quietlight.json"
        val themeName =
            if (patches.isDark) "darcula.json" else "quietlight.json"
        val bytes = context.assets.open(themeAsset).readBytes()
        val themeModel = ThemeModel(
            IThemeSource.fromInputStream(
                ByteArrayInputStream(bytes),
                themeName,
                null,
            ),
        )
        return AgentIdeColorScheme(patches, themeModel)
    }

    private class AgentIdeColorScheme(
        patches: SoraPatchArgs,
        themeModel: ThemeModel,
        themeRegistry: ThemeRegistry = ThemeRegistry.getInstance(),
    ) : TextMateColorScheme(themeRegistry, themeModel) {

        // NOT a constructor property: the super-constructor
        // chain calls applyDefault() twice before this class's
        // fields are assigned (v0.23.1 crashed here — NPE on
        // patches.editorSurface). The patches are stored in
        // this nullable field instead, so applyDefault() can
        // tell they are not ready yet, exactly like Sora's own
        // TextMateColorScheme guards on rawTheme == null.
        private var patchArgs: SoraPatchArgs? = null

        init {
            patchArgs = patches
            themeRegistry.loadTheme(themeModel)
            applyPatches(patches)
        }

        override fun applyDefault() {
            super.applyDefault()
            // During the super-constructor calls patchArgs is
            // still null — skip those; the init block applies
            // the patches once construction completes. A later
            // theme change (onChangeTheme -> setTheme) calls
            // applyDefault again, and then the patches are
            // re-applied here so they are not lost.
            patchArgs?.let { applyPatches(it) }
        }

        private fun applyPatches(patches: SoraPatchArgs) {
            fun set(color: Int, vararg types: Int) {
                types.forEach { setColor(it, color) }
            }
            fun Int.withAlpha(alpha: Float): Int =
                ColorUtils.setAlphaComponent(this, (alpha * 255).toInt())

            set(patches.editorSurface, EditorColorScheme.WHOLE_BACKGROUND)
            set(
                patches.gutterColor,
                EditorColorScheme.LINE_NUMBER_BACKGROUND,
                EditorColorScheme.LINE_NUMBER_PANEL,
            )
            set(patches.currentLine, EditorColorScheme.CURRENT_LINE)
            set(
                patches.selectionBg,
                EditorColorScheme.TEXT_SELECTED,
                EditorColorScheme.SELECTED_TEXT_BACKGROUND,
                EditorColorScheme.MATCHED_TEXT_BACKGROUND,
            )
            set(patches.handleColor, EditorColorScheme.SELECTION_HANDLE)
            set(
                patches.surfaceContainer,
                EditorColorScheme.COMPLETION_WND_BACKGROUND,
                EditorColorScheme.TEXT_ACTION_WINDOW_BACKGROUND,
            )
            set(
                patches.highSurfaceContainer,
                EditorColorScheme.COMPLETION_WND_ITEM_CURRENT,
            )
            set(
                patches.onSurface,
                EditorColorScheme.COMPLETION_WND_TEXT_PRIMARY,
                EditorColorScheme.TEXT_NORMAL,
            )
            set(
                patches.onSurface.withAlpha(0.7f),
                EditorColorScheme.COMPLETION_WND_TEXT_SECONDARY,
            )
            set(patches.dividerColor, EditorColorScheme.LINE_DIVIDER)
            set(patches.errorColor, EditorColorScheme.PROBLEM_ERROR)
        }
    }
}
