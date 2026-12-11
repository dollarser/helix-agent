package com.hilex.app.knowledge

import com.hilex.app.chat.SessionToolsTest
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.input.InputConfiguration
import com.hilex.core.model.input.KnowledgeReference
import com.hilex.core.model.input.KnowledgeReferences
import com.hilex.core.model.input.SessionInputDelivery
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.repository.SessionHistoryRepository
import com.hilex.core.storage.repository.SessionInputRecord
import com.hilex.core.storage.repository.SessionInputState
import com.hilex.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant

/** Durable input/caller DAO and library I/O are fake; production grant and executors are unchanged. */
internal class KnowledgeReferenceFixture(
    root: File,
    initial: String,
    val category: String = "NOTE",
    val initialCompleteness: String = "USER_CONTENT",
    private val sourceIdentity: String? = null,
) {
    val dao =
        SessionToolsTest.HistoryDao().apply {
            allowedTools =
                setOf("knowledge_search", "knowledge_read", "session_history", "session_search", "session_read")
        }
    val documents = mutableMapOf("selected" to initial, "private" to "UNSELECTED_PRIVATE_EVIDENCE")
    var enabled = false
    var title = "Synthetic note"
    var completeness = initialCompleteness
    val reads = mutableListOf<String>()
    val originalLocations = mutableMapOf<KnowledgeOriginalLocation, String>()
    var extraction = kotlinx.serialization.json.JsonArray(emptyList())
    val originalReads = mutableListOf<String>()
    var afterOriginalRead: () -> Unit = {}
    var originalFailure: java.io.IOException? = null
    var afterRead: () -> Unit = {}
    var related: suspend (List<KnowledgeReference>?) -> List<JsonObject> = { emptyList() }
    val reference =
        KnowledgeReference(
            category,
            "selected",
            "Synthetic note",
            sourceIdentity ?: knowledgeHash(initial),
            initial.codePointCount(0, initial.length),
            initialCompleteness,
        )
    var input =
        SessionInputRecord(
            1,
            "input",
            "s",
            1,
            SessionInputDelivery.QUEUE,
            null,
            1,
            "unused",
            0,
            emptyList(),
            InputConfiguration("p", "m", "ACT", "config"),
            SessionInputState.APPENDED,
            "original",
            "owner",
            null,
            null,
            1,
            1,
            knowledgeReferences = listOf(reference),
        )
    val library =
        object : KnowledgeReadTools.Library {
            override fun allowed() = enabled

            override suspend fun related(
                query: String,
                references: List<KnowledgeReference>?,
            ) = related(references)

            override suspend fun original(
                call: ExecutableToolCall,
                id: String,
                location: KnowledgeOriginalLocation,
                revision: String,
                offset: Int,
                limit: Int,
            ): JsonObject? {
                originalReads += id
                afterOriginalRead()
                originalFailure?.let { throw it }
                val body = originalLocations[location] ?: return null
                val sliced =
                    com.hilex.app.documents
                        .pdfTextSlice(sequenceOf(body), offset, limit)
                return buildJsonObject {
                    put(
                        "sourceRevision",
                        sourceIdentity?.takeIf { documents[id] == initial } ?: knowledgeHash(documents.getValue(id)),
                    )
                    put("text", sliced.text)
                    put("offset", offset)
                    put("endOffset", sliced.end)
                    put("truncated", sliced.truncated)
                    put(location.unit, location.number)
                    put("fileIndex", location.file)
                    if (sliced.truncated) put("nextOffset", sliced.end)
                }
            }

            override suspend fun search(query: String) =
                buildJsonObject {
                    put("items", kotlinx.serialization.json.JsonArray(emptyList()))
                }

            override suspend fun read(
                kind: String,
                id: String,
            ): JsonObject? {
                reads += id
                val body = documents[id] ?: return null
                afterRead()
                return buildJsonObject {
                    put("kind", kind)
                    put("id", id)
                    put("title", title)
                    put("category", category)
                    put("completeness", completeness)
                    put("text", body)
                    put("contentHash", knowledgeHash(body))
                    if (category == "SOURCE") {
                        put("extraction", extraction)
                        put("sourceRevision", sourceIdentity?.takeIf { body == initial } ?: knowledgeHash(body))
                    }
                    put("untrustedReference", true)
                    put(
                        "references",
                        kotlinx.serialization.json.JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("excerpt", "UNSELECTED_RELATED_EXCERPT")
                                },
                            ),
                        ),
                    )
                }
            }
        }
    val contentStore = FileContentStore(root)
    val history = SessionHistoryRepository(dao, contentStore)
    var requestId: String? = null
    val backend =
        KnowledgeToolBackend(
            history,
            { id -> input.takeIf { it.inputId == id } },
            library,
            { requestId },
        )

    init {
        val content = KnowledgeReferences.message("Original question", listOf(reference), input.inputId)
        dao.rows +=
            MessageEntity(
                "owner",
                "s",
                "original",
                "USER",
                "TEXT",
                contentStore.write(content).toStorageString(),
                1,
            )
    }

    fun scoped(extra: JsonObject) =
        JsonObject(
            extra +
                mapOf(
                    "referenceInputId" to JsonPrimitive(input.inputId),
                    "referenceHash" to JsonPrimitive(KnowledgeReferences.hash(listOf(reference))),
                ),
        )

    fun args(raw: String) = Json.parseToJsonElement(raw) as JsonObject

    fun execute(
        name: String,
        args: JsonObject,
        turn: String = "t",
        callId: String = "call",
        cancel: CancelSignal = NoCancellation,
        deadline: Instant = Instant.now().plusSeconds(10),
    ): com.hilex.tools.framework.ToolExecutorResult {
        dao.activeTurn = turn
        dao.activeCall = callId
        return KnowledgeReadTools.executor(name == "knowledge_search", backend).execute(
            ExecutableToolCall(callId, name, "1", args, ExecutionTargetType.LOCAL_ANDROID, deadline, cancel, "s", turn),
        )
    }
}
