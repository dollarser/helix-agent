package com.helix.app.knowledge

import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.NoCancellation
import com.helix.core.model.TurnState
import com.helix.core.model.input.InputConfiguration
import com.helix.core.model.input.KnowledgeReference
import com.helix.core.model.input.KnowledgeReferences
import com.helix.core.model.input.SessionInputDelivery
import com.helix.core.model.input.SessionInputSpec
import com.helix.core.storage.HelixStorage
import com.helix.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

/** Actual appended USER input and RUNNING caller rows; no model, global grant, or synthetic backend. */
internal class OfficeKnowledgeSelection(
    private val storage: HelixStorage,
    service: KnowledgeService,
    private val reference: KnowledgeReference,
) {
    private val backend = KnowledgeToolBackend(storage.sessionHistory, storage.sessionInputs::get, service.agentAccess)

    init {
        val references = listOf(reference)
        val spec =
            SessionInputSpec(
                "input",
                "session",
                SessionInputDelivery.QUEUE,
                null,
                0,
                "Read selected Office evidence",
                emptyList(),
                InputConfiguration("p", "m", "ACT", "fixture"),
                1,
                knowledgeReferences = references,
            )
        storage.sessions.create("session", "Office capture", null, null, 1)
        storage.sessionInputs.accept(spec)
        val turn = storage.turns.start("turn", "session", 2, spec.inputId)
        val message = KnowledgeReferences.message(spec.text, references, spec.inputId)
        storage.messages.append("message", "session", turn.id, "USER", "TEXT", message)
        check(storage.sessionInputs.markAppended(spec.inputId, spec.revision, turn.id, "message", 2))
        listOf(TurnState.BUILDING_CONTEXT, TurnState.WAITING_MODEL, TurnState.RECEIVING_MODEL, TurnState.RUNNING_TOOL)
            .fold(turn) { current, state -> storage.turns.updateState(current, state, 0, null, null) }
    }

    fun search(query: String) = execute("knowledge_search") { put("query", query) }

    fun read(hint: JsonObject) = execute("knowledge_read") { hint.forEach { (key, value) -> put(key, value) } }

    fun read(
        selector: String,
        id: String = reference.resourceId,
    ) = execute("knowledge_read") {
        put("kind", "source")
        put("id", id)
        put("fileIndex", 0)
        put(selector, 2)
    }

    private fun execute(
        name: String,
        fields: JsonObjectBuilder.() -> Unit,
    ): com.helix.tools.framework.ToolExecutorResult {
        val args: JsonObject =
            buildJsonObject {
                put("referenceInputId", "input")
                put("referenceHash", KnowledgeReferences.hash(listOf(reference)))
                fields()
            }
        val id = UUID.randomUUID().toString()
        storage.toolCalls.append(id, "turn", id, name, "1", args.toString(), "RUNNING")
        return KnowledgeReadTools.executor(name == "knowledge_search", backend).execute(
            ExecutableToolCall(
                id,
                name,
                "1",
                args,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                NoCancellation,
                "session",
                "turn",
            ),
        )
    }
}
