package com.agentide.core.filesystem

/**
 * A small `.gitignore` matcher (v0.11.0, project export).
 *
 * Supported, following git's rules closely enough for export:
 * - blank lines and `#` comments are ignored
 * - `!` negates (re-includes); the LAST matching rule wins
 * - a trailing `/` matches directories only (and everything
 *   under them)
 * - a leading `/` (or any `/` inside the pattern) anchors it
 *   to the directory the `.gitignore` lives in; without a `/`
 *   the pattern matches the basename at any depth
 * - `*` matches any run of characters except `/`, `?` one
 *   character except `/`, `**` any characters including `/`
 *
 * Not supported: `\#` / `\!` escapes and character classes
 * (`[a-z]`) — they are treated as literal text. Rare in real
 * projects, and a missed exclusion only ever means a file is
 * exported that git would have skipped. Known simplification:
 * a `!` rule can re-include a file under an ignored directory;
 * git forbids that (the directory itself must be re-included).
 *
 * [isIgnored] returns null when no rule matched, so a caller
 * layering several `.gitignore` files (shallow → deep) can let
 * the deepest decision win.
 */
class Gitignore private constructor(private val rules: List<Rule>) {

    /**
     * Is [relativePath] (relative to this file's directory)
     * ignored? Null when no rule matched. [isDirectory] matters
     * for directory-only rules.
     */
    fun isIgnored(relativePath: String, isDirectory: Boolean): Boolean? {
        val path = relativePath.trim('/').ifEmpty { return null }
        var decision: Boolean? = null
        for (rule in rules) {
            if (rule.matches(path, isDirectory)) decision = !rule.negated
        }
        return decision
    }

    private class Rule(
        val negated: Boolean,
        val dirOnly: Boolean,
        val anchored: Boolean,
        val regex: Regex,
    ) {
        /** Does this rule match [path] — or a parent directory of it (ignoring a directory ignores everything under it)? */
        fun matches(path: String, isDirectory: Boolean): Boolean {
            if (matchesPath(path)) {
                // A dir-only rule never matches a file itself.
                if (!dirOnly || isDirectory) return true
            }
            var parent = path.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) {
                if (matchesPath(parent)) return true
                parent = parent.substringBeforeLast('/', "")
            }
            return false
        }

        private fun matchesPath(path: String): Boolean {
            if (anchored) return regex.matches(path)
            // Basename match: the last segment.
            val base = path.substringAfterLast('/')
            return regex.matches(base)
        }
    }

    companion object {
        fun parse(text: String): Gitignore {
            val rules = text.lineSequence()
                .map { it.trimEnd() }
                .filter { it.isNotBlank() && !it.startsWith('#') }
                .mapNotNull { line ->
                    var pattern = line
                    val negated = pattern.startsWith('!')
                    if (negated) pattern = pattern.substring(1)
                    if (pattern.isBlank()) return@mapNotNull null
                    val dirOnly = pattern.endsWith('/')
                    if (dirOnly) pattern = pattern.dropLast(1)
                    val anchored = pattern.startsWith('/') || pattern.contains('/')
                    if (pattern.startsWith('/')) pattern = pattern.drop(1)
                    Rule(negated, dirOnly, anchored, globToRegex(pattern))
                }
                .toList()
            return Gitignore(rules)
        }

        /** Translates one gitignore glob (no leading/trailing `/`) to a full-match regex. */
        internal fun globToRegex(pattern: String): Regex {
            val out = StringBuilder("^")
            var i = 0
            while (i < pattern.length) {
                when {
                    pattern.startsWith("**/", i) -> {
                        out.append("(?:.*/)?")
                        i += 3
                    }
                    pattern.startsWith("/**", i) -> {
                        out.append("(?:/.*)?")
                        i += 3
                    }
                    pattern.startsWith("**", i) -> {
                        out.append(".*")
                        i += 2
                    }
                    pattern[i] == '*' -> {
                        out.append("[^/]*")
                        i++
                    }
                    pattern[i] == '?' -> {
                        out.append("[^/]")
                        i++
                    }
                    else -> {
                        out.append(Regex.escape(pattern[i].toString()))
                        i++
                    }
                }
            }
            out.append('$')
            return Regex(out.toString())
        }
    }
}
