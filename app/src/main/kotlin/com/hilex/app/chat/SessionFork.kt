package com.hilex.app.chat

import com.hilex.app.agent.ContextCompaction
import com.hilex.app.infrastructure.agent.recoveryInspectionPromptIds
import com.hilex.app.infrastructure.conversation.RoomConversationWorkspace
import com.hilex.core.agent.RecoveryInspectionIdentity
import com.hilex.core.model.AttachmentPurpose
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.repository.MessageAttachmentRepository
import com.hilex.feature.conversation.application.ForkPrefixException
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** Runs in one Room transaction. No tool dispatch, Provider call, Goal or approval is copied. */
internal class SessionFork(
    private val storage: HelixStorage,
    private val validateDirectory: (String) -> String = { it },
) {
    fun create(
        sourceSessionId: String,
        messageId: String,
        newSessionId: String,
        title: String,
        now: Long,
        checkActive: () -> Unit = {},
    ) {
        storage.withTransaction {
            checkActive()
            val plan = SessionForkPlan.prepare(storage, sourceSessionId, messageId, checkActive)
            createSharedSession(sourceSessionId, newSessionId, title, now)
            copyConnectors(sourceSessionId, newSessionId)
            val identities = plan.rows.associate { it.id to UUID.randomUUID().toString() }
            val sequences = mutableMapOf<Long, Long>()
            val artifacts = mutableMapOf<String, String>()
            val recoveryPrompts = storage.recoveryInspectionPromptIds(plan.rows)
            for (row in plan.rows) {
                checkActive()
                if (row.kind == ContextCompaction.KIND) {
                    if (row.id == plan.checkpointId) copyCheckpoint(plan, newSessionId, identities, sequences)
                    continue
                }
                // Copy questions as inert history, never as new answer requests in the branch.
                val history =
                    if (row.id in recoveryPrompts) {
                        row.copy(kind = RecoveryInspectionIdentity.PROMPT_KIND)
                    } else {
                        inertHistory(row)
                    }
                val copied = storage.messages.copyHistory(history, identities.getValue(row.id), newSessionId)
                sequences[row.sequence] = copied.sequence
                copyAttachments(row.id, copied.id, newSessionId, artifacts)
            }
            MessageEditHistory.copyToBranch(storage, sourceSessionId, newSessionId, sequences)
            storage.messages.append(
                UUID.randomUUID().toString(),
                newSessionId,
                null,
                "SYSTEM",
                SessionForkPlan.KIND,
                origin(sourceSessionId, messageId, plan, identities),
            )
            storage.auditEvents.append(
                UUID.randomUUID().toString(),
                newSessionId,
                "session.fork",
                "user",
                buildJsonObject {
                    put("sourceSessionId", sourceSessionId)
                    put("boundaryMessageId", plan.boundaryId)
                }.toString(),
                now,
            )
            checkActive()
        }
    }

    private fun copyAttachments(
        sourceMessageId: String,
        copiedMessageId: String,
        newSessionId: String,
        artifacts: MutableMap<String, String>,
    ) {
        storage.messageAttachments.bind(
            copiedMessageId,
            storage.messageAttachments.listByMessage(sourceMessageId).map {
                val artifact =
                    artifacts.getOrPut(it.artifactId) {
                        storage.artifacts
                            .copyReference(
                                it.artifactId,
                                UUID.randomUUID().toString(),
                                newSessionId,
                            ).id
                    }
                MessageAttachmentRepository.Binding(
                    artifact,
                    AttachmentPurpose.forCopiedHistory(it.purpose),
                    it.boundSha256,
                )
            },
        )
    }

    private fun inertHistory(row: com.hilex.core.storage.entity.MessageEntity) =
        row.copy(
            kind = UserQuestionService.forkKind(row.kind),
            contentRef =
                if (storage.sessionInputs.forMessage(row.id)?.delegation != null) {
                    storage.contentStore
                        .write(
                            requireNotNull(
                                com.hilex.app.agent.ContextHistoryContent
                                    .read(storage, row),
                            ),
                        ).toStorageString()
                } else {
                    row.contentRef
                },
        )

    private fun createSharedSession(
        sourceSessionId: String,
        newSessionId: String,
        title: String,
        now: Long,
    ) {
        val source = storage.sessions.resolve(sourceSessionId)
        val recovery = RoomConversationWorkspace(storage, validateDirectory)
        val directory = recovery.sharedDirectory(sourceSessionId)
        storage.sessions.create(newSessionId, title, source.providerId, source.modelId, now, directoryRef = directory)
        storage.projects.forSession(sourceSessionId)?.takeIf { it.archivedAt == null }?.let {
            storage.projects.assign(newSessionId, it.id)
        }
        if (directory == null) recovery.record(newSessionId, now)
    }

    private fun copyConnectors(
        sourceSessionId: String,
        newSessionId: String,
    ) {
        storage.connectors.clearSession(newSessionId)
        storage.connectors.selected(sourceSessionId).forEach { connectorId ->
            storage.connectors.select(
                com.hilex.core.storage.entity
                    .SessionConnectorEntity(newSessionId, connectorId),
            )
        }
    }

    private fun origin(
        sourceSessionId: String,
        messageId: String,
        plan: SessionForkPlan,
        identities: Map<String, String>,
    ): String =
        buildJsonObject {
            put("sourceSessionId", sourceSessionId)
            put("requestedMessageId", messageId)
            put("boundaryMessageId", plan.boundaryId)
            put("sourceCheckpointId", plan.checkpointId)
            put(
                "messages",
                buildJsonArray {
                    plan.rows.filter { it.kind != ContextCompaction.KIND }.forEach {
                        add(
                            buildJsonObject {
                                put("sourceId", it.id)
                                put("messageId", identities.getValue(it.id))
                            },
                        )
                    }
                },
            )
        }.toString()

    private fun copyCheckpoint(
        plan: SessionForkPlan,
        sessionId: String,
        identities: Map<String, String>,
        sequences: Map<Long, Long>,
    ) {
        val checkpoint = plan.checkpoint ?: return
        val through =
            sequences.filterKeys { it <= checkpoint.coveredThrough }.values.maxOrNull() ?: throw ForkPrefixException()
        val content =
            buildJsonObject {
                put("coveredThrough", through)
                put("summary", checkpoint.summary)
                put(
                    "preservedMessageIds",
                    buildJsonArray {
                        checkpoint.preservedMessageIds.forEach {
                            add(
                                kotlinx.serialization.json.JsonPrimitive(
                                    identities[it] ?: throw ForkPrefixException(),
                                ),
                            )
                        }
                    },
                )
            }.toString()
        storage.messages.append(
            identities.getValue(requireNotNull(plan.checkpointId)),
            sessionId,
            null,
            "ASSISTANT",
            ContextCompaction.KIND,
            content,
        )
    }
}
