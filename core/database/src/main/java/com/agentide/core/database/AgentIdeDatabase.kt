package com.agentide.core.database

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase

/**
 * AgentIDE Room database (Room 3.0.3, androidx.room3).
 *
 * Version 1 — Phase 1 schema. Every later schema change gets a
 * migration (never fallbackToDestructiveMigration in release builds).
 * Large logs (terminal scrollback, full agent transcripts) live in
 * files, not in this database — see the entity docs.
 */
@Database(
    entities = [
        ProjectEntity::class,
        EditorTabEntity::class,
        TerminalSessionEntity::class,
        AgentSessionEntity::class,
        AgentEventEntity::class,
        AgentConfigurationEntity::class,
        RuntimeInstallationEntity::class,
        GitRepositoryEntity::class,
        WorkspaceSettingsEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AgentIdeDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun editorTabDao(): EditorTabDao
    abstract fun terminalSessionDao(): TerminalSessionDao
    abstract fun agentSessionDao(): AgentSessionDao
    abstract fun runtimeInstallationDao(): RuntimeInstallationDao
}

object DatabaseProvider {
    fun create(context: Context): AgentIdeDatabase =
        Room.databaseBuilder(
            context.applicationContext,
            AgentIdeDatabase::class.java,
            "agentide.db",
        ).build()
}
