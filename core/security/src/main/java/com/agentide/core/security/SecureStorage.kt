package com.agentide.core.security

/**
 * Secure storage for credentials (provider API keys, OpenCode password,
 * SSH key passphrases, git credentials).
 *
 * Phase 1: interface only. The Phase 13 implementation uses
 * EncryptedSharedPreferences backed by Android Keystore
 * (MasterKey, AES256-GCM). Rules that already apply:
 * - No secret is ever written to Room, logs, or files in cleartext.
 * - No secret is ever passed to JavaScript / the WebView.
 * - The OpenCode server password (OPENCODE_PASSWORD) is stored here
 *   and injected into the server's environment at launch, never
 *   written to a project file.
 */
interface SecureStorage {
    suspend fun put(key: String, value: String)
    suspend fun get(key: String): String?
    suspend fun remove(key: String)
    suspend fun contains(key: String): Boolean
}

object SecureStorageKeys {
    /** Basic-auth password for the local OpenCode server (user `opencode`). */
    const val OPENCODE_PASSWORD = "opencode_password"

    /** Provider API keys, keyed as "provider:<provider-id>:api_key". */
    fun providerApiKey(providerId: String): String = "provider:$providerId:api_key"
}
