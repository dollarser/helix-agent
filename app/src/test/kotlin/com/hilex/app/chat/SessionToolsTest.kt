package com.hilex.app.chat

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.model.isReviewModeAdmitted
import com.hilex.core.storage.content.ContentRef
import com.hilex.core.storage.content.ContentStore
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.dao.SessionHistoryDao
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.entity.MessageReferenceSnapshotEntity
import com.hilex.core.storage.entity.SessionEntity
import com.hilex.core.storage.repository.SessionHistoryRepository
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class SessionToolsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val dao = HistoryDao()
    private val store by lazy { FileContentStore(temporary.root) }

    @Test fun attachedReadToolsEnterTheDefaultModelCatalogWithoutWideningExecutionAuthority() {
        val repository = SessionHistoryRepository(dao, store)
        assertTrue(repository.referenceToolNames("s").isEmpty())
        dao.hasKnowledgeReferences = true
        val names = repository.referenceToolNames("s")
        assertEquals(
            setOf("knowledge_search", "knowledge_read", "session_history", "session_search", "session_read"),
            names,
        )
        assertTrue(ModelToolExposureOrder.defaultNames(names).containsAll(names))
        assertTrue(repository.referenceToolNames("other").isEmpty())
    }

    @Test fun schemasNeverAcceptCallerIdentityAndRenameIsNotAPlanExemption() {
        SessionToolDescriptors.names.forEach { name ->
            val tool = SessionToolDescriptors.descriptor(name)
            assertFalse(
                tool.inputSchema
                    .getValue("additionalProperties")
                    .jsonPrimitive.boolean,
            )
            assertFalse("sessionId" in tool.inputSchema.getValue("properties").jsonObject)
            assertEquals(
                name !in setOf("session_rename", "session_archive", "session_restore"),
                tool.operationClass.isReviewModeAdmitted,
            )
        }
        assertEquals(
            ToolOperationClass.LOCAL_MUTATION,
            SessionToolDescriptors.descriptor("session_rename").operationClass,
        )
    }

    @Test fun historyPagesBackwardsAndIncludesOldSavedTextWithoutSystemOrSupersededRows() {
        repeat(25) { body("m$it", "message $it", it.toLong()) }
        body("system", "secret prompt", 26, role = "SYSTEM")
        body("old", "revised away", 27, supersededBy = "new")
        val page = output(execute("session_history"))
        assertEquals(20, page.getValue("entries").jsonArray.size)
        assertEquals(
            "m24",
            page
                .getValue("entries")
                .jsonArray
                .first()
                .jsonObject
                .text("messageId"),
        )
        assertEquals(5, page.getValue("nextBeforeSequence").jsonPrimitive.int)
        body("newly-appended", "new", 100)
        val older = output(execute("session_history", """{"beforeSequence":5}"""))
        assertEquals(5, older.getValue("entries").jsonArray.size)
        assertFalse(older.getValue("hasMore").jsonPrimitive.boolean)
        assertFalse(page.toString().contains("secret prompt"))
    }

    @Test fun referenceMetadataRemainsReadableWithoutOpeningDeletedSource() {
        body("shared", "see earlier conversation", 1)
        val frozen =
            store.write(
                com.hilex.core.model.input
                    .ConversationReferenceManifest(1, "a".repeat(64), 1, 42)
                    .encode(),
            )
        dao.snapshots +=
            MessageReferenceSnapshotEntity(
                messageId = "shared",
                ordinal = 0,
                sourceSessionId = "foreign",
                sourceSessionTitle = "Source title",
                selectionKind = "HISTORY",
                sourceMessageIdsJson = "[\"foreign-message\"]",
                contentRef = frozen.toStorageString(),
                contentSha256 = frozen.sha256,
                createdAtEpoch = 1,
            )
        body("foreign-message", "PRIVATE live update", 2, session = "foreign")
        val found = output(execute("session_search", """{"query":"messageCount"}"""))
        val entry =
            found
                .getValue("entries")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("foreign", entry.text("sourceSessionId"))
        assertEquals(0, entry.getValue("referenceOrdinal").jsonPrimitive.int)
        dao.rows.removeAll { it.sessionId == "foreign" }
        val read = output(execute("session_read", readArgs("shared", frozen, 0)))
        assertEquals(store.read(frozen), read.text("content"))
        assertTrue(execute("session_read", readArgs("foreign-message", frozen)) is ToolExecutorResult.Failed)
    }

    @Test fun readRejectsOtherSessionAndWrongHashEvenWhenIdsAreKnown() {
        val ref = body("other", "private body", 1, session = "foreign")
        assertTrue(execute("session_read", readArgs("other", ref)) is ToolExecutorResult.Failed)
        body("ours", "public body", 2)
        assertTrue(execute("session_read", readArgs("ours", ref)) is ToolExecutorResult.Failed)
        dao.active = false
        assertTrue(execute("session_status") is ToolExecutorResult.Failed)
    }

    @Test fun unicodeReadPagesAreExactAndOversizedOffsetsFail() {
        val content = "😀中".repeat(1500)
        val ref = body("m", content, 1)
        val firstArgs = """{"messageId":"m"}"""
        val first = output(execute("session_read", firstArgs))
        assertEquals(output(execute("session_read", readArgs("m", ref))), first)
        assertTrue(first.text("readHint").contains("session_read"))
        assertFalse(first.text("readHint").contains("resultRef"))
        assertFalse("paginationScope" in first || "contentKind" in first || "resultRef" in first)
        assertTrue(first.text("citation").endsWith("range=0:2048"))
        val offset = first.getValue("nextOffset").jsonPrimitive.int
        assertEquals(2048, offset)
        assertEquals(ref.sha256, first.text("contentHash"))
        assertTrue(execute("session_read", """{"messageId":"m","offset":$offset}""") is ToolExecutorResult.Failed)
        val wrong = store.write("another version")
        assertTrue(execute("session_read", readArgs("m", wrong, offset = offset)) is ToolExecutorResult.Failed)
        val last = output(execute("session_read", readArgs("m", ref, offset = offset)))
        assertEquals(content, first.text("content") + last.text("content"))
        assertFalse(last.getValue("truncated").jsonPrimitive.boolean)
        assertFalse("readHint" in last)
        assertTrue(execute("session_read", readArgs("m", ref, offset = Int.MAX_VALUE)) is ToolExecutorResult.Failed)
    }

    @Test fun emptySearchPageHasACursorAndCanReachOlderMatches() {
        body("needle", "a Needle older than page", 0)
        repeat(41) { body("recent$it", "other text", it.toLong() + 1) }
        val first = output(execute("session_search", """{"query":"needle"}"""))
        assertTrue(first.getValue("entries").jsonArray.isEmpty())
        assertTrue(first.getValue("hasMore").jsonPrimitive.boolean)
        val next = first.getValue("nextBeforeSequence").jsonPrimitive.int
        val older = output(execute("session_search", """{"query":"needle","beforeSequence":$next}"""))
        assertEquals(
            "needle",
            older
                .getValue("entries")
                .jsonArray
                .single()
                .jsonObject
                .text("messageId"),
        )
    }

    @Test fun missingAndOversizedBodiesAreReportedWithoutReturningUnverifiedContent() {
        val missing = body("missing", "secret needle missing", 1)
        store.delete(missing)
        body("large", "needle" + "x".repeat(SessionHistoryRepository.MAX_CONTENT_BYTES), 2)
        body("good", "needle available", 3)
        val result = output(execute("session_search", """{"query":"needle"}"""))
        assertEquals(2, result.getValue("unavailableContents").jsonPrimitive.int)
        assertEquals(1, result.getValue("entries").jsonArray.size)
        assertFalse(result.toString().contains("secret needle missing"))
    }

    @Test fun cancellationBeforeAndDuringReadNeverPublishesContent() {
        val ref = body("m", "private content", 1)
        var cancelled = true
        val signal =
            object : CancelSignal {
                override fun isCancelled() = cancelled
            }
        assertEquals(ToolExecutorResult.Cancelled, execute("session_history", cancel = signal))
        cancelled = false
        val interrupting =
            object : ContentStore by store {
                override fun readBounded(
                    ref: ContentRef,
                    maxBytes: Int,
                ): String = store.readBounded(ref, maxBytes).also { cancelled = true }
            }
        assertEquals(ToolExecutorResult.Cancelled, execute("session_read", readArgs("m", ref), signal, interrupting))
        cancelled = false
        val search = execute("session_search", """{"query":"private"}""", signal, interrupting)
        assertEquals(ToolExecutorResult.Cancelled, search)
        assertEquals(ToolExecutorResult.TimedOut, execute("session_status", deadline = Instant.EPOCH))
        cancelled = false
        val sourceRef = body("scoped-source", "private scoped content", 1, session = "source")
        val shared = share()
        val interruptingSource =
            object : ContentStore by store {
                override fun readBounded(
                    ref: ContentRef,
                    maxBytes: Int,
                ): String =
                    store.readBounded(ref, maxBytes).also {
                        if (ref == sourceRef) cancelled = true
                    }
            }
        assertEquals(
            ToolExecutorResult.Cancelled,
            execute("session_read", scoped(shared, readArgs("scoped-source", sourceRef)), signal, interruptingSource),
        )
    }

    @Test fun revisionDuringReadCannotReleaseTheOldMessage() {
        val ref = body("m", "private content", 1)
        val revising =
            object : ContentStore by store {
                override fun readBounded(
                    ref: ContentRef,
                    maxBytes: Int,
                ): String =
                    store.readBounded(ref, maxBytes).also {
                        dao.rows[0] = dao.rows[0].copy(supersededBy = "new")
                    }
            }
        assertTrue(execute("session_read", readArgs("m", ref), content = revising) is ToolExecutorResult.Failed)
    }

    @Test fun renameIsConditionalAndOnlyChangesCurrentTitle() {
        val before = dao.session
        val renamed = execute("session_rename", """{"expectedTitle":"Original","title":"New title"}""")
        assertTrue(renamed is ToolExecutorResult.Completed)
        assertEquals(before.copy(title = "New title", searchTitle = "new title"), dao.session)
        val stale = execute("session_rename", """{"expectedTitle":"Original","title":"Overwrite"}""")
        assertTrue(stale is ToolExecutorResult.Failed)
        dao.active = false
        val late = execute("session_rename", """{"expectedTitle":"New title","title":"Late"}""")
        assertTrue(late is ToolExecutorResult.Failed)
        assertEquals("New title", dao.session.title)
    }

    @Test fun notificationFailureDoesNotMisreportCommittedRename() {
        val result =
            execute(
                "session_rename",
                """{"expectedTitle":"Original","title":"Saved"}""",
                onRenamed = { error("observer failed") },
            )
        assertTrue(result is ToolExecutorResult.Completed)
        assertEquals("Saved", dao.session.title)
    }

    private fun share(source: String = "source"): ContentRef {
        dao.sources[source] = dao.session.copy(id = source)
        val manifest = SessionHistoryRepository(dao, store).captureReference(source)
        body("binding", "Question about the selected source", 100)
        val bindingIndex = dao.rows.indexOfFirst { it.id == "binding" }
        dao.rows[bindingIndex] = dao.rows[bindingIndex].copy(turnId = "t")
        val ref = store.write(manifest.encode())
        dao.snapshots +=
            MessageReferenceSnapshotEntity(
                messageId = "binding",
                ordinal = 0,
                sourceSessionId = source,
                sourceSessionTitle = "Selected source",
                selectionKind = "HISTORY",
                sourceMessageIdsJson = "[]",
                contentRef = ref.toStorageString(),
                contentSha256 = ref.sha256,
                createdAtEpoch = 1,
            )
        return ref
    }

    private fun scoped(
        ref: ContentRef,
        args: String = "{}",
    ): String =
        JsonObject(
            Json.parseToJsonElement(args).jsonObject +
                mapOf(
                    "referenceMessageId" to kotlinx.serialization.json.JsonPrimitive("binding"),
                    "referenceHash" to kotlinx.serialization.json.JsonPrimitive(ref.sha256),
                ),
        ).toString()

    @Test fun selectedLongSourceIsMetadataFirstAndReadableAtItsTail() {
        val text = "a".repeat(70_000) + "TAIL_EVIDENCE"
        val bodyRef = body("long", text, 1, session = "source")
        val shared = share()
        val manifest =
            com.hilex.core.model.input.ConversationReferenceManifest
                .parse(store.read(shared))
        val snapshot =
            com.hilex.core.storage.repository.ConversationReferenceSnapshot(
                "source",
                "Selected source",
                com.hilex.core.model.input.ConversationReferenceKind.HISTORY,
                emptyList(),
                store.read(shared),
                shared.sha256,
            )
        val initial =
            requireNotNull(
                com.hilex.app.agent.ContextHistoryContent
                    .materialize("question", listOf(snapshot), "binding"),
            )
        assertFalse(initial.contains("TAIL_EVIDENCE"))
        assertTrue(initial.contains("referenceMessageId=binding"))
        assertEquals(text.length.toLong(), manifest.contentBytes)
        val found = output(execute("session_search", scoped(shared, """{"query":"TAIL_EVIDENCE"}""")))
        assertTrue(found.toString().contains("TAIL_EVIDENCE"))
        val message = """{"messageId":"long"}"""
        val missingHash = """{"referenceMessageId":"binding","messageId":"long"}"""
        assertTrue(execute("session_read", missingHash) is ToolExecutorResult.Failed)
        assertTrue(execute("session_read", scoped(bodyRef, message)) is ToolExecutorResult.Failed)
        val first = output(execute("session_read", scoped(shared, message)))
        assertEquals(2048, first.getValue("nextOffset").jsonPrimitive.int)
        assertFalse(first.text("content").contains("TAIL_EVIDENCE"))
        val tail = output(execute("session_read", scoped(shared, readArgs("long", bodyRef, offset = 70_000))))
        assertEquals("TAIL_EVIDENCE", tail.text("content"))
    }

    @Test fun scopedSearchPagesBeyondRecentMessagesAndNeverIncludesLaterAppends() {
        repeat(45) {
            body(
                "source-$it",
                if (it ==
                    0
                ) {
                    "OLDEST_EVIDENCE"
                } else {
                    "source text $it"
                },
                it.toLong(),
                session = "source",
            )
        }
        val shared = share()
        body("later", "LATER_PRIVATE", 50, session = "source")
        val first = output(execute("session_search", scoped(shared, """{"query":"OLDEST_EVIDENCE"}""")))
        assertEquals(0, first.getValue("entries").jsonArray.size)
        assertTrue(first.getValue("hasMore").jsonPrimitive.boolean)
        val before = first.getValue("nextBeforeSequence").jsonPrimitive.int
        val second =
            output(
                execute(
                    "session_search",
                    scoped(
                        shared,
                        """{"query":"OLDEST_EVIDENCE","beforeSequence":$before}""",
                    ),
                ),
            )
        assertTrue(second.toString().contains("OLDEST_EVIDENCE"))
        val later = output(execute("session_search", scoped(shared, """{"query":"LATER_PRIVATE"}""")))
        assertEquals(0, later.getValue("entries").jsonArray.size)
    }

    @Test fun sourceEditsDeletionAndForgedBindingsFailClosed() {
        body("source-old", "fixed evidence", 1, session = "source")
        val shared = share()
        assertTrue(execute("session_history", scoped(shared)) is ToolExecutorResult.Completed)
        val bindingIndex = dao.rows.indexOfFirst { it.id == "binding" }
        val binding = dao.rows[bindingIndex]
        dao.activeTurn = "follow-up-turn"
        assertTrue(execute("session_history", scoped(shared)) is ToolExecutorResult.Completed)
        assertTrue(
            execute(
                "session_read",
                scoped(
                    shared,
                    readArgs(
                        "source-old",
                        ContentRef.parse(requireNotNull(dao.rows.first { it.id == "source-old" }.contentRef)),
                    ),
                ),
            )
                is ToolExecutorResult.Completed,
        )
        body("foreign-binding", "Other conversation", 1, session = "other-target")
        dao.snapshots += dao.snapshots.single().copy(messageId = "foreign-binding")
        assertTrue(
            execute("session_history", scoped(shared).replace("binding", "foreign-binding"))
                is ToolExecutorResult.Failed,
        )
        dao.rows[bindingIndex] = binding
        val forged = scoped(shared).replace("binding", "source-old")
        assertTrue(execute("session_history", forged) is ToolExecutorResult.Failed)
        assertTrue(
            execute(
                "session_history",
                scoped(shared).replace(shared.sha256, "0".repeat(64)),
            ) is ToolExecutorResult.Failed,
        )
        val index = dao.rows.indexOfFirst { it.id == "source-old" }
        val original = dao.rows[index]
        dao.rows[index] = original.copy(contentRef = store.write("edited evidence").toStorageString())
        assertTrue(execute("session_history", scoped(shared)) is ToolExecutorResult.Failed)
        dao.rows[index] = original
        dao.sources.remove("source")
        assertTrue(execute("session_history", scoped(shared)) is ToolExecutorResult.Failed)
    }

    @Test fun scopedBodiesAreCredentialGuardedAndEmptySourcesCannotBeShared() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { share() }
        val secret = body("private", "key sk-abcdefghijklmnopq", 1, session = "source")
        val shared = share()
        assertTrue(execute("session_read", scoped(shared, readArgs("private", secret))) is ToolExecutorResult.Failed)
        val search = output(execute("session_search", scoped(shared, """{"query":"key"}""")))
        assertEquals(0, search.getValue("entries").jsonArray.size)
        assertEquals(1, search.getValue("unavailableContents").jsonPrimitive.int)
        assertFalse(search.toString().contains("sk-abcdefghijklmnopq"))
    }

    private fun body(
        id: String,
        text: String,
        sequence: Long,
        session: String = "s",
        role: String = "USER",
        supersededBy: String? = null,
    ): ContentRef {
        val ref = store.write(text)
        dao.rows += MessageEntity(id, session, null, role, "TEXT", ref.toStorageString(), sequence, supersededBy)
        return ref
    }

    private fun readArgs(
        id: String,
        ref: ContentRef,
        ordinal: Int? = null,
        offset: Int = 0,
    ): String =
        """{"messageId":"$id","contentHash":"${ref.sha256}","offset":$offset""" +
            ordinal?.let { ",\"referenceOrdinal\":$it" }.orEmpty() + "}"

    private fun execute(
        name: String,
        args: String = "{}",
        cancel: CancelSignal = NoCancellation,
        content: ContentStore = store,
        deadline: Instant = Instant.now().plusSeconds(30),
        onRenamed: () -> Unit = {},
    ): ToolExecutorResult {
        val registry = ToolRegistry()
        SessionTools.register(registry, SessionHistoryRepository(dao, content), dao.accessRepository(), onRenamed)
        return requireNotNull(registry.executor(ToolName(name), ToolVersion(1))).execute(
            ExecutableToolCall(
                "c",
                name,
                "1",
                Json.parseToJsonElement(args).jsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                deadline,
                cancel,
                "s",
                dao.activeTurn,
            ),
        )
    }

    private fun output(result: ToolExecutorResult) = (result as ToolExecutorResult.Completed).output.jsonObject

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    internal class HistoryDao : SessionHistoryDao {
        var session = SessionEntity("s", "Original", "p", "model", 1, null, "scope:workspace:folder")
        var active = true
        var activeTurn = "t"
        var activeCall = "c"
        var allowedTools = SessionToolDescriptors.names.toSet()
        var hasKnowledgeReferences = false

        override fun hasKnowledgeReferences(sessionId: String) = hasKnowledgeReferences && sessionId == "s"

        override fun hasConversationReferences(sessionId: String) =
            snapshots.any { snapshot ->
                rows.any { it.id == snapshot.messageId && it.sessionId == sessionId && it.supersededBy == null }
            }

        val rows = mutableListOf<MessageEntity>()
        val snapshots = mutableListOf<MessageReferenceSnapshotEntity>()

        val sources = mutableMapOf<String, SessionEntity>()

        override fun sourceSession(sessionId: String) = session.takeIf { it.id == sessionId } ?: sources[sessionId]

        override fun caller(
            sessionId: String,
            turnId: String,
            callId: String,
            toolName: String,
        ): SessionEntity? =
            session.takeIf {
                active && sessionId == "s" && turnId == activeTurn && callId == activeCall &&
                    toolName in allowedTools
            }

        override fun page(
            sessionId: String,
            beforeSequence: Long,
            limit: Int,
        ) = rows
            .filter {
                it.sessionId == sessionId && it.sequence < beforeSequence && it.supersededBy == null &&
                    it.kind == "TEXT" && it.role in setOf("USER", "ASSISTANT")
            }.sortedByDescending { it.sequence }
            .take(limit)

        override fun message(
            sessionId: String,
            messageId: String,
        ) = page(sessionId, Long.MAX_VALUE, Int.MAX_VALUE).find { it.id == messageId }

        override fun references(messageId: String) = snapshots.filter { it.messageId == messageId }

        fun accessRepository(): com.hilex.core.storage.repository.SessionAccessRepository {
            val accessDao =
                java.lang.reflect.Proxy.newProxyInstance(
                    com.hilex.core.storage.dao.SessionAccessDao::class.java.classLoader,
                    arrayOf(com.hilex.core.storage.dao.SessionAccessDao::class.java),
                ) { _, method, args ->
                    when (method.name) {
                        "rename" -> {
                            rename(
                                args[0] as String,
                                args[3] as String,
                                args[4] as String,
                                args[5] as String,
                                args[6] as String,
                                args[7] as String,
                            )
                        }

                        "grant" -> {
                            null
                        }

                        "grants", "list" -> {
                            emptyList<Any>()
                        }

                        else -> {
                            error("Unexpected ${method.name}")
                        }
                    }
                } as com.hilex.core.storage.dao.SessionAccessDao
            return com.hilex.core.storage.repository
                .SessionAccessRepository(accessDao, this)
        }

        fun rename(
            sessionId: String,
            turnId: String,
            callId: String,
            expectedTitle: String,
            title: String,
            searchTitle: String,
        ): Int {
            if (caller(sessionId, turnId, callId, "session_rename") == null || session.title != expectedTitle) return 0
            session = session.copy(title = title, searchTitle = searchTitle)
            return 1
        }
    }
}
