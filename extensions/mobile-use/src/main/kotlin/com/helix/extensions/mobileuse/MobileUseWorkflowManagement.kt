package com.helix.extensions.mobileuse

import android.content.Context
import com.helix.core.policy.ForbiddenContentGuard
import com.helix.extensions.mobileuse.automation.AndroidPackageName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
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
    val workflow: JsonObject,
)

internal class WorkflowRejected(
    val code: String,
    val rejectedSaveInput: Boolean = false,
    cause: Throwable? = null,
) : IllegalArgumentException(code, cause)

internal object MobileWorkflowFormat {
    const val MAX_GOAL_KEY = 28
    const val MAX_ROLE_KEY = 32
    const val MAX_TERM_INPUT = 64
    private const val GOAL_GUIDANCE = "Use generic English words with spaces or hyphens (28 characters normalized)."
    private val goalInput = Regex("[A-Za-z \\t-]+")
    private val wordSpace = Regex("[ \\t]+")
    private val term = Regex("[a-z]+(?:-[a-z]+)*")
    private val sensitive =
        Regex("\\b(password|passcode|pin|otp|credential|token|secret|permission|approval|root|sudo|biometric)\\b")
    private val version = Regex("unknown|[0-9]{1,19}")
    private val arg = Regex("arg[1-8]")
    private val fields = setOf("packageName", "goal", "versionCode", "steps", "verify")

    fun validatePackage(pkg: String) = checkInput(AndroidPackageName.isValid(pkg))

    fun goalKey(input: String): String? = semanticKey(input, MAX_GOAL_KEY)

    private fun semanticKey(
        input: String,
        maximum: Int,
    ): String? {
        if (input.length > MAX_TERM_INPUT || !goalInput.matches(input) ||
            ForbiddenContentGuard.reasonFor(input) != null
        ) {
            return null
        }
        val key = input.trim(' ', '\t').lowercase().replace(wordSpace, "-")
        return key.takeIf {
            it.length <= maximum && term.matches(it) && !sensitive.containsMatchIn(it) &&
                ForbiddenContentGuard.reasonFor(it) == null
        }
    }

    fun requireGoalKey(input: String): String =
        goalKey(input) ?: throw WorkflowRejected("WORKFLOW_INVALID_GOAL. $GOAL_GUIDANCE")

    fun canonicalForSave(workflow: JsonObject): JsonObject {
        val goal = requireGoalKey(workflow.text("goal"))
        val steps = workflow["steps"] as? JsonArray ?: throw WorkflowRejected("WORKFLOW_INVALID")
        checkInput(steps.size in 1..16)
        val parts = steps.mapIndexed { index, step -> canonicalRole(step as? JsonObject, "steps[$index]") }
        return JsonObject(
            workflow +
                mapOf(
                    "goal" to JsonPrimitive(goal),
                    "steps" to JsonArray(parts),
                    "verify" to canonicalRole(workflow["verify"] as? JsonObject, "verify"),
                ),
        ).also(::validate)
    }

    private fun canonicalRole(
        part: JsonObject?,
        path: String,
    ): JsonObject {
        val value = part?.get("role") as? JsonPrimitive
        val role = value?.takeIf { it.isString }?.content?.let { semanticKey(it, MAX_ROLE_KEY) }
        if (part == null || role == null) {
            throw WorkflowRejected(
                "WORKFLOW_INVALID_ROLE: $path.role: use generic English words with spaces or " +
                    "hyphens (max 64 input, 32 normalized); omit sensitive terms.",
            )
        }
        return JsonObject(part + ("role" to JsonPrimitive(role)))
    }

    fun validate(workflow: JsonObject) {
        checkInput(workflow.keys == fields)
        validatePackage(workflow.text("packageName"))
        checkTerm(workflow.text("goal"), MAX_GOAL_KEY)
        checkInput(version.matches(workflow.text("versionCode")))
        val steps = workflow["steps"] as? JsonArray ?: throw WorkflowRejected("WORKFLOW_INVALID")
        checkInput(steps.size in 1..16)
        steps.forEach { validatePart(it as? JsonObject, "action") }
        validatePart(workflow["verify"] as? JsonObject, "predicate")
        checkInput(ForbiddenContentGuard.reasonFor(workflow.toString()) == null)
    }

    private fun validatePart(
        part: JsonObject?,
        verb: String,
    ) {
        if (part == null) throw WorkflowRejected("WORKFLOW_INVALID")
        checkInput(part.keys.all { it in setOf(verb, "role", "arg") })
        checkTerm(part.text(verb), 32)
        checkTerm(part.text("role"), 32)
        if ("arg" in part) checkInput(arg.matches(part.text("arg")))
    }

    private fun checkTerm(
        value: String,
        max: Int,
    ) = checkInput(value.length <= max && term.matches(value) && !sensitive.containsMatchIn(value))

    private fun checkInput(ok: Boolean) {
        if (!ok) throw WorkflowRejected("WORKFLOW_INVALID")
    }
}

internal fun JsonObject.text(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw WorkflowRejected("WORKFLOW_INVALID")

/** Per-app snapshots under noBackupFilesDir. Only the host process owns this store. */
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
            val entries = read(packageFile(pkg), pkg)
            val key = goal?.let(MobileWorkflowFormat::goalKey)
            val hit = entries.singleOrNull { it.goal == key }
            guard()
            buildJsonObject {
                if (hit == null) {
                    put("status", "missing")
                    if (goal != null && key == null) {
                        put("hint", "Look up a matching candidate. If none fits, explore the current UI.")
                    }
                    put("candidates", JsonArray(entries.map { it.goal }.sorted().map(::JsonPrimitive)))
                } else {
                    put("status", "found")
                    put("workflow", hit.workflow)
                    put("revision", hit.revision)
                }
            }
        }

    fun save(
        workflow: JsonObject,
        expected: String,
        guard: () -> Unit,
    ): String =
        synchronized(lock) {
            val normalized =
                try {
                    MobileWorkflowFormat.canonicalForSave(workflow)
                } catch (invalid: WorkflowRejected) {
                    throw WorkflowRejected(invalid.code, rejectedSaveInput = true, cause = invalid)
                }
            val goal = normalized.text("goal")
            val pkg = workflow.text("packageName")
            val file = packageFile(pkg)
            guard()
            val entries = read(file, pkg)
            val prior = entries.find { it.goal == goal }
            if (expected != (prior?.revision ?: "new")) throw WorkflowRejected("WORKFLOW_REVISION_CONFLICT")
            if (prior == null && entries.size >= MAX_PER_PACKAGE) throw WorkflowRejected("WORKFLOW_PACKAGE_FULL")
            val revision = UUID.randomUUID().toString()
            replace(
                file,
                entries.filterNot { it.goal == goal } + MobileUseWorkflowEntry(pkg, goal, revision, normalized),
                guard,
            )
            revision
        }

    override fun list(): List<MobileUseWorkflowEntry> =
        synchronized(lock) {
            if (Files.notExists(directory.toPath())) return@synchronized emptyList()
            Files.newDirectoryStream(directory.toPath(), "*.json").use { files ->
                files.flatMap { read(it.toFile(), null) }.sortedWith(compareBy({ it.packageName }, { it.goal }))
            }
        }

    override fun delete(entry: MobileUseWorkflowEntry): Boolean =
        synchronized(lock) {
            MobileWorkflowFormat.validatePackage(entry.packageName)
            val goal = MobileWorkflowFormat.requireGoalKey(entry.goal)
            val file = packageFile(entry.packageName)
            val entries = read(file, entry.packageName)
            val rest = entries.filterNot { it.goal == goal && it.revision == entry.revision }
            if (rest.size == entries.size) return@synchronized false
            if (rest.isEmpty()) Files.delete(file.toPath()) else replace(file, rest) {}
            true
        }

    private fun packageFile(pkg: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(pkg.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(directory, "$hash.json")
    }

    private fun read(
        file: File,
        pkg: String?,
    ): List<MobileUseWorkflowEntry> {
        if (Files.notExists(file.toPath())) return emptyList()
        check(file.length() in 1..MAX_FILE_BYTES)
        val snapshot = Json.parseToJsonElement(file.readText()).jsonObject
        check(snapshot["version"] == JsonPrimitive(1))
        val entries =
            snapshot.getValue("entries").jsonArray.map {
                val row = it.jsonObject
                val workflow = row.getValue("workflow").jsonObject
                MobileWorkflowFormat.validate(workflow)
                val name = workflow.text("packageName")
                check((pkg == null || pkg == name) && packageFile(name) == file)
                val revision = row.text("revision")
                check(UUID.fromString(revision).toString() == revision)
                MobileUseWorkflowEntry(name, workflow.text("goal"), revision, workflow)
            }
        check(entries.size <= MAX_PER_PACKAGE && entries.distinctBy { it.goal }.size == entries.size)
        return entries
    }

    private fun replace(
        file: File,
        entries: List<MobileUseWorkflowEntry>,
        guard: () -> Unit,
    ) {
        val snapshot =
            buildJsonObject {
                put("version", 1)
                put(
                    "entries",
                    JsonArray(
                        entries.map {
                            buildJsonObject {
                                put("revision", it.revision)
                                put("workflow", it.workflow)
                            }
                        },
                    ),
                )
            }
        Files.createDirectories(directory.toPath())
        val temporary = Files.createTempFile(directory.toPath(), "snapshot", ".tmp").toFile()
        try {
            temporary.outputStream().use {
                it.write(snapshot.toString().toByteArray())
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
        private const val MAX_FILE_BYTES = 256L * 1024
        private val lock = Any()

        fun open(context: Context) = open(context.applicationContext.noBackupFilesDir)

        fun open(noBackupDirectory: File) = MobileUseWorkflowStore(File(noBackupDirectory, "mobile-use/workflows"))
    }
}
