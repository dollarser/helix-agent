package com.helix.app.backup

import android.content.Context
import com.helix.core.storage.HelixStorage
import com.helix.core.storage.backup.RestoreFileTransaction
import com.helix.core.storage.content.DocumentStorage
import com.helix.core.storage.content.MediaStoreDocuments
import com.helix.core.storage.knowledge.PortableKnowledgeRestore
import com.helix.core.workspace.AtomicFileWriter
import com.helix.tools.framework.ExecutionOwnership
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

internal object ProfileReplacement {
    val lock = Any()
    val previewPrefix = "stage-${UUID.randomUUID()}-"

    @Volatile var consumersStarted = false

    @Volatile var restoreAttempted = false

    fun pending(context: Context): Boolean = File(context.noBackupFilesDir, "profile-restore/pending.json").exists()
}

/** Durable pointer and rollback run before databases, account restoration or reminder consumers open. */
@Suppress("TooManyFunctions") // Cohesive boot-time transaction coordinator; not a second restore authority.
internal class ProfileRestoreCoordinator(
    private val context: Context,
    private val publicDocuments: () -> DocumentStorage = { MediaStoreDocuments(context, "library") },
) {
    private val home = File(context.noBackupFilesDir, "profile-restore")
    private val pointer = File(home, "pending.json")
    private val data = requireNotNull(context.filesDir.parentFile)

    fun stageDirectory(): File =
        synchronized(ProfileReplacement.lock) {
            check(Files.isDirectory(home.toPath(), LinkOption.NOFOLLOW_LINKS) || home.mkdirs())
            File(home, ProfileReplacement.previewPrefix + UUID.randomUUID()).apply { check(mkdir()) }
        }

    fun queue(
        prepared: PreparedProfileRestore,
        storage: HelixStorage,
        ownership: ExecutionOwnership,
    ) = synchronized(ProfileReplacement.lock) {
        prepared.beginQueue()
        var publishingPointer = false
        try {
            ownership.withIdleProfile {
                check(!pointer.exists()) { "RESTORE_ALREADY_PENDING" }
                check(storage.turns.listActive().all { it.state == "NEEDS_REVIEW" }) { "RESTORE_TURNS_ACTIVE" }
                require(prepared.directory.canonicalFile.parentFile == home.canonicalFile)
                val previousPreferences = LocalRollbackPreferences.capture(context).toString()
                File(prepared.directory, "previous-preferences.json").writeText(previousPreferences)
                val transaction = transaction(prepared.directory)
                transaction.queue(prepared.roots)
                val metadata =
                    JsonObject(
                        mapOf(
                            "directory" to JsonPrimitive(prepared.directory.name),
                            "phase" to JsonPrimitive("QUEUED"),
                        ),
                    )
                publishingPointer = true
                AtomicFileWriter.writeAtomic(pointer.toPath(), metadata.toString().toByteArray())
            }
        } finally {
            // A persistence exception may follow a committed atomic rename. Keep the stage
            // only when this attempt reached publication under the exclusive replacement lock.
            prepared.endQueue(preserve = publishingPointer && pointer.exists())
        }
    }

    /** Startup-only, before consumers: roll back ordinary failures and rethrow, never report partial success. */
    @Suppress("TooGenericExceptionCaught")
    fun recoverBeforeConsumers() =
        synchronized(ProfileReplacement.lock) {
            require(!Files.isSymbolicLink(home.toPath()))
            val hasPointer = Files.exists(pointer.toPath(), LinkOption.NOFOLLOW_LINKS)
            val plan = if (hasPointer) readPointer() else null
            val directory = plan?.let(::directory)
            cleanupCompleted(directory?.name)
            cleanupAbandonedPreviews(directory?.name)
            if (plan == null || directory == null) return@synchronized
            ProfileReplacement.restoreAttempted = true
            check(!ProfileReplacement.consumersStarted) { "RESTORE_CLOSE_AND_REOPEN" }
            val transaction = transaction(directory)
            val library = RestoreLibraryDocuments(publicDocuments(), File(directory, "public-publications.json"))
            abortInterrupted(plan, directory, transaction, library)
            val stateFile = File(directory, "restore-state.json")
            require(stateFile.length() <= 64L * 1024 * 1024)
            val state = Json.parseToJsonElement(stateFile.readText()) as JsonObject
            val members = archiveMembers(directory)
            val descriptors =
                (state.getValue("files") as kotlinx.serialization.json.JsonArray)
                    .map { it as JsonObject }
                    .filter { it.getValue("group").jsonPrimitive.content == "library" }
            try {
                if (transaction.phase() != "COMMITTED") {
                    val applying = JsonObject(plan + ("phase" to JsonPrimitive("APPLYING")))
                    AtomicFileWriter.writeAtomic(pointer.toPath(), applying.toString().toByteArray())
                    if (descriptors.isNotEmpty()) {
                        runBlocking {
                            PortableKnowledgeRestore.publish(
                                RestoreLibrarySource(descriptors, members),
                                library,
                                state.getValue("libraryIncluded").jsonPrimitive.boolean,
                            )
                        }
                    }
                    val outcome = transaction.recover()
                    check(outcome == RestoreFileTransaction.Outcome.RESTORED) { "RESTORE_REPLACEMENT_FAILED" }
                }
                PortablePreferences.refreshLoaded(
                    context,
                    state.getValue("preferences") as JsonObject,
                    state.getValue("searchNamespace").jsonPrimitive.content,
                )
            } catch (failure: Exception) {
                rollback(directory, transaction, library)
                throw failure
            }
        }

    private fun abortInterrupted(
        plan: JsonObject,
        directory: File,
        transaction: RestoreFileTransaction,
        library: RestoreLibraryDocuments,
    ) {
        if (plan.getValue("phase").jsonPrimitive.content == "ROLLBACK") {
            rollback(directory, transaction, library)
            error("RESTORE_FAILED_ROLLED_BACK")
        }
        if (plan.getValue("phase").jsonPrimitive.content == "APPLYING" && transaction.phase() != "COMMITTED") {
            rollback(directory, transaction, library)
            error("RESTORE_INTERRUPTED_ROLLED_BACK")
        }
    }

    private fun rollback(
        directory: File,
        transaction: RestoreFileTransaction,
        library: RestoreLibraryDocuments,
    ) {
        when (transaction.phase()) {
            "PREPARED" -> transaction.abortPrepared()
            "COMMITTED" -> transaction.requestRollback()
        }
        check(transaction.recover() == RestoreFileTransaction.Outcome.ROLLED_BACK)
        library.rollback()
        restorePreviousPreferences(directory)
        finishStage(directory)
    }

    fun markConsumerFailure() =
        synchronized(ProfileReplacement.lock) {
            if (pointer.exists()) {
                val plan = readPointer()
                val marked = JsonObject(plan + ("phase" to JsonPrimitive("ROLLBACK")))
                AtomicFileWriter.writeAtomic(pointer.toPath(), marked.toString().toByteArray())
            }
        }

    private fun restorePreviousPreferences(directory: File) {
        val content = File(directory, "previous-preferences.json").readText()
        val previous = Json.parseToJsonElement(content) as JsonObject
        LocalRollbackPreferences.restore(context, previous)
    }

    /** Keep rollback roots until all selected consumers have initialized successfully. */
    fun completeAfterConsumers() =
        synchronized(ProfileReplacement.lock) {
            if (!pointer.exists()) return@synchronized
            val directory = directory(readPointer())
            check(transaction(directory).phase() == "COMMITTED")
            finishStage(directory)
        }

    private fun finishStage(directory: File) {
        AtomicFileWriter.writeAtomic(File(home, "cleanup-${directory.name}").toPath(), byteArrayOf())
        check(pointer.delete())
        cleanupCompleted(null)
    }

    private fun cleanupCompleted(active: String?) {
        // Completion marker and pending deletion are separate durable writes. A crash between
        // them must not delete the stage still needed by recovery or rollback.
        home.listFiles().orEmpty().forEach { marker ->
            if (!marker.name.startsWith("cleanup-")) return@forEach
            val name = marker.name.removePrefix("cleanup-")
            if (!STAGE_NAME.matches(name)) return@forEach
            if (name == active) return@forEach
            try {
                safeDeleteBackupTree(File(home, name))
                if (!marker.delete()) throw java.io.IOException("RESTORE_CLEANUP_DEFERRED")
            } catch (_: java.io.IOException) {
                // Replacement has committed; retain a durable cleanup receipt for the next start.
                android.util.Log.w("HelixRestore", "Old restore staging cleanup deferred")
            }
        }
    }

    private fun cleanupAbandonedPreviews(pending: String?) {
        home.listFiles().orEmpty().forEach { stage ->
            if (stage.name == pending || stage.name.startsWith(ProfileReplacement.previewPrefix)) return@forEach
            if (STAGE_NAME.matches(stage.name) && Files.isDirectory(stage.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                try {
                    safeDeleteBackupTree(stage)
                } catch (_: java.io.IOException) {
                    android.util.Log.w("HelixRestore", "Abandoned preview cleanup deferred")
                }
            }
        }
    }

    private fun readPointer(): JsonObject {
        require(Files.isRegularFile(pointer.toPath(), LinkOption.NOFOLLOW_LINKS) && pointer.length() <= 4096)
        val value = Json.parseToJsonElement(pointer.readText()) as JsonObject
        require(value.keys == setOf("directory", "phase"))
        require(value.getValue("phase").jsonPrimitive.content in setOf("QUEUED", "APPLYING", "ROLLBACK"))
        return value
    }

    private fun directory(plan: JsonObject): File {
        val name = plan.getValue("directory").jsonPrimitive.content
        require(STAGE_NAME.matches(name))
        return File(home, name).also { require(Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS)) }
    }

    private fun archiveMembers(directory: File): Map<String, File> {
        require(File(directory, "archive-index.json").length() <= 4L * 1024 * 1024)
        val index = Json.parseToJsonElement(File(directory, "archive-index.json").readText()) as JsonObject
        return index.mapValues { (_, value) ->
            val name = value.jsonPrimitive.content
            require(name.matches(Regex("[0-9]+")))
            File(directory, "archive/$name")
        }
    }

    private fun transaction(directory: File) = RestoreFileTransaction(data, directory, ::permitted)

    private companion object {
        const val UUID_PATTERN = "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"
        val STAGE_NAME = Regex("stage-(?:$UUID_PATTERN-)?$UUID_PATTERN")
    }

    private fun permitted(path: String): Boolean =
        path in
            setOf(
                "files/helix-content",
                "files/memory",
                "files/skills",
                "files/helix-content-plans",
                "files/marketplaces",
                "files/agent-library-history/library",
                "files/native-hosts.txt",
                "files/helix-secrets",
                "files/workspaces/saf-grants.json",
                "files/mcp_oauth_attempts",
                "files/execution-admission",
            ) || AttachmentRestorePath.permitted(path) ||
            path.matches(Regex("files/workspaces/app/restored-[a-f0-9-]{36}")) ||
            path.matches(Regex("files/workspaces/managed/ws-[a-f0-9-]{36}")) ||
            path.matches(Regex("databases/(helix|scheduled-agents|reminders)\\.db(-wal|-shm|-journal)?")) ||
            PortablePreferences.permittedRoot(path)
}
