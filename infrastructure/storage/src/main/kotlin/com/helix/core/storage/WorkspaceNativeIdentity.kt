package com.helix.core.storage

import android.system.OsConstants
import com.helix.core.workspace.WriteDestinationExists
import java.io.IOException
import java.nio.file.Path

/** Android NIO creationTime may be mtime; query immutable inode generation or fail closed. */
internal object WorkspaceNativeIdentity {
    init {
        System.loadLibrary("workspace_identity")
    }

    fun witness(path: Path): String = read(path.toString())

    external fun renameExclusive(
        source: ByteArray,
        target: ByteArray,
    ): Int

    private external fun read(path: String): String
}

/** Android app domains deny hard links, even between siblings in the app's private directory. */
fun publishNewWorkspaceFile(
    source: Path,
    target: Path,
) {
    // JNI's modified UTF-8 would silently retarget non-BMP names. Pass POSIX UTF-8 C strings.
    fun Path.nativeBytes() = (toAbsolutePath().toString() + '\u0000').toByteArray(Charsets.UTF_8)
    when (val errno = WorkspaceNativeIdentity.renameExclusive(source.nativeBytes(), target.nativeBytes())) {
        0 -> Unit
        OsConstants.EEXIST -> throw WriteDestinationExists()
        else -> throw IOException("Exclusive workspace rename failed (errno $errno)")
    }
}
