package com.hilex.app.knowledge

import com.hilex.core.model.input.KnowledgeReference
import com.hilex.core.model.input.KnowledgeReferences
import com.hilex.core.storage.repository.SessionHistoryCaller
import com.hilex.core.storage.repository.SessionInputState
import com.hilex.tools.framework.ExecutableToolCall

/** Durable target-conversation grant; model-supplied IDs never create authority. */
internal class KnowledgeToolBackend(
    private val history: com.hilex.core.storage.repository.SessionHistoryRepository,
    private val input: (String) -> com.hilex.core.storage.repository.SessionInputRecord?,
    private val global: KnowledgeReadTools.Library,
    private val turnRequestId: (String) -> String? = { null },
) : KnowledgeReadTools.Backend {
    private fun caller(call: ExecutableToolCall) =
        SessionHistoryCaller(
            requireNotNull(call.sessionId),
            requireNotNull(call.turnId),
            call.toolCallId,
            call.toolName,
        )

    override fun checkCaller(call: ExecutableToolCall) {
        history.caller(caller(call))
        val requestId = turnRequestId(requireNotNull(call.turnId))
        if (com.hilex.feature.conversation.input.KnowledgeDistillation
                .matches(requestId)
        ) {
            require(call.args["referenceInputId"] == kotlinx.serialization.json.JsonPrimitive(requestId)) {
                "KNOWLEDGE_REFERENCE_REQUIRED"
            }
        }
    }

    override fun allowed() = global.allowed()

    override suspend fun search(query: String) = global.search(query)

    override suspend fun related(
        query: String,
        references: List<KnowledgeReference>?,
    ) = global.related(query, references)

    override suspend fun read(
        kind: String,
        id: String,
    ) = global.read(kind, id)

    override suspend fun readDocuments(keys: Set<Pair<String, String>>) = global.readDocuments(keys)

    override suspend fun original(
        call: ExecutableToolCall,
        id: String,
        location: KnowledgeOriginalLocation,
        revision: String,
        offset: Int,
        limit: Int,
    ) = global.original(call, id, location, revision, offset, limit)

    override fun references(
        call: ExecutableToolCall,
        inputId: String,
        hash: String,
    ): List<KnowledgeReference> {
        val identity = caller(call)
        val input = requireNotNull(input(inputId)) { "KNOWLEDGE_NOT_SHARED" }
        require(input.state == SessionInputState.APPENDED && input.sessionId == identity.sessionId) {
            "KNOWLEDGE_NOT_SHARED"
        }
        val message = history.message(identity, requireNotNull(input.messageId))
        require(message.role == "USER" && message.turnId == input.consumedTurnId) { "KNOWLEDGE_NOT_SHARED" }
        require(input.knowledgeReferences.isNotEmpty() && KnowledgeReferences.hash(input.knowledgeReferences) == hash) {
            "KNOWLEDGE_REFERENCE_CHANGED"
        }
        return input.knowledgeReferences
    }
}
