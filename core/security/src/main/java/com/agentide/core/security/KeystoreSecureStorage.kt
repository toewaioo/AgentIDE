package com.agentide.core.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Keystore-backed [SecureStorage] (Phase 13, implemented early because
 * the OpenCode client and OpenCode manager need it to compile).
 *
 * - MasterKey with AES256-GCM; values encrypted with AES256-GCM,
 *   keys with AES256-SIV (EncryptedSharedPreferences defaults).
 * - All I/O on Dispatchers.IO. No secret is ever logged.
 * - If the Keystore is unavailable (e.g. device lock state), every
 *   call throws — callers must treat that as "credentials unavailable",
 *   never fall back to cleartext storage.
 */
class KeystoreSecureStorage(context: Context) : SecureStorage {

    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context.applicationContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context.applicationContext,
            "agentide_secrets",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override suspend fun put(key: String, value: String) = withContext(Dispatchers.IO) {
        prefs.edit().putString(key, value).apply()
    }

    override suspend fun get(key: String): String? = withContext(Dispatchers.IO) {
        prefs.getString(key, null)
    }

    override suspend fun remove(key: String) = withContext(Dispatchers.IO) {
        prefs.edit().remove(key).apply()
    }

    override suspend fun contains(key: String): Boolean = withContext(Dispatchers.IO) {
        prefs.contains(key)
    }
}
