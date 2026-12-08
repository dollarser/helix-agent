package com.hilex.app.files

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import androidx.core.content.PermissionChecker
import com.hilex.core.workspace.ScopeNotAvailable
import java.io.File
import java.nio.file.Path

/** Live Android volume and grant discovery for user actions and policy-governed Agent tools. */
class SharedStorageAccess(
    private val context: Context,
) {
    fun isGranted(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            PermissionChecker.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PermissionChecker.PERMISSION_GRANTED
        }

    fun isWritable(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) return isGranted()
        val writeGranted = PermissionChecker.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        return isGranted() && writeGranted == PermissionChecker.PERMISSION_GRANTED
    }

    /** Grant and mount are separate: a read-only volume stays browsable after a full grant. */
    fun isWritable(scopeId: String): Boolean =
        isWritable() && directories().singleOrNull { it.scopeId == scopeId }?.mountedWritable == true

    fun root(): Path = resolveRoot(SCOPE_ID)

    /** Platform-reported volumes only. The next lookup observes revocation, removal and remount. */
    internal fun directories(): List<SharedStorageDirectory> {
        if (!isGranted()) return emptyList()
        val manager = context.getSystemService(StorageManager::class.java)
        val externalFiles by lazy { context.getExternalFilesDirs(null).filterNotNull() }
        val found =
            manager.storageVolumes.mapNotNull { volume ->
                val mountedWritable = mountedVolumeWritable(volume.state) ?: return@mapNotNull null
                val scope = volume.scopeId() ?: return@mapNotNull null
                val root =
                    when {
                        Build.VERSION.SDK_INT >= 30 -> {
                            volume.directory
                        }

                        volume.isPrimary -> {
                            Environment.getExternalStorageDirectory()
                        }

                        else -> {
                            externalFiles.firstNotNullOfOrNull { directory ->
                                legacyVolumeRoot(directory) { manager.getStorageVolume(it) == volume }
                            }
                        }
                    }?.takeIf { it.isDirectory && manager.getStorageVolume(it) == volume } ?: return@mapNotNull null
                val name =
                    if (volume.isPrimary) {
                        context.getString(com.hilex.app.R.string.files_shared)
                    } else {
                        volume.getDescription(context)
                    }
                SharedStorageDirectory(scope, name, root.toPath(), mountedWritable)
            }
        // Duplicate identities cannot be bound safely, even if both volumes are mounted.
        return found.groupBy { it.scopeId }.values.mapNotNull { it.singleOrNull() }
    }

    private fun StorageVolume.scopeId(): String? {
        if (isPrimary) return SCOPE_ID
        val volumeId = uuid ?: if (Build.VERSION.SDK_INT >= 30) mediaStoreVolumeName else null
        return volumeId?.let(::volumeScope)
    }

    fun resolveRoot(scopeId: String): Path =
        directories().singleOrNull { it.scopeId == scopeId }?.path
            ?: throw ScopeNotAvailable("Storage volume unavailable or permission revoked")

    companion object {
        const val SCOPE_ID = "user-shared-storage"
        private const val VOLUME_PREFIX = "user-shared-volume-"

        internal fun volumeScope(volumeId: String): String {
            val hash =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(volumeId.toByteArray())
            // 128 bits keep the volume scope within FileScopePath's 64-character limit.
            return VOLUME_PREFIX + hash.take(16).joinToString("") { "%02x".format(it) }
        }

        fun isScope(scopeId: String) = scopeId == SCOPE_ID || scopeId.startsWith(VOLUME_PREFIX)
    }
}

internal data class SharedStorageDirectory(
    val scopeId: String,
    val displayName: String,
    val path: Path,
    val mountedWritable: Boolean,
)

internal fun mountedVolumeWritable(state: String): Boolean? =
    when (state) {
        Environment.MEDIA_MOUNTED -> true
        Environment.MEDIA_MOUNTED_READ_ONLY -> false
        else -> null
    }

/** API 29 has no StorageVolume.directory. Ask Android which ancestors belong to this volume;
 * do not assume a mount prefix, package path suffix, UUID-as-path or a DocumentsProvider layout.
 */
internal fun legacyVolumeRoot(
    directory: File,
    belongsToVolume: (File) -> Boolean,
): File? {
    val root =
        generateSequence(directory.takeIf { it.isAbsolute }) { it.parentFile }
            .takeWhile(belongsToVolume)
            .lastOrNull()
    // An unbounded ownership claim must never publish the filesystem root.
    return root?.takeIf { it.parentFile != null }
}
