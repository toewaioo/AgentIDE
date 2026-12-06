package com.agentide.feature.editor

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Cross-destination open-file requests (Phase 3).
 *
 * Workspace and Editor are separate NavHost destinations, so the
 * Workspace cannot call the editor directly. It calls
 * [requestOpen] and then navigates; [EditorViewModel] collects
 * [openFileRequests] (buffered, so a request made before the Editor
 * destination exists is not lost) and opens the file in Monaco.
 */
@Singleton
class EditorNavigation @Inject constructor() {

    private val _openFileRequests = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 64,
    )

    val openFileRequests: SharedFlow<String> = _openFileRequests.asSharedFlow()

    /** Requests that [path] (relative to the current project root) be opened. */
    fun requestOpen(path: String) {
        _openFileRequests.tryEmit(path)
    }
}
