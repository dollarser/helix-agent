package com.hilex.app.skills

import com.hilex.extensions.skills.SkillImportPreview
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

internal data class PreparedSkill(
    val previewId: String,
    val preview: SkillImportPreview,
)

/** Private, bounded review copies. A missing (including evicted) review requires a fresh preview. */
internal class SkillInstallReviews(
    private val root: Path,
) {
    @Synchronized
    fun prepare(
        path: String,
        sessionId: String?,
        captured: Path,
        preview: SkillImportPreview,
    ): PreparedSkill {
        Files.createDirectories(root)
        val copies = root.toFile().listFiles() ?: error("SKILL_REVIEW_CACHE_UNAVAILABLE")
        copies.sortedBy { it.lastModified() }.take((copies.size - MAX_COPIES + 1).coerceAtLeast(0)).forEach {
            check(it.deleteRecursively()) { "SKILL_REVIEW_CACHE_UNAVAILABLE" }
        }
        val id = UUID.randomUUID().toString()
        val directory = Files.createDirectory(root.resolve(id))
        var published = false
        try {
            Files.move(captured, directory.resolve("source"))
            Files.write(directory.resolve("binding"), binding(path, sessionId))
            published = true
            return PreparedSkill(id, preview)
        } finally {
            if (!published) directory.toFile().deleteRecursively()
        }
    }

    @Synchronized
    fun verify(
        path: String,
        sessionId: String?,
        id: String,
        captured: Path,
    ) {
        require(UUID.fromString(id).toString() == id) { "SKILL_REVIEW_REQUIRED" }
        val directory = root.resolve(id)
        require(
            Files.isRegularFile(directory.resolve("binding")) &&
                Files.readAllBytes(directory.resolve("binding")).contentEquals(binding(path, sessionId)),
        ) { "SKILL_REVIEW_REQUIRED" }
        require(equalSource(directory.resolve("source"), captured)) { "SKILL_CONTENT_CHANGED: preview again" }
    }

    private fun binding(
        path: String,
        sessionId: String?,
    ): ByteArray =
        buildJsonObject {
            put("path", JsonPrimitive(path))
            put("session", JsonPrimitive(sessionId))
        }.toString().toByteArray()

    // Both trees are private bounded copies; neither is traversed in a user-writable namespace.
    private fun equalSource(
        original: Path,
        current: Path,
    ): Boolean =
        when {
            Files.isRegularFile(original) && Files.isRegularFile(current) -> {
                equalFile(original, current)
            }

            Files.isDirectory(original) && Files.isDirectory(current) -> {
                val names = original.toFile().list()?.toSet()
                names != null && names == current.toFile().list()?.toSet() &&
                    names.all { equalSource(original.resolve(it), current.resolve(it)) }
            }

            else -> {
                false
            }
        }

    private fun equalFile(
        original: Path,
        current: Path,
    ): Boolean {
        val size = Files.size(original)
        return size == Files.size(current) &&
            DataInputStream(Files.newInputStream(original)).use { left ->
                DataInputStream(Files.newInputStream(current)).use { right -> equalBytes(left, right, size) }
            }
    }

    private fun equalBytes(
        left: DataInputStream,
        right: DataInputStream,
        total: Long,
    ): Boolean {
        var remaining = total
        val a = ByteArray(DEFAULT_BUFFER_SIZE)
        val b = ByteArray(DEFAULT_BUFFER_SIZE)
        while (remaining > 0) {
            val size = minOf(remaining, a.size.toLong()).toInt()
            left.readFully(a, 0, size)
            right.readFully(b, 0, size)
            if (!a.contentEquals(b)) return false
            remaining -= size
        }
        return true
    }

    private companion object {
        const val MAX_COPIES = 8
    }
}
