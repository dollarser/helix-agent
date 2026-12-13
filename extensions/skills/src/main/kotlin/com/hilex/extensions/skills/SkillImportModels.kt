package com.hilex.extensions.skills

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

data class SkillImportLimits(
    val maxFiles: Int = 256,
    val maxArchiveEntries: Int = 1_024,
    val maxSingleFileBytes: Long = 4L * 1024 * 1024,
    val maxTotalBytes: Long = 16L * 1024 * 1024,
    val maxArchiveBytes: Long = 32L * 1024 * 1024,
    val maxCompressionRatio: Long = 100,
    val maxRelativePathLength: Int = 512,
)

enum class SkillFileKind {
    MANIFEST,
    SCRIPT,
    REFERENCE,
    ASSET,
    OTHER,
}

data class SkillFileInfo(
    val relativePath: String,
    val sizeBytes: Long,
    val kind: SkillFileKind,
)

data class SkillImportPreview(
    val name: String,
    val description: String,
    val source: SkillSource,
    val compatibility: String?,
    val declaredAllowedTools: String?,
    val files: List<SkillFileInfo>,
) {
    val scripts: List<SkillFileInfo> get() = files.filter { it.kind == SkillFileKind.SCRIPT }
    val resources: List<SkillFileInfo>
        get() = files.filter { it.kind == SkillFileKind.REFERENCE || it.kind == SkillFileKind.ASSET }
}

class StagedSkillImport internal constructor(
    internal val stagingDirectory: Path,
    internal val skillDirectory: Path,
    val preview: SkillImportPreview,
)

data class SkillSnapshotRef(
    val name: String,
    val directory: Path,
    val source: SkillSource,
    val ownerId: String = "",
)

internal val SKILL_OWNER_ID = Regex("[A-Za-z0-9_-]{1,128}")

/** Resolve a host-published package locator without following links or accepting path components as identities. */
internal fun pluginSkillPackage(
    root: Path,
    ownerId: String,
    publicationId: String,
    create: Boolean,
): Path {
    require(SKILL_OWNER_ID.matches(ownerId)) { "Invalid plugin owner" }
    require(
        java.util.UUID
            .fromString(publicationId)
            .toString() == publicationId,
    ) { "Invalid publication ID" }
    var directory = root.toAbsolutePath().normalize()
    require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
    for (part in listOf(".packages", ownerId, publicationId)) {
        directory = directory.resolve(part)
        if (create) Files.createDirectories(directory)
        require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) { "Unsafe plugin publication directory" }
    }
    return directory
}

class InvalidSkillImportException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

internal const val CURRENT_SKILL = ".current"

/** Only the atomically published pointer is authoritative, never an orphaned work directory. */
internal fun currentSkillDirectory(nameRoot: Path): Path? {
    require(Files.isDirectory(nameRoot, LinkOption.NOFOLLOW_LINKS))
    val pointer = nameRoot.resolve(CURRENT_SKILL)
    if (!Files.exists(pointer, LinkOption.NOFOLLOW_LINKS)) return null
    require(Files.isRegularFile(pointer, LinkOption.NOFOLLOW_LINKS) && Files.size(pointer) == 36L)
    val token =
        Files.newInputStream(pointer, LinkOption.NOFOLLOW_LINKS).use { input ->
            val bytes = ByteArray(36)
            java.io.DataInputStream(input).readFully(bytes)
            require(input.read() == -1)
            bytes.toString(Charsets.US_ASCII)
        }
    require(
        java.util.UUID
            .fromString(token)
            .toString() == token,
    )
    val container = nameRoot.resolve(token)
    require(Files.isDirectory(container, LinkOption.NOFOLLOW_LINKS))
    return container.resolve(nameRoot.fileName).also { require(Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS)) }
}
