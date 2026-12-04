package com.hilex.extensions.mobileuse

import android.content.Context
import com.hilex.core.policy.ForbiddenContentGuard
import com.hilex.extensions.mobileuse.automation.AndroidPackageName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.Normalizer
import java.util.UUID

/** User-facing administration only. Neither enumeration across apps nor deletion is a tool. */
interface MobileUseWorkflowManagement {
    fun list(): List<MobileUseWorkflowEntry>

    fun delete(entry: MobileUseWorkflowEntry): Boolean

    companion object {
        fun open(context: Context): MobileUseWorkflowManagement = MobileUseWorkflowStore.open(context)
    }
}

data class MobileUseWorkflowEntry(
    val packageName: String,
    val goal: String,
    val revision: String,
    val markdown: String,
)

internal class WorkflowRejected(
    val code: String,
    val rejectedSaveInput: Boolean = false,
    cause: Throwable? = null,
) : IllegalArgumentException(code, cause)

internal object MobileWorkflowFormat {
    const val MAX_GOAL = 96
    const val MAX_MARKDOWN = 4096
    private val privateTerms =
        Regex(
            """(?i)\b(password|passcode|pin|otp|credential|token|secret|permission|approval|root|sudo|biometric)\b|""" +
                """密码|验证码|口令|密钥""",
        )
    private val email = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")

    fun validatePackage(pkg: String) = checkInput(AndroidPackageName.isValid(pkg))

    fun goalKey(input: String): String? {
        if (input.codePointCount(0, input.length) > MAX_GOAL || !safeText(input, multiline = false)) return null
        return Normalizer.normalize(input.trim(), Normalizer.Form.NFC).takeIf {
            it.codePointCount(0, it.length) in
                1..MAX_GOAL
        }
    }

    fun validate(workflow: JsonObject) {
        checkInput(workflow.keys == setOf("packageName", "goal", "markdown"))
        validatePackage(workflow.text("packageName"))
        checkInput(goalKey(workflow.text("goal")) != null)
        val body = workflow.text("markdown")
        checkInput(
            body.codePointCount(0, body.length) in 1..MAX_MARKDOWN && body.isNotBlank() &&
                safeText(body, multiline = true),
        )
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

    private fun checkInput(ok: Boolean) {
        if (!ok) throw WorkflowRejected("WORKFLOW_INVALID")
    }
}

internal fun JsonObject.text(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw WorkflowRejected("WORKFLOW_INVALID")

/** One atomically published Markdown document per package and title. Only the host process owns this store. */
internal class MobileUseWorkflowStore(
    private val directory: File,
) : MobileUseWorkflowManagement {
    fun lookup(
        pkg: String,
        goal: String?,
        guard: () -> Unit,
    ): JsonObject =
        synchronized(lock) {
            MobileWorkflowFormat.validatePackage(pkg)
            guard()
            val key = goal?.let(MobileWorkflowFormat::goalKey)
            val hit = key?.let { readIfPresent(pkg, it) }
            val result =
                buildJsonObject {
                    if (hit == null) {
                        put("status", "missing")
                        if (goal != null && key == null) {
                            put("hint", "Look up a matching candidate. If none fits, explore the current UI.")
                        }
                        val goals = files(pkg).map { read(it, pkg).goal }.sorted()
                        put("candidates", JsonArray(goals.map(::JsonPrimitive)))
                    } else {
                        put("status", "found")
                        put(
                            "workflow",
                            buildJsonObject {
                                put("packageName", pkg)
                                put("goal", hit.goal)
                                put("markdown", hit.markdown)
                            },
                        )
                        put("revision", hit.revision)
                    }
                }
            guard()
            result
        }

    fun save(
        workflow: JsonObject,
        expected: String,
        guard: () -> Unit,
    ): String =
        synchronized(lock) {
            try {
                MobileWorkflowFormat.validate(workflow)
            } catch (invalid: WorkflowRejected) {
                throw WorkflowRejected(invalid.code, rejectedSaveInput = true, cause = invalid)
            }
            val goal = requireNotNull(MobileWorkflowFormat.goalKey(workflow.text("goal")))
            val pkg = workflow.text("packageName")
            guard()
            val prior = readIfPresent(pkg, goal)
            if (expected != (prior?.revision ?: "new")) throw WorkflowRejected("WORKFLOW_REVISION_CONFLICT")
            if (prior == null && files(pkg).size >= MAX_PER_PACKAGE) throw WorkflowRejected("WORKFLOW_PACKAGE_FULL")
            val revision = UUID.randomUUID().toString()
            val metadata =
                buildJsonObject {
                    put("version", 1)
                    put("packageName", pkg)
                    put("goal", goal)
                    put("revision", revision)
                }
            replace(route(pkg, goal), "---\n$metadata\n---\n${workflow.text("markdown")}", guard)
            revision
        }

    override fun list(): List<MobileUseWorkflowEntry> =
        synchronized(lock) {
            files(null).map { read(it, null) }.sortedWith(compareBy({ it.packageName }, { it.goal }))
        }

    override fun delete(entry: MobileUseWorkflowEntry): Boolean =
        synchronized(lock) {
            MobileWorkflowFormat.validatePackage(entry.packageName)
            val goal = MobileWorkflowFormat.goalKey(entry.goal) ?: throw WorkflowRejected("WORKFLOW_INVALID")
            if (readIfPresent(entry.packageName, goal)?.revision != entry.revision) return@synchronized false
            Files.delete(route(entry.packageName, goal).toPath())
            true
        }

    private fun route(
        pkg: String,
        goal: String,
    ) = File(directory, "${digest(pkg)}-${digest(goal)}.md")

    private fun checkDirectory() {
        if (Files.isSymbolicLink(directory.parentFile.toPath()) || Files.isSymbolicLink(directory.toPath())) {
            throw IOException("Invalid workflow directory")
        }
    }

    private fun files(pkg: String?): List<File> {
        checkDirectory()
        if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return emptyList()
        val glob = pkg?.let { "${digest(it)}-*.md" } ?: "*.md"
        return Files.newDirectoryStream(directory.toPath(), glob).use { paths -> paths.map { it.toFile() } }
    }

    private fun readIfPresent(
        pkg: String,
        goal: String,
    ): MobileUseWorkflowEntry? {
        checkDirectory()
        val file = route(pkg, goal)
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return null
        return read(file, pkg)
    }

    private fun read(
        file: File,
        pkg: String?,
    ): MobileUseWorkflowEntry {
        val path = file.toPath()
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) !in 1..MAX_FILE_BYTES) {
            throw IOException("Invalid workflow file")
        }
        val text = Files.newInputStream(path, NOFOLLOW_LINKS).bufferedReader().use { it.readText() }
        try {
            val parts = text.split('\n', limit = 4)
            require(parts.size == 4 && parts[0] == "---" && parts[2] == "---")
            val meta = Json.parseToJsonElement(parts[1]).jsonObject
            require(meta["version"] == JsonPrimitive(1))
            val name = meta.text("packageName")
            val goal = meta.text("goal")
            val revision = meta.text("revision")
            require((pkg == null || pkg == name) && route(name, goal) == file)
            require(MobileWorkflowFormat.goalKey(goal) == goal)
            require(UUID.fromString(revision).toString() == revision)
            val workflow = JsonObject(meta - "version" - "revision" + ("markdown" to JsonPrimitive(parts[3])))
            MobileWorkflowFormat.validate(workflow)
            return MobileUseWorkflowEntry(name, goal, revision, parts[3])
        } catch (invalid: IllegalArgumentException) {
            throw IOException("Invalid workflow file", invalid)
        }
    }

    private fun replace(
        file: File,
        document: String,
        guard: () -> Unit,
    ) {
        Files.createDirectories(directory.toPath())
        val temporary = Files.createTempFile(directory.toPath(), "route", ".tmp").toFile()
        try {
            temporary.outputStream().use {
                it.write(document.toByteArray())
                it.fd.sync()
            }
            guard()
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            Files.deleteIfExists(temporary.toPath())
        }
    }

    companion object {
        const val MAX_PER_PACKAGE = 32
        private const val MAX_FILE_BYTES = 32L * 1024
        private val lock = Any()

        fun open(context: Context) = open(context.applicationContext.noBackupFilesDir)

        fun open(noBackupDirectory: File) = MobileUseWorkflowStore(File(noBackupDirectory, "mobile-use/workflows"))
    }
}

private fun digest(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
