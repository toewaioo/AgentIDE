package com.agentide.core.common.storage

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File

/**
 * Where user projects live (v0.10.0, Ko: "project တွေ files တွေ
 * ကို phone storage ပေါ်သိမ်းလို့ရအောင်လုပ်ပေးပါ").
 *
 * Two locations, one switch:
 * - Internal (default, as before): `<filesDir>/projects` — wiped
 *   with the app on uninstall, invisible to file managers.
 * - Phone storage: `/storage/emulated/0/AgentIDE` — survives an
 *   uninstall and is visible in any file manager. Needs
 *   MANAGE_EXTERNAL_STORAGE ("All files access") on API 30+.
 *
 * The choice is a SharedPreferences flag (synchronous read, so
 * the static path helpers in [WorkspaceRoots] /
 * [RuntimePaths] can resolve it without a repository). The
 * effective location falls back to internal whenever phone
 * storage is off, unmounted, or the access was revoked — so no
 * subsystem ever points at a directory it cannot read, and the
 * runtime bind (`<projects>:/work`) always follows the same
 * single answer.
 *
 * The runtime itself stays in app-private storage: the guest
 * rootfs needs exec-adjacent behaviour external storage does
 * not give. Only projects move.
 */
object ProjectStorage {

    /** Folder name under the primary shared-storage root. */
    const val PHONE_DIR_NAME = "AgentIDE"

    private const val PREFS_NAME = "project_storage"
    private const val KEY_USE_PHONE_STORAGE = "use_phone_storage"
    private const val KEY_PENDING_PHONE_MIGRATION = "pending_phone_migration"

    /**
     * `/storage/emulated/0/AgentIDE` (primary shared storage).
     * The root is a parameter (defaulting to the real one) so the
     * path math is unit-testable without the Android stub.
     */
    fun phoneProjectsDir(externalRoot: File = Environment.getExternalStorageDirectory()): File =
        File(externalRoot, PHONE_DIR_NAME)

    /** `<filesDir>/projects` — the location used before v0.10.0. */
    fun internalProjectsDir(context: Context): File =
        File(context.filesDir, "projects")

    fun usePhoneStorage(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USE_PHONE_STORAGE, false)

    fun setUsePhoneStorage(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_PHONE_STORAGE, enabled).apply()
    }

    /**
     * True when the user tapped "Allow access" and went to the
     * system All-files-access page, but the migration has not run
     * yet. The Settings screen checks this on resume: once the
     * access is granted, the pending migration runs by itself.
     */
    fun pendingPhoneMigration(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PENDING_PHONE_MIGRATION, false)

    fun setPendingPhoneMigration(context: Context, pending: Boolean) {
        prefs(context).edit().putBoolean(KEY_PENDING_PHONE_MIGRATION, pending).apply()
    }

    /**
     * True when the app may actually read and write phone storage
     * right now: the storage is mounted and (API 30+) the user
     * granted All-files access. Below API 30 the legacy
     * WRITE_EXTERNAL_STORAGE permission (maxSdk 29) covers it.
     */
    fun hasPhoneStorageAccess(): Boolean =
        Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED &&
            (Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager())

    /**
     * The projects root every subsystem uses: the phone directory
     * when phone storage is on AND accessible, internal otherwise.
     */
    fun projectsDir(context: Context): File =
        if (usePhoneStorage(context) && hasPhoneStorageAccess()) {
            phoneProjectsDir()
        } else {
            internalProjectsDir(context)
        }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
