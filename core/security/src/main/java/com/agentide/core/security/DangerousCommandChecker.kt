package com.agentide.core.security

/**
 * Dangerous-command detection (Phase 13).
 *
 * Pure classifier: given one pasted command line, returns a
 * human-readable description of the danger, or null when the line
 * is safe. It never blocks anything by itself — the terminal
 * ViewModel asks the user to confirm a flagged paste, and the
 * confirmation (or cancellation) is audit-logged.
 *
 * The list is deliberately narrow: only commands that destroy data,
 * the filesystem, or the machine, or that pipe remote code straight
 * into a shell. Ordinary `rm file.txt` or `git push` are NOT
 * flagged. Detection is syntactic and can be evaded by a determined
 * user typing by hand — it exists to catch accidents (notably
 * pastes), not to sandbox the shell (see SECURITY.md: a same-UID
 * shell cannot be sandboxed by the app).
 */
object DangerousCommandChecker {

    /** Returns a danger description for [line], or null when safe. */
    fun check(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
        // Strip a leading `sudo ` — the danger is the command itself.
        val command = trimmed.removePrefix("sudo ").trim()
        for ((pattern, description) in RULES) {
            if (pattern.containsMatchIn(command)) return description
        }
        return null
    }

    /** Checks every line of a pasted block; returns the first danger found. */
    fun checkBlock(text: String): String? {
        for (line in text.lines()) {
            check(line)?.let { return it }
        }
        return null
    }

    private val RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\brm\s+(-[a-zA-Z]*[rf][a-zA-Z]*|--recursive|--force)\b.*\s(/|~|\${'$'}HOME|/home|/data|\*|\.)\s*$""") to
            "Recursive delete of a root/home directory",
        Regex("""\brm\s+--no-preserve-root\b""") to
            "Recursive delete with --no-preserve-root",
        Regex("""\bmkfs(\.\w+)?\b""") to "Filesystem format (mkfs)",
        Regex("""\bdd\b.*\bof=/dev/""") to "Raw disk write (dd to a device)",
        Regex("""[>\s]/dev/(sd|hd|vd|nvme|mmcblk)\w*""") to "Write to a raw disk device",
        Regex(""":\(\)\s*\{\s*:\|:\s*&\s*\}\s*;""") to "Fork bomb",
        Regex("""\bchmod\s+(-R\s+)?777\s+(/|~|\${'$'}HOME)""") to "chmod 777 on a root/home directory",
        Regex("""\bchown\s+-R\s+\S+\s+(/|~|\${'$'}HOME)""") to "Recursive ownership change of a root/home directory",
        Regex("""\b(curl|wget)\b.*\|\s*(sh|bash)\b""") to "Remote code piped straight into a shell",
        Regex("""\bgit\s+push\s+--force\b""") to "Force push (rewrites shared history)",
        Regex("""\bgit\s+reset\s+--hard\b""") to "Hard reset (discards uncommitted work)",
        Regex("""\bgit\s+clean\s+-[a-zA-Z]*f[a-zA-Z]*d""") to "git clean -fd (deletes untracked files)",
        Regex("""\bshutdown\b|\breboot\b""") to "Shutdown / reboot",
    )
}
