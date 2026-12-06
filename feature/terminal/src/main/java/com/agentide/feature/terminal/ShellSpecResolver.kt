package com.agentide.feature.terminal

import android.content.Context
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.ProjectDao
import com.agentide.core.filesystem.WorkspaceRoots
import com.agentide.runtime.manager.RuntimeConstants
import com.agentide.runtime.manager.RuntimeManager
import com.agentide.runtime.manager.RuntimePaths
import com.agentide.runtime.manager.RuntimeState
import com.agentide.terminal.pty.ShellSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * Resolves which shell a terminal session should fork (v0.8.0).
 *
 * Extracted verbatim from [TerminalViewModel] so the Terminal tab
 * and the Editor's terminal panel resolve the same shell the same
 * way, instead of each duplicating the logic:
 *
 * 1. Runtime READY → proot guest, `/bin/bash -l`, the
 *    project bound at /work. (Alpine installs bash as its
 *    first package group, so the shell is the same on both
 *    distros — v0.16.0.)
 * 2. Anything else → `/system/bin/sh` (honest fallback; the status
 *    line says the runtime is not installed).
 */
@Singleton
class ShellSpecResolver @Inject constructor(
    private val runtimeManager: RuntimeManager,
    private val settingsRepository: SettingsRepository,
    private val projectDao: ProjectDao,
    @ApplicationContext private val context: Context,
) {

    suspend fun resolve(projectId: String?): ShellSpec {
        val projectRoot = currentProjectRoot(projectId)
        val status = runtimeManager.status.value
        if (status.state == RuntimeState.READY) {
            // proot argv minus the binary: the PTY layer takes the
            // executable as shell and the rest as args.
            val fullArgv = RuntimePaths.prootCommand(
                context,
                command = listOf("/bin/bash", "-l"),
                workingDirectory = projectRoot,
            )
            return ShellSpec(
                shell = fullArgv.first(),
                args = fullArgv.drop(1),
                workingDirectory = RuntimePaths.rootfsDir(context).absolutePath,
                environment = runtimeManager.environment().map { (k, v) -> "$k=$v" },
                label = "${status.prootDistro ?: RuntimeConstants.DEFAULT_PROOT_DISTRO} (proot)",
            )
        }
        return ShellSpec(
            shell = "/system/bin/sh",
            args = emptyList(),
            workingDirectory = projectRoot,
            environment = listOf(
                "PATH=/system/bin:/system/xbin",
                "TERM=xterm-256color",
                "HOME=${context.filesDir.absolutePath}",
            ),
            label = "System shell (runtime not installed)",
        )
    }

    private suspend fun currentProjectRoot(projectId: String?): String {
        val projectsDir = WorkspaceRoots.projectsDir(context)
        if (!projectsDir.exists()) projectsDir.mkdirs()
        if (projectId == null) return projectsDir.absolutePath
        val project = projectDao.getById(projectId) ?: return projectsDir.absolutePath
        val root = File(project.rootPath)
        return if (root.isDirectory) root.absolutePath else projectsDir.absolutePath
    }
}
