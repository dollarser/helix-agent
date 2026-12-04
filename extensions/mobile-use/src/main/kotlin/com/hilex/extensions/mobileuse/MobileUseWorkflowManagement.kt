package com.hilex.extensions.mobileuse

import android.content.Context
import com.hilex.core.policy.ForbiddenContentGuard
import com.hilex.extensions.mobileuse.automation.AndroidPackageName
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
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
        if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return emptyList()
        require(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS))
        return Files.newDirectoryStream(directory.toPath()).use { packages ->
            packages
                .filter { AndroidPackageName.isValid(it.fileName.toString()) }
                .flatMap { pkg ->
                    val name = pkg.fileName.toString()
                    synchronized(lock(name)) {
                        require(Files.isDirectory(pkg, NOFOLLOW_LINKS))
                        Files.newDirectoryStream(pkg, "*.md").use { files ->
                            files.map { file ->
                                val title = file.fileName.toString().removeSuffix(".md")
                                require(
                                    MobileWorkflowPaths.document(name, title) ==
                                        "${MobileWorkflowPaths.PREFIX}$name/$title.md",
                                )
                                require(
                                    Files.isRegularFile(file, NOFOLLOW_LINKS) &&
                                        Files.size(file) <= 4L * MobileWorkflowFormat.MAX_MARKDOWN,
                                )
                                MobileUseWorkflowEntry(name, title, file.toFile().readText())
                            }
                        }
                    }
                }.sortedWith(compareBy({ it.packageName }, { it.goal }))
        }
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
