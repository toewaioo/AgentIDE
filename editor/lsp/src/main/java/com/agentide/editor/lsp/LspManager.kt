package com.agentide.editor.lsp

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.editor.bridge.DiagnosticsProvider
import com.agentide.editor.bridge.EditorDiagnostic
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Owns LSP server processes and exposes them to the editor (Phase 11).
 *
 * Intended as a Hilt `@Singleton`: the app module binds an
 * [LspProcessFactory] (normally [RuntimeLspProcessFactory]) and passes
 * the current project's root. The `:feature:editor` UI calls
 * [openDocument] / [changeDocument] / [closeDocument] as files are
 * opened, edited and closed, and [ensureServer] when a language is
 * first needed; the bridge only reads diagnostics through
 * [diagnosticsFor].
 *
 * Honesty rules:
 * - If no server runs for a document, [diagnosticsFor] emits an empty
 *   list and [isServerRunning] is false. Diagnostics are never
 *   invented, and a missing server is never reported as running.
 * - A server that crashes is restarted at most [MAX_RESTARTS] times;
 *   after that it stays down and [ensureServer] returns Failure with
 *   "server crashed repeatedly".
 * - One process per (languageId, projectRoot); stopping the manager
 *   stops every server.
 */
@Singleton
class LspManager @Inject constructor(
    private val processFactory: LspProcessFactory,
    /** Absolute path of the project these servers serve. */
    private val projectRoot: File,
) : DiagnosticsProvider {

    companion object {
        const val MAX_RESTARTS = 3
        const val INSTALL_TIMEOUT_MS = 300_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var closed = false

    private data class OpenDocument(
        val uri: String,
        val languageId: String,
        var version: Int,
        var text: String,
    )

    private data class ServerHandle(
        val definition: LspServerDefinition,
        val projectRootPath: String,
        var client: LspClient?,
        var process: LspProcess?,
        var restarts: Int = 0,
        var crashedRepeatedly: Boolean = false,
        val openDocuments: MutableMap<String, OpenDocument> = mutableMapOf(),
    )

    private val lock = Any()
    private val servers = mutableMapOf<String, ServerHandle>()

    private fun key(languageId: String, projectRootPath: String): String =
        "$languageId|$projectRootPath"

    /**
     * Absolute file URI for a workspace-relative or absolute [path].
     *
     * URIs are GUEST paths (v0.14.0): the server runs inside proot,
     * where the projects dir is bound at `/work` — a host URI such
     * as `file:///data/…/projects/MyApp/main.py` names a file the
     * server cannot see, so it could never read imports or resolve
     * cross-file definitions. A project file `<root>/src/main.py`
     * becomes `file:///work/MyApp/src/main.py` (the guest sees the
     * real file); anything outside the project keeps its host URI.
     */
    fun uriFor(path: String): String {
        val file = File(path).let { if (it.isAbsolute) it else File(projectRoot, path) }
        val guestPath = guestPathFor(file) ?: return "file://" + file.absoluteFile.path
        return "file://$guestPath"
    }

    /** Guest path for a host file under the project root, or null when it is outside. */
    private fun guestPathFor(file: File): String? {
        val root = projectRoot.absoluteFile
        val absolute = file.absoluteFile
        if (absolute == root) return "/work/${root.name}"
        val prefix = root.path + File.separator
        if (!absolute.path.startsWith(prefix)) return null
        return "/work/${root.name}/${absolute.path.removePrefix(prefix)}"
    }

    /** Guest root URI sent in `initialize` (v0.14.0 — was the host path). */
    fun guestRootUri(): String = guestRootUriFor(projectRoot.path)

    private fun guestRootUriFor(projectRootPath: String): String =
        "file:///work/" + File(projectRootPath).name

    /**
     * Host path for a guest URI the server reported (go-to-definition
     * targets), or null when the URI is outside this project (e.g. a
     * standard-library file). A `file:///work/MyApp/…` URI maps back
     * to `<projectRoot>/…`; a host `file:///…` URI is returned as-is
     * when it is under the project root.
     */
    fun hostPathForUri(uri: String): String? {
        // Both URI spellings a server may send: file:///x and file:/x.
        val path = uri.removePrefix("file://").removePrefix("file:")
        val root = projectRoot.absoluteFile
        val prefix = "/work/${root.name}/"
        return when {
            path == "/work/${root.name}" -> root.path
            path.startsWith(prefix) -> File(root, path.removePrefix(prefix)).path
            else -> {
                val absolute = File(path).absoluteFile
                if (absolute == root || absolute.path.startsWith(root.path + File.separator)) {
                    absolute.path
                } else {
                    null
                }
            }
        }
    }

    // --- DiagnosticsProvider -------------------------------------------------

    /**
     * Latest diagnostics for [documentPath] (workspace-relative or
     * absolute). Emits an empty list when no server is running for the
     * document's language — it never starts a server on its own and
     * never invents a diagnostic.
     */
    override fun diagnosticsFor(documentPath: String): Flow<List<EditorDiagnostic>> {
        val languageId = LspServerRegistry.languageIdForPath(documentPath) ?: return flowOf(emptyList())
        val uri = uriFor(documentPath)
        val handle = synchronized(lock) { servers[key(languageId, projectRoot.path)] }
        val client = handle?.client ?: return flowOf(emptyList())
        return client.diagnostics.map { byUri ->
            byUri[uri]?.map { it.toEditorDiagnostic(documentPath) } ?: emptyList()
        }
    }

    /** True only when a live server process exists for this language + project. */
    fun isServerRunning(languageId: String, projectRootPath: String = projectRoot.path): Boolean =
        synchronized(lock) {
            val handle = servers[key(languageId, projectRootPath)]
            handle?.client != null && handle.process?.isAlive() == true
        }

    // --- server lifecycle ----------------------------------------------------

    /**
     * Starts the server for [languageId] if it is not already running:
     * installs it first when [LspServerDefinition.installCommand] is
     * present and the binary is missing, then starts the process and
     * runs `initialize`. Idempotent — a running server returns Success
     * immediately.
     */
    suspend fun ensureServer(
        languageId: String,
        projectRootPath: String = projectRoot.path,
    ): Result<Unit> {
        val definition = LspServerRegistry.forLanguage(languageId)
            ?: return Result.Failure(AppError.Unknown("No language server registered for '$languageId'."))
        synchronized(lock) {
            val existing = servers[key(languageId, projectRootPath)]
            if (existing != null) {
                if (existing.crashedRepeatedly) {
                    return Result.Failure(
                        AppError.Unknown("Language server '${definition.name}' crashed repeatedly and will not restart."),
                    )
                }
                if (existing.client != null && existing.process?.isAlive() == true) {
                    return Result.Success(Unit)
                }
            }
        }
        // Binary present? If not, install (when an install command exists).
        when (val check = processFactory.runOneShot(definition.installCheck, projectRootPath)) {
            is Result.Success -> {
                if (check.value.exitCode != 0) {
                    val installed = installIfPossible(definition, projectRootPath)
                    if (installed is Result.Failure) return installed
                }
            }
            is Result.Failure -> return check
        }
        return startServer(definition, projectRootPath)
    }

    private suspend fun installIfPossible(
        definition: LspServerDefinition,
        projectRootPath: String,
    ): Result<Unit> {
        val install = definition.installCommand
            ?: return Result.Failure(
                AppError.Unknown(
                    "Language server '${definition.name}' is not installed. ${definition.note}",
                ),
            )
        return when (val result = processFactory.runOneShot(install, projectRootPath, INSTALL_TIMEOUT_MS)) {
            is Result.Success -> {
                if (result.value.exitCode == 0) {
                    Result.Success(Unit)
                } else {
                    Result.Failure(
                        AppError.Unknown(
                            "Installing '${definition.name}' failed (exit ${result.value.exitCode}): " +
                                result.value.stderr.trim().take(500),
                        ),
                    )
                }
            }
            is Result.Failure -> result
        }
    }

    private suspend fun startServer(
        definition: LspServerDefinition,
        projectRootPath: String,
    ): Result<Unit> {
        val started = processFactory.start(definition.runCommand, projectRootPath)
        val process = when (started) {
            is Result.Success -> started.value
            is Result.Failure -> return started
        }
        val client = LspClient(process)
        val rootUri = guestRootUriFor(projectRootPath)
        return when (val initialized = client.initialize(rootUri)) {
            is Result.Success -> {
                val handle = synchronized(lock) {
                    val existing = servers.values.firstOrNull {
                        it.definition == definition && it.projectRootPath == projectRootPath
                    } ?: ServerHandle(definition, projectRootPath, null, null)
                    existing.client = client
                    existing.process = process
                    // One handle per (languageId, root): register it under
                    // EVERY language id this server serves, so lookups by
                    // any of them (e.g. "javascript" for the TS server)
                    // find the same live process.
                    definition.languageIds.forEach { lid ->
                        servers[key(lid, projectRootPath)] = existing
                    }
                    existing
                }
                // Re-open documents the previous incarnation knew about.
                handle.openDocuments.values.forEach { doc ->
                    client.didOpen(doc.uri, doc.languageId, doc.version, doc.text)
                }
                // Watch for crashes; restart (bounded) when the process dies.
                scope.launch {
                    client.readerDone.await()
                    onServerExited(definition, projectRootPath)
                }
                Result.Success(Unit)
            }
            is Result.Failure -> {
                client.close()
                process.destroy()
                initialized
            }
        }
    }

    private fun onServerExited(definition: LspServerDefinition, projectRootPath: String) {
        if (closed) return // Deliberate shutdown: never restart.
        // Restart only when the manager still owns this server and the
        // crash budget is not spent. Restart is best-effort: a failed
        // restart leaves the server down and ensureServer reports it.
        val handle = synchronized(lock) {
            servers.values.firstOrNull {
                it.definition == definition && it.projectRootPath == projectRootPath
            }
        } ?: return
        synchronized(lock) {
            if (handle.restarts >= MAX_RESTARTS) {
                handle.crashedRepeatedly = true
                handle.client = null
                handle.process = null
                return
            }
            handle.restarts += 1
            handle.client = null
            handle.process = null
        }
        scope.launch {
            startServer(definition, projectRootPath)
        }
    }

    /** Stops every server and releases the manager's scope. */
    fun close() {
        closed = true
        val handles = synchronized(lock) {
            servers.values.toList().also { servers.clear() }
        }
        handles.forEach { it.client?.close() }
        scope.cancel()
    }

    // --- documents -----------------------------------------------------------

    /**
     * Opens [path] in its server (starting the server first when
     * needed). [text] is the current full content; the client uses
     * full-sync, so [changeDocument] re-sends the whole text.
     */
    suspend fun openDocument(path: String, text: String): Result<Unit> {
        val languageId = LspServerRegistry.languageIdForPath(path)
            ?: return Result.Failure(AppError.Unknown("No language server registered for '$path'."))
        val definition = LspServerRegistry.forLanguage(languageId)!!
        when (val ensured = ensureServer(languageId)) {
            is Result.Failure -> return ensured
            is Result.Success -> Unit
        }
        val uri = uriFor(path)
        val handle = synchronized(lock) {
            servers.values.firstOrNull {
                it.definition == definition && it.projectRootPath == projectRoot.path
            }
        }
            ?: return Result.Failure(AppError.Unknown("Language server '${definition.name}' is not running."))
        val client = handle.client
            ?: return Result.Failure(AppError.Unknown("Language server '${definition.name}' is not running."))
        synchronized(lock) {
            handle.openDocuments[uri] = OpenDocument(uri, languageId, 1, text)
        }
        client.didOpen(uri, languageId, 1, text)
        return Result.Success(Unit)
    }

    /** Sends the full new [text] for an already-open document. */
    fun changeDocument(path: String, text: String): Result<Unit> {
        val languageId = LspServerRegistry.languageIdForPath(path)
            ?: return Result.Failure(AppError.Unknown("No language server registered for '$path'."))
        val uri = uriFor(path)
        val handle = synchronized(lock) {
            servers.values.firstOrNull {
                it.projectRootPath == projectRoot.path && it.definition.languageIds.contains(languageId)
            }
        }
        val doc = handle?.openDocuments?.get(uri)
            ?: return Result.Failure(AppError.Unknown("Document is not open in a language server: $path"))
        val client = handle.client
            ?: return Result.Failure(AppError.Unknown("Language server is not running."))
        synchronized(lock) { doc.version += 1 }
        client.didChange(uri, doc.version, text)
        synchronized(lock) { doc.text = text }
        return Result.Success(Unit)
    }

    /** Closes a document in its server; the server keeps running. */
    fun closeDocument(path: String): Result<Unit> {
        val uri = uriFor(path)
        val (handle, client) = synchronized(lock) {
            val h = servers.values.firstOrNull { it.openDocuments.containsKey(uri) }
            h to h?.client
        }
        if (handle == null || client == null) {
            return Result.Failure(AppError.Unknown("Document is not open in a language server: $path"))
        }
        synchronized(lock) { handle.openDocuments.remove(uri) }
        client.didClose(uri)
        return Result.Success(Unit)
    }

    // --- language features (UI calls these; the bridge wires diagnostics only) ---

    private fun clientFor(path: String): Result<LspClient> {
        val languageId = LspServerRegistry.languageIdForPath(path)
            ?: return Result.Failure(AppError.Unknown("No language server registered for '$path'."))
        val handle = synchronized(lock) {
            servers.values.firstOrNull {
                it.projectRootPath == projectRoot.path && it.definition.languageIds.contains(languageId)
            }
        }
        val client = handle?.client
            ?: return Result.Failure(
                AppError.Unknown(
                    "No language server running for '$languageId'. Call ensureServer first.",
                ),
            )
        return Result.Success(client)
    }

    suspend fun completion(path: String, line: Int, character: Int): Result<List<String>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.completion(uriFor(path), line, character)
    }

    suspend fun hover(path: String, line: Int, character: Int): Result<String?> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.hover(uriFor(path), line, character)
    }

    suspend fun definition(path: String, line: Int, character: Int): Result<List<LspLocation>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.definition(uriFor(path), line, character)
    }

    suspend fun references(path: String, line: Int, character: Int): Result<List<LspLocation>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.references(uriFor(path), line, character)
    }

    suspend fun formatting(path: String): Result<List<LspTextEdit>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.formatting(uriFor(path))
    }

    suspend fun rename(path: String, line: Int, character: Int, newName: String): Result<Map<String, List<LspTextEdit>>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.rename(uriFor(path), line, character, newName)
    }
}
