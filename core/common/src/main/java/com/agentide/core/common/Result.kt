package com.agentide.core.common

/**
 * Explicit error taxonomy. Every subsystem returns [Result] instead of
 * throwing across module boundaries, and every failure carries a
 * machine-readable [AppError] so the UI can decide what to show and
 * what to retry — without ever leaking secrets or raw stack traces.
 */
sealed class AppError(open val message: String) {
    /** The requested path is outside the workspace or fails validation. */
    data class InvalidPath(override val message: String) : AppError(message)

    /** A file or directory was not found inside the workspace. */
    data class NotFound(override val message: String) : AppError(message)

    /** The runtime (Termux bootstrap / proot distro) is not ready. */
    data class RuntimeUnavailable(override val message: String) : AppError(message)

    /** OpenCode is not installed, not running, or returned an error. */
    data class AgentUnavailable(override val message: String) : AppError(message)

    /** Network call to a configured AI provider (via OpenCode) failed. */
    data class Network(override val message: String) : AppError(message)

    /** The operation was cancelled by the user or by lifecycle teardown. */
    data class Cancelled(override val message: String) : AppError(message)

    /** Permission denied by the OS, the user, or a permission prompt. */
    data class PermissionDenied(override val message: String) : AppError(message)

    /** Catch-all for unexpected failures; [cause] is logged, never shown raw. */
    data class Unknown(override val message: String, val cause: Throwable? = null) : AppError(message)
}

/**
 * Result type used across all module boundaries.
 * `Success` carries the value; `Failure` carries a typed [AppError].
 * Never return fake/placeholder data in a Success.
 */
sealed class Result<out T> {
    data class Success<T>(val value: T) : Result<T>()
    data class Failure(val error: AppError) : Result<Nothing>()

    val isSuccess: Boolean get() = this is Success
    val isFailure: Boolean get() = this is Failure

    fun getOrNull(): T? = (this as? Success)?.value
    fun errorOrNull(): AppError? = (this as? Failure)?.error

    inline fun <R> map(transform: (T) -> R): Result<R> = when (this) {
        is Success -> Success(transform(value))
        is Failure -> this
    }

    inline fun <R> flatMap(transform: (T) -> Result<R>): Result<R> = when (this) {
        is Success -> transform(value)
        is Failure -> this
    }
}
