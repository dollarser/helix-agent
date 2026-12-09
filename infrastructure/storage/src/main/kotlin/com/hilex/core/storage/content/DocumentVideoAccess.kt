package com.hilex.core.storage.content

import com.hilex.core.model.input.MAX_KNOWLEDGE_VIDEO_BYTES
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Content-addressed, source-scoped originals. No URI from a source document is trusted. */
interface DocumentVideoAccess {
    fun saveVideo(
        directory: String,
        input: InputStream,
    ): String

    fun verifiedVideoUri(
        directory: String,
        hash: String,
    ): String

    fun deleteVideo(
        directory: String,
        hash: String,
    )
}

/** The actual stream length, not a remote header or provider's SIZE column, enforces the bound. */
internal fun InputStream.copyVideo(
    output: OutputStream? = null,
    limit: Int = MAX_KNOWLEDGE_VIDEO_BYTES,
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var size = 0
    while (true) {
        val count = read(buffer, 0, minOf(buffer.size, limit - size + 1))
        if (count < 0) break
        require(count > 0 && count <= limit - size) { "KNOWLEDGE_VIDEO_SIZE_LIMIT" }
        output?.write(buffer, 0, count)
        digest.update(buffer, 0, count)
        size += count
    }
    require(size > 0) { "KNOWLEDGE_VIDEO_EMPTY" }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
