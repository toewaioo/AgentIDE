package com.agentide.feature.git

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.Result
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.ProjectDao
import com.agentide.core.security.AuditLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class GitUiState(
    val projectName: String? = null,
    val isRepository: Boolean = false,
    val status: GitStatus? = null,
    val branches: List<GitBranch> = emptyList(),
    val commits: List<GitCommit> = emptyList(),
    /** "path" + whether the diff is of the staged version. */
    val selectedDiff: SelectedDiff? = null,
    val isBusy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

data class SelectedDiff(val path: String, val staged: Boolean, val text: String)

/**
 * Owns the Git tab state (Phase 10).
 *
 * All git work goes through [GitService] (real CLI, real exit
 * codes). Commit is an explicit user action with a typed message —
 * nothing here ever commits on its own, and agent modifications
 * are never auto-committed.
 */
@HiltViewModel
class GitViewModel @Inject constructor(
    private val gitService: GitService,
    private val settingsRepository: SettingsRepository,
    private val projectDao: ProjectDao,
    private val auditLogger: AuditLogger,
) : ViewModel() {

    private val stateFlow = MutableStateFlow(GitUiState())
    val uiState: StateFlow<GitUiState> = stateFlow.asStateFlow()

    private var projectRoot: String? = null

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val root = resolveProjectRoot() ?: run {
                stateFlow.value = GitUiState(error = "No project is open. Create or open a project first.")
                return@launch
            }
            projectRoot = root
            stateFlow.value = stateFlow.value.copy(
                projectName = File(root).name,
                isBusy = true,
                error = null,
                notice = null,
            )
            when (val repo = gitService.isRepository(root)) {
                is Result.Failure -> stateFlow.value = stateFlow.value.copy(
                    isBusy = false,
                    error = repo.error.message,
                )
                is Result.Success -> {
                    if (!repo.value) {
                        stateFlow.value = stateFlow.value.copy(
                            isRepository = false,
                            status = null,
                            branches = emptyList(),
                            commits = emptyList(),
                            selectedDiff = null,
                            isBusy = false,
                        )
                    } else {
                        stateFlow.value = stateFlow.value.copy(isRepository = true)
                        loadStatusAndHistory(root)
                    }
                }
            }
        }
    }

    fun initRepository() {
        val root = projectRoot ?: return
        runGitAction("Repository initialised.") {
            gitService.init(root)
        }
    }

    fun stage(path: String) = runGitAction(null) {
        val root = projectRoot ?: return@runGitAction Result.Failure(
            com.agentide.core.common.AppError.Unknown("No project is open."),
        )
        gitService.stage(root, path)
    }

    fun stageAll() = runGitAction(null) {
        val root = projectRoot ?: return@runGitAction Result.Failure(
            com.agentide.core.common.AppError.Unknown("No project is open."),
        )
        gitService.stageAll(root)
    }

    fun unstage(path: String) = runGitAction(null) {
        val root = projectRoot ?: return@runGitAction Result.Failure(
            com.agentide.core.common.AppError.Unknown("No project is open."),
        )
        gitService.unstage(root, path)
    }

    fun restore(path: String, staged: Boolean) = runGitAction("Discarded changes to $path.") {
        val root = projectRoot ?: return@runGitAction Result.Failure(
            com.agentide.core.common.AppError.Unknown("No project is open."),
        )
        gitService.restore(root, path, staged)
    }

    /** Explicit user action only — the UI passes a typed message. */
    fun commit(message: String) = runGitAction("Committed.", auditAction = "git.commit") {
        val root = projectRoot ?: return@runGitAction Result.Failure(
            com.agentide.core.common.AppError.Unknown("No project is open."),
        )
        gitService.commit(root, message)
    }

    fun checkout(branch: String) = runGitAction("Checked out $branch.") {
        val root = projectRoot ?: return@runGitAction Result.Failure(
            com.agentide.core.common.AppError.Unknown("No project is open."),
        )
        gitService.checkout(root, branch)
    }

    fun createBranch(name: String) = runGitAction("Created branch $name.") {
        val root = projectRoot ?: return@runGitAction Result.Failure(
            com.agentide.core.common.AppError.Unknown("No project is open."),
        )
        gitService.createBranch(root, name)
    }

    fun pull() = runGitOutputAction(auditAction = "git.pull") {
        val root = projectRoot ?: return@runGitOutputAction Result.Failure(
            com.agentide.core.common.AppError.Unknown("No project is open."),
        )
        gitService.pull(root)
    }

    fun push() = runGitOutputAction(auditAction = "git.push") {
        val root = projectRoot ?: return@runGitOutputAction Result.Failure(
            com.agentide.core.common.AppError.Unknown("No project is open."),
        )
        gitService.push(root)
    }

    fun showDiff(path: String, staged: Boolean) {
        val root = projectRoot ?: return
        viewModelScope.launch {
            when (val result = gitService.diff(root, path, staged)) {
                is Result.Success -> stateFlow.value = stateFlow.value.copy(
                    selectedDiff = SelectedDiff(path, staged, result.value),
                    error = null,
                )
                is Result.Failure -> stateFlow.value = stateFlow.value.copy(
                    error = result.error.message,
                )
            }
        }
    }

    fun clearDiff() {
        stateFlow.value = stateFlow.value.copy(selectedDiff = null)
    }

    fun clearError() {
        stateFlow.value = stateFlow.value.copy(error = null, notice = null)
    }

    private suspend fun loadStatusAndHistory(root: String) {
        val statusResult = gitService.status(root)
        val branchesResult = gitService.branches(root)
        val logResult = gitService.log(root)
        val error = (statusResult as? Result.Failure)?.error
            ?: (branchesResult as? Result.Failure)?.error
            ?: (logResult as? Result.Failure)?.error
        stateFlow.value = stateFlow.value.copy(
            status = (statusResult as? Result.Success)?.value,
            branches = (branchesResult as? Result.Success)?.value ?: emptyList(),
            commits = (logResult as? Result.Success)?.value ?: emptyList(),
            isBusy = false,
            error = error?.message,
        )
    }

    /** Runs a git action, then reloads status/history on success. */
    private fun runGitAction(notice: String?, auditAction: String? = null, action: suspend () -> Result<Unit>) {
        val root = projectRoot
        viewModelScope.launch {
            stateFlow.value = stateFlow.value.copy(isBusy = true, error = null, notice = null)
            when (val result = action()) {
                is Result.Success -> {
                    auditAction?.let { auditLogger.log(it, target = stateFlow.value.projectName, result = "ok") }
                    stateFlow.value = stateFlow.value.copy(notice = notice)
                    if (root != null) loadStatusAndHistory(root)
                }
                is Result.Failure -> {
                    auditAction?.let {
                        auditLogger.log(it, target = stateFlow.value.projectName, result = "failed", detail = result.error.message)
                    }
                    stateFlow.value = stateFlow.value.copy(
                        isBusy = false,
                        error = result.error.message,
                    )
                }
            }
        }
    }

    /** Runs pull/push and shows the real git output as the notice. */
    private fun runGitOutputAction(auditAction: String? = null, action: suspend () -> Result<String>) {
        val root = projectRoot
        viewModelScope.launch {
            stateFlow.value = stateFlow.value.copy(isBusy = true, error = null, notice = null)
            when (val result = action()) {
                is Result.Success -> {
                    auditAction?.let { auditLogger.log(it, target = stateFlow.value.projectName, result = "ok") }
                    stateFlow.value = stateFlow.value.copy(
                        notice = result.value.ifBlank { "Done." },
                    )
                    if (root != null) loadStatusAndHistory(root)
                }
                is Result.Failure -> {
                    auditAction?.let {
                        auditLogger.log(it, target = stateFlow.value.projectName, result = "failed", detail = result.error.message)
                    }
                    stateFlow.value = stateFlow.value.copy(
                        isBusy = false,
                        error = result.error.message,
                    )
                }
            }
        }
    }

    private suspend fun resolveProjectRoot(): String? {
        val currentId = settingsRepository.settings.first().currentProjectId ?: return null
        val project = projectDao.getById(currentId) ?: return null
        val root = File(project.rootPath)
        return if (root.isDirectory) root.absolutePath else null
    }
}
