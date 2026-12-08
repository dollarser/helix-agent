package com.hilex.app.infrastructure.conversation

import com.hilex.core.storage.HelixStorage
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.conversation.application.ConversationWorkspace
import java.io.IOException

/** Recovery is confined to future session work. Existing request/ToolCall bindings never move. */
internal class RoomConversationWorkspace(
    private val storage: HelixStorage,
    private val validate: (String) -> String,
) : ConversationWorkspace {
    override fun availableDirectory(reference: String?): String? {
        val path = reference?.let { runCatching { FileScopePath.fromModelReference(it) }.getOrNull() }
        if (path == null || storage.workspaces.find(path.scopeId)?.availability != "READY") return null
        return availableWorkspaceDirectory(requireNotNull(reference)) {
            if (storage.workspaces.find(path.scopeId)?.ownership == "MANAGED") {
                val root = storage.workspaces.managedDirectory(path.scopeId)
                val directory =
                    com.hilex.core.workspace.resolveFileScopePath(
                        path,
                        com.hilex.core.workspace
                            .ScopeRootResolver { root },
                    )
                require(
                    java.nio.file.Files
                        .isDirectory(directory),
                ) { "Workspace directory unavailable" }
            }
            validate(it)
        }
    }

    override fun sharedDirectory(sessionId: String): String? {
        val row = storage.sessions.resolve(sessionId)
        val binding = storage.workspaces.binding(sessionId) ?: return null
        val reference = FileScopePath(binding.workspaceId, binding.relativePath).toModelReference()
        return reference.takeIf { row.directoryRef == it }?.let(::availableDirectory)
    }

    override fun recover(
        sessionId: String,
        now: Long,
    ) = storage.withTransaction {
        if (sharedDirectory(sessionId) != null) return@withTransaction
        val row = storage.sessions.resolve(sessionId)
        val directory = storage.workspaces.freshDirectory(sessionId, now)
        storage.sessions.updateDetails(sessionId, row.title, directory)
        record(sessionId, now)
    }

    override fun record(
        sessionId: String,
        now: Long,
    ) = storage.workspaces.setRecoveryTime(sessionId, now)

    override fun hasNotice(sessionId: String): Boolean = storage.workspaces.binding(sessionId)?.recoveredAt != null
}

/** Only resource availability failures permit fallback; cancellation and storage failures propagate. */
@Suppress("SwallowedException", "ReturnCount")
internal fun availableWorkspaceDirectory(
    reference: String,
    validate: (String) -> String,
): String? =
    try {
        validate(reference).takeIf { it == reference }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: com.hilex.core.workspace.ScopeNotAvailable) {
        null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: SecurityException) {
        null
    }
