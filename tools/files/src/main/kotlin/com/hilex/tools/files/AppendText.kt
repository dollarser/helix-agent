package com.hilex.tools.files

import com.hilex.core.model.Hex
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.PreconditionHashMismatch
import com.hilex.core.workspace.ReadWindow
import com.hilex.core.workspace.WorkspaceArtifactStore
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStreamReader
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest

/** Prepare one bounded replacement from the caller's observed version; publish rechecks that same version. */
internal object AppendText {
    class Refused(
        message: String,
    ) : RuntimeException(message)

    fun prepare(
        store: WorkspaceArtifactStore,
        path: FileScopePath,
        previousSize: Long,
        suffix: ByteArray,
        observed: String,
    ): ByteArray {
        if (previousSize !in 0..(ReadWindow.MAX_HASH_BYTES - suffix.size)) {
            throw Refused("Appended file exceeds the 32 MiB version-checked file limit.")
        }
        if (suffix.isEmpty() || suffix.contains(0)) throw Refused("Append requires nonempty UTF-8 text without NUL.")
        val size = previousSize.toInt()
        val merged = ByteArray(size + suffix.size)
        readCurrentBytes(store, path, merged, size)
        verifyObservedVersion(merged, size, observed)
        validateText(merged, size)
        suffix.copyInto(merged, size)
        return merged
    }

    private fun verifyObservedVersion(
        bytes: ByteArray,
        length: Int,
        observed: String,
    ) {
        val digest = MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, length) }
        val actual = Hex.encode(digest.digest())
        if (actual != observed) throw PreconditionHashMismatch(observed, actual)
    }

    private fun readCurrentBytes(
        store: WorkspaceArtifactStore,
        path: FileScopePath,
        merged: ByteArray,
        size: Int,
    ) {
        store.openRead(path).use { input ->
            try {
                DataInputStream(input).readFully(merged, 0, size)
            } catch (_: EOFException) {
                throw Refused("Destination changed during append. Re-read the target before retrying.")
            }
            if (input.read() !=
                -1
            ) {
                throw Refused("Destination changed during append. Re-read the target before retrying.")
            }
        }
    }

    private fun validateText(
        bytes: ByteArray,
        length: Int,
    ) {
        val reader = InputStreamReader(ByteArrayInputStream(bytes, 0, length), Charsets.UTF_8.newDecoder())
        val chars = CharArray(DEFAULT_BUFFER_SIZE)
        try {
            while (true) {
                val count = reader.read(chars)
                if (count < 0) return
                if ((0 until count).any { chars[it] == '\u0000' }) {
                    throw Refused(
                        "Append destination is not UTF-8 text.",
                    )
                }
            }
        } catch (_: CharacterCodingException) {
            throw Refused("Append destination is not UTF-8 text.")
        }
    }
}
