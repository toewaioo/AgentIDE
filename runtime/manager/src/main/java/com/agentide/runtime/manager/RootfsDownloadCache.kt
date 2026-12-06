package com.agentide.runtime.manager

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * Keeps a copy of the downloaded rootfs tarball in the phone's
 * public Downloads folder (`Download/AgentIDE/`), so a reinstall
 * does not force a re-download.
 *
 * Background (v0.5.2, Ko's request): uninstalling the app wipes
 * `<filesDir>/runtime/`, including the tarball, so every reinstall
 * re-downloaded it. The public Downloads folder survives
 * uninstalls. The cache is best-effort and always hash-verified:
 * [restore] copies the file back into filesDir and checks its
 * SHA-256 against the distro's pinned hash; a mismatch
 * (or any MediaStore failure) just falls back to a network
 * download. No permission is needed: on API 29+ an app can write
 * to and read its own MediaStore Downloads entries without one,
 * and ownership is by package name, so it survives a reinstall
 * of the same app.
 *
 * The whole object requires API 29+ (MediaStore.Downloads did
 * not exist before it): callers must guard with
 * `Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q` — lint
 * enforces this via [RequiresApi]. The [supported] check inside
 * [save]/[restore] is a second, runtime line of defence.
 */
@RequiresApi(Build.VERSION_CODES.Q)
object RootfsDownloadCache {

    private const val TAG = "RootfsDownloadCache"
    private const val RELATIVE_PATH = "Download/AgentIDE"
    private const val MIME_TYPE = "application/gzip"

    /** The tarball file name, e.g. `ubuntu-base-24.04.5-base-arm64.tar.gz`. */
    fun fileName(distro: LinuxDistro = LinuxDistro.UBUNTU): String =
        distro.rootfsUrl.substringAfterLast('/')

    private fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /**
     * Copies [tarball] into `Download/AgentIDE/`, replacing any
     * previous copy of the SAME distro. Returns true on success. Never throws.
     */
    fun save(context: Context, tarball: File, distro: LinuxDistro = LinuxDistro.UBUNTU): Boolean {
        if (!supported()) return false
        if (!tarball.isFile) return false
        return runCatching {
            val resolver = context.contentResolver
            deleteExisting(context, distro)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName(distro))
                put(MediaStore.Downloads.MIME_TYPE, MIME_TYPE)
                put(MediaStore.Downloads.RELATIVE_PATH, RELATIVE_PATH)
            }
            val uri = resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values,
            ) ?: return false
            resolver.openOutputStream(uri)?.use { output ->
                FileInputStream(tarball).use { input ->
                    input.copyTo(output)
                }
            } ?: run {
                resolver.delete(uri, null, null)
                return false
            }
            Log.i(TAG, "Saved rootfs tarball to Download/AgentIDE/${fileName(distro)}")
            true
        }.onFailure {
            Log.w(TAG, "Could not cache rootfs tarball in Downloads", it)
        }.getOrDefault(false)
    }

    /**
     * Copies the cached tarball from Downloads back into
     * [destination] and verifies its SHA-256. Returns true only
     * when the restored copy is present and its hash matches.
     * Never throws; a false result means "download from the
     * network instead".
     */
    fun restore(context: Context, destination: File, distro: LinuxDistro = LinuxDistro.UBUNTU): Boolean {
        if (!supported()) return false
        return runCatching {
            val resolver = context.contentResolver
            val uri = findExisting(context, distro) ?: return false
            resolver.openInputStream(uri)?.use { input ->
                destination.parentFile?.mkdirs()
                destination.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return false
            val actualSha = sha256Hex(destination)
            if (!actualSha.equals(distro.rootfsSha256, ignoreCase = true)) {
                Log.w(TAG, "Cached tarball hash mismatch, ignoring it.")
                destination.delete()
                return false
            }
            Log.i(TAG, "Restored rootfs tarball from Downloads cache.")
            true
        }.onFailure {
            Log.w(TAG, "Could not restore rootfs tarball from Downloads", it)
            destination.delete()
        }.getOrDefault(false)
    }

    /** Deletes any existing cached copy (same display name). */
    private fun deleteExisting(context: Context, distro: LinuxDistro) {
        findExisting(context, distro)?.let { uri ->
            runCatching { context.contentResolver.delete(uri, null, null) }
        }
    }

    /** The MediaStore Uri of the cached tarball, or null. */
    private fun findExisting(context: Context, distro: LinuxDistro): android.net.Uri? {
        val resolver = context.contentResolver
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ?"
        val args = arrayOf(fileName(distro))
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(0)
                return ContentUris.withAppendedId(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    id,
                )
            }
        }
        return null
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            digestFile(digest, input)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun digestFile(digest: MessageDigest, input: InputStream) {
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
}
