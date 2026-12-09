package com.hilex.feature.conversation.input

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import com.hilex.core.model.input.InputSkillActivation
import com.hilex.core.model.input.InputSkillActivations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** Current user edits are authoritative; optional cache failures never disable plain-text input. */
@Suppress("TooManyFunctions") // Draft recovery keeps all state transitions behind one serialized owner.
class ConversationDraftBuffer(
    val sessionId: String,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    var value by mutableStateOf(ChatSubmission(sessionId, 0, newId(), ""))
        private set
    var saved by mutableStateOf<ChatSubmission?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var missingAttachments by mutableStateOf<List<String>>(emptyList())
        private set
    var sending by mutableStateOf(false)
    var attachmentsReady by mutableStateOf(false)
    private var edited = false
    private var submitted: ChatSubmission? = null
    private val gate = Mutex()

    val dirty: Boolean
        get() =
            value != saved &&
                (
                    saved != null || value.text.isNotEmpty() || value.attachmentIds.isNotEmpty() ||
                        value.referenceSourceSessionId != null || value.skillActivations.isNotEmpty() ||
                        value.knowledgeReferences.isNotEmpty()
                )
    val editable: Boolean get() = ready
    val skillNameConflict: Boolean get() = InputSkillActivations.hasNameConflict(value.skillActivations)
    val canSubmit: Boolean get() = !sending && attachmentsReady && missingAttachments.isEmpty() && !skillNameConflict
    val acceptedReceiptCandidate: ChatSubmission?
        get() = (submitted ?: saved)?.takeIf { it.revisedMessageId == null }

    /** Freeze exactly what was clicked; submitting does not depend on cache I/O. */
    fun captureSubmission(
        immediate: Boolean,
        activeTurnId: String?,
    ): ChatSubmission {
        val target = activeTurnId.takeIf { immediate }
        delivery(
            if (target == null) {
                com.hilex.core.model.input.SessionInputDelivery.QUEUE
            } else {
                com.hilex.core.model.input.SessionInputDelivery.STEER
            },
            target,
        )
        return captureSubmission()
    }

    fun captureSubmission(): ChatSubmission {
        if (submitted?.clientRequestId == value.clientRequestId) {
            value = value.copy(clientRequestId = newId(), revision = ComposerEditClock.next(value.revision))
        }
        return value
            .copy(
                attachmentIds = value.attachmentIds.toList(),
                skillActivations = value.skillActivations.toList(),
                knowledgeReferences = value.knowledgeReferences.toList(),
            ).also { submitted = it }
    }

    fun selectSkill(activation: InputSkillActivation): Boolean {
        val current = value.skillActivations
        val chosen = current.firstOrNull { it.copy(arguments = activation.arguments) == activation } ?: activation
        val updated = InputSkillActivations.select(current, chosen) { it.name } ?: return false
        skills(updated)
        return true
    }

    fun skills(items: List<InputSkillActivation>) {
        if (sending || value.skillActivations == items) return
        com.hilex.core.model.input.InputSkillActivations
            .encode(items)
        edited = true
        value =
            value.copy(
                skillActivations = items.toList(),
                clientRequestId = newId(),
                revision = ComposerEditClock.next(value.revision),
            )
    }

    fun knowledgeReferences(items: List<com.hilex.core.model.input.KnowledgeReference>) {
        if (sending || value.knowledgeReferences == items) return
        com.hilex.core.model.input.KnowledgeReferenceCodec
            .encode(items)
        edited = true
        value =
            value.copy(
                knowledgeReferences = items.toList(),
                clientRequestId = newId(),
                revision = ComposerEditClock.next(value.revision),
            )
    }

    fun edit(text: String) {
        if (value.text == text) return
        edited = true
        value = value.copy(text = text, clientRequestId = newId(), revision = ComposerEditClock.next(value.revision))
    }

    fun delivery(
        delivery: com.hilex.core.model.input.SessionInputDelivery,
        expectedTurnId: String?,
    ) {
        if (sending) return
        require((delivery == com.hilex.core.model.input.SessionInputDelivery.STEER) == (expectedTurnId != null))
        if (value.delivery == delivery && value.expectedTurnId == expectedTurnId) return
        edited = true
        value =
            value.copy(
                delivery = delivery,
                expectedTurnId = expectedTurnId,
                clientRequestId = newId(),
                revision = ComposerEditClock.next(value.revision),
            )
    }

    fun attachments(ids: List<String>) {
        if (!attachmentsReady || sending) return
        val retained =
            value.attachmentIds.filter { it in ids || it in missingAttachments } +
                ids.filter { it !in value.attachmentIds }
        if (value.attachmentIds == retained) return
        edited = true
        value =
            value.copy(
                attachmentIds = retained,
                clientRequestId = newId(),
                revision = ComposerEditClock.next(value.revision),
            )
    }

    fun reference(
        sourceSessionId: String?,
        kind: com.hilex.core.model.input.ConversationReferenceKind?,
    ) {
        if (sending) return
        require((sourceSessionId == null) == (kind == null))
        if (value.referenceSourceSessionId == sourceSessionId && value.referenceKind == kind) return
        edited = true
        value =
            value.copy(
                referenceSourceSessionId = sourceSessionId,
                referenceKind = kind,
                clientRequestId = newId(),
                revision = ComposerEditClock.next(value.revision),
            )
    }

    /** Reads service-owned attachment state only after any receipt acknowledgement has settled. */
    suspend fun synchronizeAttachments(read: () -> List<String>?) =
        guarded(Unit) {
            gate.withLock { read()?.let(::attachments) }
        }

    fun restoredAttachments(missing: List<String>) {
        missingAttachments = missing.toList()
        attachmentsReady = true
    }

    /** A failed restoration keeps unresolved attachment identities visible; plain text stays editable. */
    fun attachmentRestoreFailed() {
        if (!attachmentsReady) restoredAttachments(value.attachmentIds)
        failed = true
    }

    fun discardMissingAttachments() {
        val remaining = value.attachmentIds - missingAttachments.toSet()
        missingAttachments = emptyList()
        attachments(remaining)
    }

    suspend fun initialize(load: suspend (String) -> ChatSubmission?): Boolean {
        guarded(Unit) {
            gate.withLock {
                val disk = load(sessionId)
                require(disk?.revisedMessageId == null)
                saved = disk
                // Never replace what the user has typed with a restored older snapshot.
                if (!edited && disk != null) value = disk
                if (edited && disk != null && value.revision < disk.revision) {
                    value = value.copy(revision = ComposerEditClock.next(disk.revision))
                }
                failed = false
            }
        }
        // An absent or unreadable cache is not an unusable composer.
        ready = true
        return true
    }

    /** Best-effort write-through. There is no database version conflict to resolve. */
    suspend fun persist(save: suspend (ChatSubmission) -> Boolean): Boolean =
        guarded(false) {
            gate.withLock {
                if (!ready) return@withLock false
                if (!dirty) return@withLock true
                val snapshot = value
                if (!save(snapshot)) {
                    failed = true
                    return@withLock false
                }
                saved = snapshot
                failed = false
                true
            }
        }

    suspend fun accepted(
        receipt: ChatSubmissionReceipt,
        acknowledge: suspend (ChatSubmissionReceipt) -> Boolean,
        load: suspend (String) -> ChatSubmission?,
    ) = withContext(NonCancellable) {
        guarded(Unit) {
            gate.withLock {
                val wasAccepted =
                    receipt.outcome is ChatSubmissionOutcome.Accepted ||
                        receipt.outcome is ChatSubmissionOutcome.Enqueued
                if (receipt.submission.sessionId != sessionId || receipt.submission.revisedMessageId != null ||
                    !wasAccepted
                ) {
                    return@withLock
                }
                val cleared = acknowledge(receipt)
                val disk = if (cleared) null else load(sessionId)
                if (disk == null || disk == saved) saved = disk
                val request = receipt.submission
                if (submitted?.clientRequestId == request.clientRequestId) submitted = null
                if (matchesAcceptedValue(request)) {
                    value = ChatSubmission(sessionId, ComposerEditClock.next(value.revision), newId(), "")
                    edited = false
                    missingAttachments = emptyList()
                }
            }
        }
    }

    suspend fun restore(block: suspend () -> Unit): Boolean =
        guarded(false) {
            block()
            true
        }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun <T> guarded(
        fallback: T,
        block: suspend () -> T,
    ): T =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
            fallback
        }

    private fun matchesAcceptedValue(request: ChatSubmission): Boolean =
        value.clientRequestId == request.clientRequestId &&
            value.text == request.text &&
            value.attachmentIds == request.attachmentIds &&
            value.referenceSourceSessionId == request.referenceSourceSessionId &&
            value.referenceKind == request.referenceKind && value.skillActivations == request.skillActivations &&
            value.knowledgeReferences == request.knowledgeReferences

    companion object {
        /** rememberSaveable inputs do not validate a restored Activity snapshot's session. */
        fun saverFor(sessionId: String) =
            androidx.compose.runtime.saveable.Saver<ConversationDraftBuffer, Any>(
                save = { buffer -> with(Saver) { save(buffer) } },
                restore = { state -> Saver.restore(state)?.takeIf { it.sessionId == sessionId } },
            )

        val Saver =
            listSaver<ConversationDraftBuffer, String>(
                save = { listOf(encode(it.value), encode(it.saved), encode(it.submitted), it.edited.toString()) },
                restore = { fields ->
                    val restored = requireNotNull(decode(fields[0]))
                    ConversationDraftBuffer(restored.sessionId).apply {
                        value = restored
                        saved = decode(fields[1])
                        submitted = decode(fields[2])
                        // A restored, already-persisted value must accept newer library handoffs.
                        // Unsaved restored edits and typing performed after restoration still win.
                        edited = fields[3].toBoolean() && restored != saved
                    }
                },
            )

        private fun encode(value: ChatSubmission?): String =
            if (value == null) {
                ""
            } else {
                Json.encodeToString(
                    listOf(
                        value.sessionId,
                        value.revision.toString(),
                        value.clientRequestId,
                        value.text,
                        Json.encodeToString(value.attachmentIds),
                        value.revisedMessageId.orEmpty(),
                        value.delivery.name,
                        value.expectedTurnId.orEmpty(),
                        value.referenceSourceSessionId.orEmpty(),
                        value.referenceKind?.name.orEmpty(),
                        com.hilex.core.model.input.InputSkillActivations
                            .encode(value.skillActivations),
                        com.hilex.core.model.input.KnowledgeReferenceCodec
                            .encode(value.knowledgeReferences),
                    ),
                )
            }

        private fun decode(encoded: String): ChatSubmission? {
            if (encoded.isEmpty()) return null
            val parts = Json.decodeFromString<List<String>>(encoded)
            return ChatSubmission(
                parts[0],
                parts[1].toLong(),
                parts[2],
                parts[3],
                Json.decodeFromString(parts[4]),
                parts[5].ifEmpty { null },
                com.hilex.core.model.input.SessionInputDelivery
                    .valueOf(parts.getOrNull(6) ?: "QUEUE"),
                parts.getOrNull(7)?.ifEmpty { null },
                parts.getOrNull(8)?.ifEmpty { null },
                parts.getOrNull(9)?.ifEmpty { null }?.let {
                    com.hilex.core.model.input.ConversationReferenceKind
                        .valueOf(it)
                },
                com.hilex.core.model.input.InputSkillActivations
                    .decode(parts.getOrNull(10) ?: "[]"),
                com.hilex.core.model.input.KnowledgeReferenceCodec
                    .decode(parts.getOrNull(11) ?: "[]"),
            )
        }
    }
}
