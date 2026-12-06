package com.agentide.core.common.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Appearance theme. */
enum class AppTheme { SYSTEM, LIGHT, DARK }

/** Performance profile (Phase 13): controls background work budgets. */
enum class PerformanceProfile { BATTERY_SAVER, BALANCED, PERFORMANCE }

/** All user-facing settings, persisted in DataStore Preferences. */
data class AppSettings(
    val theme: AppTheme = AppTheme.SYSTEM,
    val autoSave: Boolean = true,
    val autoSaveDelayMs: Long = 1000,
    val terminalFontSize: Int = 14,
    val editorFontSize: Int = 14,
    val showHiddenFiles: Boolean = false,
    val performanceProfile: PerformanceProfile = PerformanceProfile.BALANCED,
    /** Id of the currently selected project (Room projects table), or null. */
    val currentProjectId: String? = null,
    /**
     * The first-run setup wizard (v0.12.0) has been shown and
     * finished or skipped. False on a fresh install, so the
     * wizard appears exactly once.
     */
    val setupDone: Boolean = false,
    /**
     * Order of the terminal extra-keys bar chips, as [ExtraKey]
     * names (v0.8.5 — Ko: "key bar က item တွေကိုလည်းနေရာရွေ့လို့ရအောင်လုပ်ပေးပါ").
     * Stored as plain names because :core:common cannot depend
     * on :feature:terminal; the terminal module maps them back
     * and appends any missing keys in default order.
     */
    val keyBarOrder: List<String> = DEFAULT_KEY_BAR_ORDER,
    /**
     * The Linux distribution the runtime installs (v0.16.0 — Ko:
     * "ubuntuနဲ့ alpine ရွေးလိုရအောင်မလုပ်မယ် downloadမလုပ်ခင်").
     * Stored as a plain id string ("ubuntu" / "alpine") because
     * :core:common cannot depend on :runtime:manager; the
     * runtime module maps it back with LinuxDistro.fromId.
     * Ubuntu is the default (and the fallback for unknown ids).
     */
    val linuxDistro: String = "ubuntu",
) {
    companion object {
        /**
         * Default key order (Termux's default extra-keys layout,
         * v0.8.7 — Ko's screenshot): ESC / — HOME ↑ END PGUP
         * SHIFT, then TAB CTRL ALT ← ↓ → PGDN.
         */
        val DEFAULT_KEY_BAR_ORDER: List<String> = listOf(
            "ESC", "SLASH", "MINUS",
            "HOME", "UP", "END", "PGUP",
            "SHIFT",
            "TAB", "CTRL", "ALT",
            "LEFT", "DOWN", "RIGHT", "PGDN",
        )
    }
}

/** Single source of truth for settings. Implementations never fake values. */
interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings)
    suspend fun setTheme(theme: AppTheme)
    suspend fun setAutoSave(enabled: Boolean)
    suspend fun setAutoSaveDelayMs(delayMs: Long)
    suspend fun setTerminalFontSize(size: Int)
    suspend fun setEditorFontSize(size: Int)
    suspend fun setShowHiddenFiles(show: Boolean)
    suspend fun setPerformanceProfile(profile: PerformanceProfile)
    suspend fun setCurrentProjectId(id: String?)
    suspend fun setKeyBarOrder(order: List<String>)
    suspend fun setLinuxDistro(id: String)
}

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "agentide_settings",
)

private object Keys {
    val THEME = stringPreferencesKey("theme")
    val AUTO_SAVE = booleanPreferencesKey("auto_save")
    val AUTO_SAVE_DELAY_MS = longPreferencesKey("auto_save_delay_ms")
    val TERMINAL_FONT_SIZE = intPreferencesKey("terminal_font_size")
    val EDITOR_FONT_SIZE = intPreferencesKey("editor_font_size")
    val SHOW_HIDDEN_FILES = booleanPreferencesKey("show_hidden_files")
    val PERFORMANCE_PROFILE = stringPreferencesKey("performance_profile")
    val CURRENT_PROJECT_ID = stringPreferencesKey("current_project_id")
    val KEY_BAR_ORDER = stringPreferencesKey("key_bar_order")
    val SETUP_DONE = booleanPreferencesKey("setup_done")
    val LINUX_DISTRO = stringPreferencesKey("linux_distro")
}

/** DataStore-backed [SettingsRepository]. Created once, in :app's Hilt module. */
class DataStoreSettingsRepository(context: Context) : SettingsRepository {

    private val dataStore = context.applicationContext.settingsDataStore

    override val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        AppSettings(
            theme = prefs[Keys.THEME]?.let { runCatching { AppTheme.valueOf(it) }.getOrNull() }
                ?: AppTheme.SYSTEM,
            autoSave = prefs[Keys.AUTO_SAVE] ?: true,
            autoSaveDelayMs = prefs[Keys.AUTO_SAVE_DELAY_MS] ?: 1000L,
            terminalFontSize = prefs[Keys.TERMINAL_FONT_SIZE] ?: 14,
            editorFontSize = prefs[Keys.EDITOR_FONT_SIZE] ?: 14,
            showHiddenFiles = prefs[Keys.SHOW_HIDDEN_FILES] ?: false,
            performanceProfile = prefs[Keys.PERFORMANCE_PROFILE]?.let {
                runCatching { PerformanceProfile.valueOf(it) }.getOrNull()
            } ?: PerformanceProfile.BALANCED,
            currentProjectId = prefs[Keys.CURRENT_PROJECT_ID],
            setupDone = prefs[Keys.SETUP_DONE] ?: false,
            keyBarOrder = prefs[Keys.KEY_BAR_ORDER]
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.takeIf { it.isNotEmpty() }
                ?: AppSettings.DEFAULT_KEY_BAR_ORDER,
            linuxDistro = prefs[Keys.LINUX_DISTRO] ?: "ubuntu",
        )
    }

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        // Read-modify-write through a single edit transaction.
        dataStore.edit { prefs ->
            val current = AppSettings(
                theme = prefs[Keys.THEME]?.let { runCatching { AppTheme.valueOf(it) }.getOrNull() }
                    ?: AppTheme.SYSTEM,
                autoSave = prefs[Keys.AUTO_SAVE] ?: true,
                autoSaveDelayMs = prefs[Keys.AUTO_SAVE_DELAY_MS] ?: 1000L,
                terminalFontSize = prefs[Keys.TERMINAL_FONT_SIZE] ?: 14,
                editorFontSize = prefs[Keys.EDITOR_FONT_SIZE] ?: 14,
                showHiddenFiles = prefs[Keys.SHOW_HIDDEN_FILES] ?: false,
                performanceProfile = prefs[Keys.PERFORMANCE_PROFILE]?.let {
                    runCatching { PerformanceProfile.valueOf(it) }.getOrNull()
                } ?: PerformanceProfile.BALANCED,
                currentProjectId = prefs[Keys.CURRENT_PROJECT_ID],
                setupDone = prefs[Keys.SETUP_DONE] ?: false,
                keyBarOrder = prefs[Keys.KEY_BAR_ORDER]
                    ?.split(",")
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.takeIf { it.isNotEmpty() }
                    ?: AppSettings.DEFAULT_KEY_BAR_ORDER,
                linuxDistro = prefs[Keys.LINUX_DISTRO] ?: "ubuntu",
            )
            val next = transform(current)
            prefs[Keys.THEME] = next.theme.name
            prefs[Keys.AUTO_SAVE] = next.autoSave
            prefs[Keys.AUTO_SAVE_DELAY_MS] = next.autoSaveDelayMs
            prefs[Keys.TERMINAL_FONT_SIZE] = next.terminalFontSize
            prefs[Keys.EDITOR_FONT_SIZE] = next.editorFontSize
            prefs[Keys.SHOW_HIDDEN_FILES] = next.showHiddenFiles
            prefs[Keys.PERFORMANCE_PROFILE] = next.performanceProfile.name
            prefs[Keys.KEY_BAR_ORDER] = next.keyBarOrder.joinToString(",")
            prefs[Keys.SETUP_DONE] = next.setupDone
            prefs[Keys.LINUX_DISTRO] = next.linuxDistro
            if (next.currentProjectId == null) prefs.remove(Keys.CURRENT_PROJECT_ID)
            else prefs[Keys.CURRENT_PROJECT_ID] = next.currentProjectId
        }
    }

    override suspend fun setTheme(theme: AppTheme) = update { it.copy(theme = theme) }
    override suspend fun setAutoSave(enabled: Boolean) = update { it.copy(autoSave = enabled) }
    override suspend fun setAutoSaveDelayMs(delayMs: Long) = update { it.copy(autoSaveDelayMs = delayMs) }
    override suspend fun setTerminalFontSize(size: Int) = update { it.copy(terminalFontSize = size) }
    override suspend fun setEditorFontSize(size: Int) = update { it.copy(editorFontSize = size) }
    override suspend fun setShowHiddenFiles(show: Boolean) = update { it.copy(showHiddenFiles = show) }
    override suspend fun setPerformanceProfile(profile: PerformanceProfile) =
        update { it.copy(performanceProfile = profile) }

    override suspend fun setCurrentProjectId(id: String?) = update { it.copy(currentProjectId = id) }

    override suspend fun setKeyBarOrder(order: List<String>) =
        update { it.copy(keyBarOrder = order) }

    override suspend fun setLinuxDistro(id: String) =
        update { it.copy(linuxDistro = id) }
}
