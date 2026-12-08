package com.hilex.core.agent

import com.hilex.core.agent.ModelInputEstimate
import com.hilex.core.agent.PromptSnapshot
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ReasoningEffort

/**
 * Unsent context can exceed wire message limits; compaction happens before wire validation.
 *
 * [prompt] is the per-request system-prompt snapshot (research doc section 4.4) — the resolved
 * section list, the exact content and its fingerprint. The agent loop records it on the model
 * call row and in the `prompt.assembled` audit event for every request sent with it; null for
 * requests built without a snapshot (the compaction summary call builds its own request).
 */
data class TurnContextRequest(
    val model: String,
    val messages: List<ModelMessage>,
    val tools: List<ModelToolSchema>,
    val maxOutputTokens: Long,
    val reasoning: ReasoningEffort,
    val prompt: PromptSnapshot? = null,
    /** Transient identity of persisted rows actually selected; never another saved payload. */
    val sourceMessageIds: Set<String> = emptySet(),
    /** HXA-217 / ADR-AGENT-005: ordered sequence of persisted messages in request context. */
    val messageRefs: List<com.hilex.core.model.MessageRefEntry> = emptyList(),
    /** The compaction checkpoint covered boundary if active. */
    val checkpoint: Long? = null,
    /** Immutable default directory captured when this request is assembled. */
    val directory: com.hilex.core.workspace.FileScopePath? = null,
    val workspaceBinding: WorkspaceBindingSnapshot? = null,
    val jobObservationRefs: List<String> = emptyList(),
    val jobObservationMessage: ModelMessage? = null,
    /** The same bounded canonical text used by replay and compaction; transient, never a second journal. */
    val historySnapshot: ContextSourceSnapshot? = null,
    val nativeWebSearch: Boolean = false,
    val responseReview: Boolean = false,
    val reviewDocumentPath: String? = null,
    val reviewListedDocuments: Set<String> = emptySet(),
    /** Saved result references verified for the current session during request assembly. */
    val readableResultRefs: Set<String> = emptySet(),
) {
    fun modelRequest(): ModelRequest =
        ModelRequest(
            model,
            messages,
            tools,
            maxOutputTokens = maxOutputTokens,
            reasoning = reasoning,
            nativeWebSearch = nativeWebSearch,
        )

    fun inputTokens(): Long = ModelInputEstimate.of(messages, tools).total
}

/** Request-frozen projection of a Workspace binding, never another persisted owner. */
data class WorkspaceBindingSnapshot(
    val sessionId: String,
    val workspaceId: String,
    val relativePath: String,
    val revision: Long,
)
