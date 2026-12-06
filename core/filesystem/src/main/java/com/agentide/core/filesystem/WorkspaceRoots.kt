package com.agentide.core.filesystem

import android.content.Context
import com.agentide.core.common.storage.ProjectStorage
import java.io.File

/**
 * Canonical on-device locations for user projects (Phase 4).
 *
 * The projects root is resolved by [ProjectStorage] (v0.10.0):
 * `<filesDir>/projects` by default, or
 * `/storage/emulated/0/AgentIDE` when the user switched to phone
 * storage and granted All-files access. Every caller goes through
 * here, so the workspace, the terminal and the runtime bind
 * (`<projects>:/work`) always agree on one location.
 */
object WorkspaceRoots {

    /** The active projects root — see [ProjectStorage.projectsDir]. Callers create it with `mkdirs()` as needed. */
    fun projectsDir(context: Context): File = ProjectStorage.projectsDir(context)
}
