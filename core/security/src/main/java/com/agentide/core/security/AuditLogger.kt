package com.agentide.core.security

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Security audit log (Phase 13).
 *
 * Append-only, one JSON object per line, under
 * `filesDir/audit/audit.log` (bound in AppModule). Only
 * security-relevant events are recorded — permission decisions,
 * server/runtime lifecycle, dangerous-command confirmations, and
 * git network operations — never file contents, prompts,
 * credentials or command output. Anything that looks like a secret
 * is redacted before writing (see [redact]).
 */
interface AuditLogger {
    fun log(action: String, target: String? = null, result: String? = null, detail: String? = null)
}

/** [AuditLogger] writing to `[logDir]/audit.log`, rotating at 1 MiB. */
class FileAuditLogger(private val logDir: File) : AuditLogger {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun log(action: String, target: String?, result: String?, detail: String?) {
        val entry = buildEntry(action, target, result, detail)
        scope.launch {
            runCatching {
                logDir.mkdirs()
                val file = File(logDir, "audit.log")
                if (file.exists() && file.length() > MAX_LOG_BYTES) {
                    // Rotate: keep the newest half.
                    val bytes = file.readBytes()
                    file.writeBytes(bytes.takeLast((MAX_LOG_BYTES / 2).toInt()).toByteArray())
                }
                file.appendText(entry + "\n")
            }
        }
    }

    private fun buildEntry(action: String, target: String?, result: String?, detail: String?): String {
        // java.time needs API 26; SimpleDateFormat works on minSdk 24.
        // SimpleDateFormat is not thread-safe — guard the shared instance.
        val ts = synchronized(ISO8601) { ISO8601.format(Date(System.currentTimeMillis())) }
        val fields = listOf(
            "\"ts\":\"$ts\"",
            "\"action\":${jsonString(redact(action))}",
            target?.let { "\"target\":${jsonString(redact(it))}" },
            result?.let { "\"result\":${jsonString(redact(it))}" },
            detail?.let { "\"detail\":${jsonString(redact(it))}" },
        ).filterNotNull()
        return "{${fields.joinToString(",")}}"
    }

    private fun jsonString(value: String): String =
        "\"" + value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r") + "\""

    companion object {
        private const val MAX_LOG_BYTES = 1_048_576L

        private val ISO8601 = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        /**
         * Redacts anything that looks like a secret: `key=value`
         * pairs whose key mentions password/token/secret/api-key,
         * and long base64-ish tokens. Callers must still avoid
         * passing secrets — this is a second line of defence.
         */
        fun redact(text: String): String {
            var out = SECRET_KV_REGEX.replace(text, "$1=***")
            out = LONG_TOKEN_REGEX.replace(out, "***")
            return out
        }

        private val SECRET_KV_REGEX =
            Regex("(?i)(password|passwd|token|secret|api[_-]?key|auth)\\s*[\"':=]+\\s*[^\\s\",}]+", RegexOption.IGNORE_CASE)
        private val LONG_TOKEN_REGEX = Regex("[A-Za-z0-9+/=_-]{32,}")
    }
}
