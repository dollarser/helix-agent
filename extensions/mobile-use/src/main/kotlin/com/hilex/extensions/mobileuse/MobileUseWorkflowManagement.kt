package com.hilex.extensions.mobileuse

import android.content.Context
import com.hilex.core.policy.ForbiddenContentGuard
import com.hilex.extensions.mobileuse.automation.AndroidPackageName
import com.hilex.extensions.skills.SkillDocument
import com.hilex.extensions.skills.SkillLoader
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.text.Normalizer

interface MobileUseWorkflowManagement {
    fun list(): List<MobileUseWorkflowEntry>

    fun delete(entry: MobileUseWorkflowEntry): Boolean

    companion object {
        fun open(context: Context): MobileUseWorkflowManagement = MobileUseWorkflowStore.open(context.noBackupFilesDir)
    }
}

data class MobileUseWorkflowEntry(
    val packageName: String,
    val goal: String,
    val markdown: String,
)

object MobileWorkflowPaths {
    const val PREFIX = "scope:mobile-use:"

    fun document(
        packageName: String,
        title: String,
    ): String? {
        if (!AndroidPackageName.isValid(packageName)) return null
        return MobileWorkflowFormat.goalKey(title)?.takeIf(::validFilename)?.let { "$PREFIX$packageName/$it.md" }
    }

    private fun validFilename(title: String) =
        !title.startsWith('.') && title.none { it in CHARACTER_RESTRICTIONS } && title.toByteArray().size <= 251

    private const val CHARACTER_RESTRICTIONS = "/\\:*?\"<>|[]{}"
}

internal object MobileWorkflowFormat {
    const val MAX_GOAL = 96
    const val MAX_MARKDOWN = 4096
    private val privateTerms =
        Regex(
            """(?i)\b(password|passcode|pin|otp|credential|token|secret|permission|approval|root|sudo|biometric)\b|""" +
                """密码|验证码|口令|密钥""",
        )
    private val email = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")

    fun goalKey(input: String): String? {
        if (input.codePointCount(0, input.length) > MAX_GOAL || !safeText(input, multiline = false)) return null
        return Normalizer.normalize(input.trim(), Normalizer.Form.NFC).takeIf {
            it.codePointCount(0, it.length) in
                1..MAX_GOAL
        }
    }

    fun validBody(body: String): Boolean =
        body.codePointCount(0, body.length) in 1..MAX_MARKDOWN &&
            body.isNotBlank() && safeText(body, multiline = true)

    fun skill(
        name: String,
        markdown: String,
    ): SkillDocument? {
        if (!validBody(markdown)) return null
        val document =
            try {
                SkillLoader().loadReference(markdown, name)
            } catch (_: com.hilex.extensions.skills.InvalidSkillException) {
                null
            }
        return document?.takeIf { it.catalogEntry.name == name }
    }

    private fun safeText(
        text: String,
        multiline: Boolean,
    ): Boolean =
        text.toByteArray().toString(Charsets.UTF_8) == text &&
            text.none {
                (it.isISOControl() && !(multiline && it in "\n\r\t")) ||
                    (!multiline && it in "\u2028\u2029")
            } && ForbiddenContentGuard.reasonFor(text) == null &&
            !privateTerms.containsMatchIn(text) && ('@' !in text || !email.containsMatchIn(text))
}

/** Plain Markdown, partitioned by package; no filesystem path here is a global file-tool root. */
internal class MobileUseWorkflowStore(
    val directory: File,
) : MobileUseWorkflowManagement {
    override fun list(): List<MobileUseWorkflowEntry> {
        val root = directory.toPath()
        if (Files.isSymbolicLink(root.parent) || !Files.isDirectory(root, NOFOLLOW_LINKS)) return emptyList()
        return Files.newDirectoryStream(root).use { packages ->
            packages
                .filter { AndroidPackageName.isValid(it.fileName.toString()) }
                .flatMap { pkg ->
                    val name = pkg.fileName.toString()
                    synchronized(lock(name)) {
                        if (!Files.isDirectory(pkg, NOFOLLOW_LINKS)) return@synchronized emptyList()
                        Files.newDirectoryStream(pkg, "*.md").use { files ->
                            files.mapNotNull { file ->
                                entry(name, file)
                            }
                        }
                    }
                }.sortedWith(compareBy({ it.packageName }, { it.goal }))
        }
    }

    private fun entry(
        name: String,
        file: java.nio.file.Path,
    ): MobileUseWorkflowEntry? {
        val title = file.fileName.toString().removeSuffix(".md")
        val safe =
            MobileWorkflowPaths.document(name, title) == "${MobileWorkflowPaths.PREFIX}$name/$title.md" &&
                Files.isRegularFile(file, NOFOLLOW_LINKS) && Files.size(file) <= 4L * MobileWorkflowFormat.MAX_MARKDOWN
        return if (safe) MobileUseWorkflowEntry(name, title, file.toFile().readText()) else null
    }

    fun skills(): List<SkillDocument> =
        list().mapNotNull { entry ->
            val document = MobileWorkflowFormat.skill(entry.goal, entry.markdown) ?: return@mapNotNull null
            val path = requireNotNull(MobileWorkflowPaths.document(entry.packageName, entry.goal))
            val suffix =
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(path.toByteArray())
                    .take(10)
                    .joinToString("") { "%02x".format(it) }
            document.copy(
                catalogEntry =
                    document.catalogEntry.copy(
                        name = "mobile-workflow-${entry.goal.take(27).trimEnd('-')}-$suffix",
                        description = "$path — ${document.catalogEntry.description}",
                    ),
            )
        }

    override fun delete(entry: MobileUseWorkflowEntry): Boolean =
        synchronized(lock(entry.packageName)) {
            requireNotNull(MobileWorkflowPaths.document(entry.packageName, entry.goal))
            val pkg = directory.resolve(entry.packageName).toPath()
            val file = pkg.resolve("${entry.goal}.md")
            require(
                !Files.isSymbolicLink(directory.toPath()) && !Files.isSymbolicLink(pkg) && !Files.isSymbolicLink(file),
            )
            Files.deleteIfExists(file)
        }

    companion object {
        private val locks = Array(32) { Any() }

        fun lock(pkg: String) = locks[(pkg.hashCode() and Int.MAX_VALUE) % locks.size]

        fun open(noBackup: File) = MobileUseWorkflowStore(noBackup.resolve("mobile-use/markdown"))
    }
}
