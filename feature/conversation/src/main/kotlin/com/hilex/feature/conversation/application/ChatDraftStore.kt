package com.hilex.feature.conversation.application

import com.hilex.core.agent.RunControlConfig
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.input.InputAttachmentLimits
import com.hilex.feature.conversation.presentation.SessionModelSelectionSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Owns the transient draft and its preparation lock. Persistence never performs model work. */
@Suppress("TooManyFunctions")
class ChatDraftStore {
    private val lock = Any()

    @Volatile var current: SessionDraft? = null
        private set

    private val preparation = MutableStateFlow(false)
    val preparing: Boolean get() = preparation.value

    /** Explicit navigation waits for materialization, but never follows a changed source. */
    suspend fun openWhenReady(
        admitted: () -> Boolean,
        open: suspend () -> String?,
    ): String? {
        while (admitted()) {
            preparation.first { !it }
            if (!admitted()) break
            // Another preparation can win between the emission and the atomic open.
            open()?.let { return it }
        }
        return null
    }

    fun open(
        session: DraftSession,
        control: RunControlConfig,
        project: DraftProject? = null,
    ): Boolean =
        synchronized(lock) {
            if (preparing) return@synchronized false
            current = SessionDraft(session, control, project = project)
            true
        }

    fun clear() =
        synchronized(lock) {
            if (!preparing) current = null
        }

    fun beginPreparation(id: String): Boolean =
        synchronized(lock) {
            if (preparing || current?.session?.id != id) return@synchronized false
            preparation.value = true
            true
        }

    fun finishPreparation() = synchronized(lock) { preparation.value = false }

    fun persist(
        openId: String?,
        save: (SessionDraft) -> Unit,
    ): List<DraftAttachment>? =
        synchronized(lock) {
            val draft = current ?: return@synchronized emptyList()
            if (draft.session.id != openId) return@synchronized null
            save(draft)
            current = null
            draft.attachments
        }

    fun rename(
        id: String,
        title: String,
    ) = update(id) {
        it.copy(session = it.session.copy(title = title.trim()))
    }

    fun directory(
        id: String,
        reference: String?,
    ): Boolean =
        synchronized(lock) {
            val draft = current ?: return@synchronized false
            if (preparing || draft.session.id != id) return@synchronized false
            current = draft.copy(session = draft.session.copy(directoryRef = reference))
            true
        }

    fun project(
        id: String,
        project: DraftProject?,
    ): Boolean =
        synchronized(lock) {
            val draft = current ?: return@synchronized false
            if (preparing || draft.session.id != id) return@synchronized false
            current = draft.copy(project = project, session = draft.session.copy(directoryRef = project?.directory))
            true
        }

    fun control(
        id: String,
        value: RunControlConfig,
    ) = update(id) { it.copy(control = value) }

    /** Compare and replace the edited fields under the same lock used by materialization. */
    fun modelAndReasoning(
        expected: SessionDraft,
        providerId: String,
        modelId: String,
        reasoning: ReasoningEffort,
    ): RunControlConfig? =
        synchronized(lock) {
            val draft = current ?: return@synchronized null
            val actual =
                SessionModelSelectionSnapshot(draft.session.providerId, draft.session.modelId, draft.control.reasoning)
            val original =
                SessionModelSelectionSnapshot(
                    expected.session.providerId,
                    expected.session.modelId,
                    expected.control.reasoning,
                )
            if (preparing || draft.session.id != expected.session.id || actual != original) return@synchronized null
            val next = draft.control.copy(reasoning = reasoning)
            current =
                draft.copy(
                    session = draft.session.copy(providerId = providerId, modelId = modelId),
                    control = next,
                )
            next
        }

    fun addAttachment(
        id: String,
        attachment: DraftAttachment,
    ) = update(id) {
        if (it.attachments.size >= InputAttachmentLimits.MAX_ATTACHMENTS_PER_MESSAGE) {
            it
        } else {
            it.copy(attachments = it.attachments + attachment)
        }
    }

    fun removeAttachment(id: String) =
        synchronized(lock) {
            if (!preparing) {
                current =
                    current?.let { draft ->
                        draft.copy(attachments = draft.attachments.filterNot { it.id == id })
                    }
            }
        }

    private fun update(
        id: String,
        transform: (SessionDraft) -> SessionDraft,
    ) = synchronized(lock) {
        val draft = current
        if (!preparing && draft?.session?.id == id) current = transform(draft)
    }
}
