package com.agentide.editor.lsp

/**
 * Language-server registry (Phase 11).
 *
 * Every package name, binary and flag below was verified against live
 * upstream on 2026-11-29 (npm registry + project docs). Versions are
 * the latest published at that date; the manager never pins a version
 * itself — installs use the package's `latest` tag.
 *
 * - `installCommand` runs once, inside the proot distro, when the
 *   binary is missing. `null` means "no auto-install in this release"
 *   and the note says how to provide the server manually.
 * - `installCheck` runs first; exit code 0 means the binary is
 *   already present and no install is attempted.
 * - `runCommand` is the exact argv used to start the server.
 */
data class LspServerDefinition(
    val id: String,
    val name: String,
    val languageIds: List<String>,
    /** One-shot install argv, or null when there is no auto-install. */
    val installCommand: List<String>?,
    /** Argv used to start the server (first element = binary). */
    val runCommand: List<String>,
    /** Argv whose exit code 0 means the server binary is present. */
    val installCheck: List<String>,
    /** Human-readable note (version verified, install caveats). */
    val note: String,
)

object LspServerRegistry {

    val all: List<LspServerDefinition> = listOf(
        LspServerDefinition(
            id = "pyright",
            name = "Pyright",
            languageIds = listOf("python"),
            installCommand = listOf("npm", "install", "-g", "pyright"),
            runCommand = listOf("pyright-langserver", "--stdio"),
            installCheck = listOf("which", "pyright-langserver"),
            note = "npm package pyright 1.1.414, verified 2026-11-29; " +
                "binary pyright-langserver --stdio.",
        ),
        LspServerDefinition(
            id = "typescript-language-server",
            name = "TypeScript Language Server",
            languageIds = listOf("typescript", "javascript", "typescriptreact", "javascriptreact"),
            installCommand = listOf("npm", "install", "-g", "typescript-language-server", "typescript"),
            runCommand = listOf("typescript-language-server", "--stdio"),
            installCheck = listOf("which", "typescript-language-server"),
            note = "npm package typescript-language-server 6.1.0, verified 2026-11-29; " +
                "the typescript package is installed alongside it because the server wraps tsserver.",
        ),
        LspServerDefinition(
            id = "vscode-json",
            name = "VS Code JSON Language Server",
            languageIds = listOf("json", "jsonc"),
            installCommand = listOf("npm", "install", "-g", "vscode-langservers-extracted"),
            runCommand = listOf("vscode-json-language-server", "--stdio"),
            installCheck = listOf("which", "vscode-json-language-server"),
            note = "npm package vscode-langservers-extracted 4.10.0, verified 2026-11-29.",
        ),
        LspServerDefinition(
            id = "vscode-html",
            name = "VS Code HTML Language Server",
            languageIds = listOf("html"),
            installCommand = listOf("npm", "install", "-g", "vscode-langservers-extracted"),
            runCommand = listOf("vscode-html-language-server", "--stdio"),
            installCheck = listOf("which", "vscode-html-language-server"),
            note = "npm package vscode-langservers-extracted 4.10.0, verified 2026-11-29.",
        ),
        LspServerDefinition(
            id = "vscode-css",
            name = "VS Code CSS Language Server",
            languageIds = listOf("css", "scss", "less"),
            installCommand = listOf("npm", "install", "-g", "vscode-langservers-extracted"),
            runCommand = listOf("vscode-css-language-server", "--stdio"),
            installCheck = listOf("which", "vscode-css-language-server"),
            note = "npm package vscode-langservers-extracted 4.10.0, verified 2026-11-29.",
        ),
        LspServerDefinition(
            id = "intelephense",
            name = "Intelephense",
            languageIds = listOf("php"),
            installCommand = listOf("npm", "install", "-g", "intelephense"),
            runCommand = listOf("intelephense", "--stdio"),
            installCheck = listOf("which", "intelephense"),
            note = "npm package intelephense 1.18.5, verified 2026-11-29; " +
                "the free version does not support textDocument/rename (it answers with an error).",
        ),
        LspServerDefinition(
            id = "rust-analyzer",
            name = "rust-analyzer",
            languageIds = listOf("rust"),
            installCommand = null,
            runCommand = listOf("rust-analyzer"),
            installCheck = listOf("which", "rust-analyzer"),
            note = "NOT an npm package: download the aarch64 release binary from " +
                "github.com/rust-lang/rust-analyzer and place it on the runtime PATH. " +
                "The install path is unverified in this release; the client supports a " +
                "manually configured server command.",
        ),
        LspServerDefinition(
            id = "gopls",
            name = "gopls",
            languageIds = listOf("go"),
            installCommand = listOf("go", "install", "golang.org/x/tools/gopls@latest"),
            runCommand = listOf("gopls"),
            installCheck = listOf("which", "gopls"),
            note = "Installed on demand via the runtime's Go toolchain; " +
                "not verified on-device in this release.",
        ),
        LspServerDefinition(
            id = "eclipse-jdtls",
            name = "Eclipse JDT Language Server",
            languageIds = listOf("java"),
            installCommand = null,
            runCommand = listOf("jdtls"),
            installCheck = listOf("which", "jdtls"),
            note = "Large download; supported via a manually configured server command only — " +
                "no auto-install in this release. Replace runCommand with the local jdtls " +
                "launcher if `jdtls` is not on the runtime PATH.",
        ),
    )

    /** The server definition serving [languageId], or null when none is registered. */
    fun forLanguage(languageId: String): LspServerDefinition? =
        all.firstOrNull { it.languageIds.contains(languageId) }

    /** LSP language id for a workspace path, from its file extension. */
    fun languageIdForPath(path: String): String? = when (path.substringAfterLast('.', "").lowercase()) {
        "py", "pyi" -> "python"
        "ts" -> "typescript"
        "js", "mjs", "cjs" -> "javascript"
        "tsx" -> "typescriptreact"
        "jsx" -> "javascriptreact"
        "json" -> "json"
        "html", "htm" -> "html"
        "css" -> "css"
        "scss" -> "scss"
        "less" -> "less"
        "php" -> "php"
        "rs" -> "rust"
        "go" -> "go"
        "java" -> "java"
        else -> null
    }
}
