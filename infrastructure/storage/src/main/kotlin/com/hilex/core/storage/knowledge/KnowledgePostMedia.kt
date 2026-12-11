package com.hilex.core.storage.knowledge

import com.hilex.core.model.input.MAX_KNOWLEDGE_ORIGINAL_BYTES
import com.hilex.core.storage.content.DocumentStorage
import com.hilex.core.storage.content.DocumentVideoAccess
import java.io.InputStream

private val digest = Regex("[a-f0-9]{64}")
private val sourceIdPattern = Regex("[A-Za-z0-9_-]{1,100}")

fun isPostImageSlot(slot: String) = slot.startsWith("post-") && digest.matches(slot.removePrefix("post-"))

enum class PostMediaKind { IMAGE, VIDEO }

data class PostMedia(
    val kind: PostMediaKind,
    val hash: String,
    val index: Int,
    val omittedFromBackup: Boolean = false,
) {
    init {
        require(digest.matches(hash) && index in 0..3)
    }

    internal val slot get() = if (kind == PostMediaKind.IMAGE) "post-$hash" else "video-$hash"
}

fun isPostVideoSlot(slot: String) = slot.startsWith("video-") && digest.matches(slot.removePrefix("video-"))

internal fun verifyPostMediaFiles(
    source: CollectedSource,
    originals: List<DocumentStorage.File>,
) {
    source.postMedia.forEach { media ->
        val matches = originals.filter { it.name.substringBefore('.') == media.slot }
        if (media.omittedFromBackup) {
            require(matches.isEmpty()) { "KNOWLEDGE_SOURCE_CHANGED" }
            return@forEach
        }
        val file = requireNotNull(matches.singleOrNull()) { "KNOWLEDGE_SOURCE_CHANGED" }
        require(file.hash == media.hash && file.bytes.size in 1..MAX_KNOWLEDGE_ORIGINAL_BYTES) {
            "KNOWLEDGE_SOURCE_CHANGED"
        }
    }
}

private fun imageDirectory(sourceId: String): String {
    require(sourceIdPattern.matches(sourceId))
    return "originals/$sourceId"
}

private fun DocumentStorage.postImage(
    directory: String,
    hash: String,
): DocumentStorage.File? {
    require(digest.matches(hash))
    val matches = entries(directory).filter { it.name.substringBefore('.') == "post-$hash" }
    check(matches.size <= 1) { "KNOWLEDGE_SOURCE_CHANGED" }
    return matches.singleOrNull()?.let { entry ->
        read(entry.reference, MAX_KNOWLEDGE_ORIGINAL_BYTES).also {
            check(it.hash == hash && it.name == entry.name) { "KNOWLEDGE_SOURCE_CHANGED" }
        }
    }
}

fun DocumentStorage.storePostImage(
    sourceId: String,
    bytes: ByteArray,
): String {
    require(bytes.size in 1..MAX_KNOWLEDGE_ORIGINAL_BYTES)
    val directory = imageDirectory(sourceId)
    val hash = DocumentStorage.hash(bytes)
    if (postImage(directory, hash) != null) return hash
    val file = save(directory, "post-$hash.bin", bytes, mimeType = "application/octet-stream")
    check(file.hash == hash && file.name.substringBefore('.') == "post-$hash") { "KNOWLEDGE_SOURCE_CHANGED" }
    return hash
}

fun DocumentStorage.readPostImage(
    source: CollectedSource,
    index: Int,
): ByteArray =
    checkNotNull(
        postImage(
            imageDirectory(source.id),
            source.postMedia[index].also { require(it.kind == PostMediaKind.IMAGE && !it.omittedFromBackup) }.hash,
        ),
    ) { "KNOWLEDGE_POST_IMAGE_MISSING" }.bytes

fun DocumentStorage.storePostVideo(
    sourceId: String,
    input: InputStream,
): String = (this as DocumentVideoAccess).saveVideo(imageDirectory(sourceId), input)

fun DocumentStorage.postVideoUri(
    source: CollectedSource,
    index: Int,
): String {
    val media = source.postMedia[index]
    require(media.kind == PostMediaKind.VIDEO && !media.omittedFromBackup)
    return (this as DocumentVideoAccess).verifiedVideoUri(imageDirectory(source.id), media.hash)
}

fun DocumentStorage.deleteSourceOriginals(sourceId: String) {
    val directory = imageDirectory(sourceId)
    entries(directory).forEach { entry ->
        val slot = entry.name.substringBefore('.')
        if (isPostVideoSlot(slot)) {
            (this as DocumentVideoAccess).deleteVideo(directory, slot.removePrefix("video-"))
        } else {
            val file = read(entry.reference, MAX_KNOWLEDGE_ORIGINAL_BYTES)
            check(file.name == entry.name && (!isPostImageSlot(slot) || slot == "post-${file.hash}")) {
                "KNOWLEDGE_SOURCE_CHANGED"
            }
            delete(file)
        }
    }
}
