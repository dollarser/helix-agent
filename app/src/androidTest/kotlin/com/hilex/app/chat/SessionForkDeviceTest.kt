package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.ContextCompaction
import com.hilex.app.agent.ContextHistory
import com.hilex.app.infrastructure.conversation.RoomConversationWorkspace
import com.hilex.core.agent.ContextSegments
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.repository.MessageAttachmentRepository
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class SessionForkDeviceTest {
    @Test fun prefixIsIndependentAndUsesNewSessionDefaultsWithoutExecutionRows() =
        withStorage { storage, _ ->
            storage.sessionPermissionConfigs.setAppDefault(SessionPermissionMode.APPROVAL_REQUIRED, 1)
            val permissions = SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS)
            storage.sessionPermissionConfigs.setForSession("s", permissions, 1)
            val sourceDirectory = requireNotNull(storage.sessions.resolve("s").directoryRef)
            storage.sessions.updateDetails("s", "Source", sourceDirectory)
            text(storage, "first", "USER", "original question")
            text(storage, "answer", "ASSISTANT", "original answer")
            text(storage, "future", "USER", "future secret")
            val originals = storage.messages.listBySession("s")
            fork(storage, "answer")
            val copied = ContextHistory.load(storage, "fork").rows
            val bodies = copied.map { storage.messages.readContent(it) }
            assertEquals(listOf("original question", "original answer"), bodies)
            assertTrue(copied.all { it.turnId == null && it.id !in originals.map { row -> row.id } })
            assertEquals(originals.take(2).map { it.contentRef }, copied.map { it.contentRef })
            assertEquals(
                SessionPermissionMode.APPROVAL_REQUIRED,
                storage.sessionPermissionConfigs.forSession("fork")?.mode,
            )
            val forkDirectory = requireNotNull(storage.sessions.resolve("fork").directoryRef)
            assertEquals(sourceDirectory, forkDirectory)
            val forkWorkspace = requireNotNull(storage.workspaces.binding("fork"))
            assertEquals("s", storage.workspaces.find(forkWorkspace.workspaceId)?.ownerSessionId)
            assertEquals(1, storage.workspaces.list().size)
            assertEquals(2, storage.workspaces.references(forkWorkspace.workspaceId))
            assertEquals(sourceDirectory, storage.sessions.resolve("s").directoryRef)
            assertTrue(storage.turns.listBySession("fork").isEmpty())
            assertEquals(originals, storage.messages.listBySession("s"))
            val origin = storage.messages.listBySession("fork").single { it.kind == SessionForkPlan.KIND }
            val payload = Json.parseToJsonElement(requireNotNull(storage.messages.readContent(origin))).jsonObject
            assertEquals("s", payload.getValue("sourceSessionId").jsonPrimitive.content)
            assertEquals("answer", payload.getValue("boundaryMessageId").jsonPrimitive.content)
        }

    @Test fun sharedManagedFilesSurviveSourceDeletionAndForkCanChooseItsOwnDirectory() =
        withStorage { storage, _ ->
            val workspace = requireNotNull(storage.workspaces.binding("s")).workspaceId
            val root = storage.workspaces.managedDirectory(workspace).toFile()
            val file = File(root, "shared.txt").apply { writeText("original") }
            text(storage, "branch", "USER", "continue here")
            fork(storage, "branch")
            val forkRoot =
                storage.workspaces.managedDirectory(
                    requireNotNull(storage.workspaces.binding("fork")).workspaceId,
                )
            forkRoot.resolve("shared.txt").toFile().writeText("changed by fork")
            assertEquals("changed by fork", file.readText())
            storage.deleteSessionPermanently("s")
            assertTrue(storage.workspaces.retentionReferences(workspace).retained)
            assertEquals(1, storage.workspaces.retentionReferences(workspace).sessionBindings)
            assertEquals("changed by fork", file.readText())
            storage.sessions.updateDetails("fork", "Branch", null)
            assertTrue(workspace != requireNotNull(storage.workspaces.binding("fork")).workspaceId)
            assertEquals("changed by fork", file.readText())
            val origin = storage.messages.listBySession("fork").single { it.kind == SessionForkPlan.KIND }
            assertTrue(storage.messages.readContent(origin) != null)
            storage.deleteSessionPermanently("fork")
            assertTrue(storage.messages.listBySession("fork").isEmpty())
            assertNull(storage.workspaces.binding("fork"))
        }

    @Test fun externalPathAndSafSubdirectoriesAreSharedWithoutFollowingLaterSwitches() =
        withStorage { storage, _ ->
            text(storage, "branch", "USER", "continue here")
            listOf("PATH", "SAF").forEach { backend ->
                val workspace = storage.workspaces.register(backend, "fixture-$backend", "identity-$backend", 1)
                val directory = "scope:${workspace.id}:project/subdirectory"
                storage.sessions.updateDetails("s", "Source", directory)
                val id = "fork-$backend"
                SessionFork(storage).create("s", "branch", id, "Branch", 2)
                assertEquals(directory, storage.sessions.resolve(id).directoryRef)
                assertEquals("project/subdirectory", storage.workspaces.binding(id)?.relativePath)
                assertEquals(workspace.id, storage.workspaces.binding(id)?.workspaceId)
                storage.sessions.updateDetails("s", "Source", null)
                assertEquals(directory, storage.sessions.resolve(id).directoryRef)
                assertEquals(workspace.id, storage.workspaces.binding(id)?.workspaceId)
            }
            assertEquals(3, storage.workspaces.list().size)
        }

    @Test fun unavailableWorkspaceForksIntoAnEmptyDirectoryAndPreservesTheSource() =
        withStorage { storage, _ ->
            text(storage, "branch", "USER", "continue here")
            val workspace = requireNotNull(storage.workspaces.binding("s")).workspaceId
            storage.workspaces.markUnavailable(workspace)
            fork(storage, "branch")
            val fallback = requireNotNull(storage.workspaces.binding("fork")).workspaceId
            assertTrue(fallback != workspace)
            assertTrue(
                storage.workspaces
                    .managedDirectory(fallback)
                    .toFile()
                    .listFiles()!!
                    .isEmpty(),
            )
            assertEquals(workspace, storage.workspaces.binding("s")?.workspaceId)
            assertEquals(
                SessionPermissionMode.FULL_ACCESS,
                storage.sessionPermissionConfigs.forSession("fork")?.mode,
            )
            assertTrue(RoomConversationWorkspace(storage) { it }.hasNotice("fork"))
            assertEquals(2, storage.workspaces.list().size)
        }

    @Test fun missingSubdirectoryRecoversFutureWorkWithoutMovingSharedFilesOrRequests() =
        withStorage { storage, _ ->
            val original = requireNotNull(storage.workspaces.binding("s")).workspaceId
            val root = storage.workspaces.managedDirectory(original).toFile()
            File(root, "keep.txt").writeText("retained")
            File(root, "gone").mkdir()
            storage.sessions.updateDetails("s", "Source", "scope:$original:gone")
            storage.turns.start("old-turn", "s", 1)
            storage.modelCalls.append("old-request", "old-turn", "fixture", "RUNNING")
            storage.workspaces.recordRequest("old-request", requireNotNull(storage.workspaces.binding("s")))
            File(root, "gone").delete()
            val recovery = RoomConversationWorkspace(storage) { it }
            recovery.recover("s", 2)
            val fresh = requireNotNull(storage.workspaces.binding("s"))
            assertTrue(original != fresh.workspaceId)
            assertTrue(recovery.hasNotice("s"))
            assertEquals("retained", File(root, "keep.txt").readText())
            assertEquals(original, storage.workspaces.requestBinding("old-request")?.workspaceId)
            assertEquals("gone", storage.workspaces.requestBinding("old-request")?.relativePath)
            recovery.recover("s", 3)
            assertEquals(fresh, storage.workspaces.binding("s"))
        }

    @Test fun liveValidationFailureFallsBackButCancellationDoesNotCreateABranch() =
        withStorage { storage, _ ->
            text(storage, "branch", "USER", "continue here")
            assertThrows(CancellationException::class.java) {
                SessionFork(storage) { throw CancellationException("cancelled") }
                    .create("s", "branch", "cancelled", "Branch", 2)
            }
            assertNull(storage.sessions.find("cancelled"))
            SessionFork(storage) { throw SecurityException("grant revoked") }
                .create("s", "branch", "fork", "Branch", 3)
            assertTrue(storage.sessions.resolve("s").directoryRef != storage.sessions.resolve("fork").directoryRef)
            assertTrue(RoomConversationWorkspace(storage) { it }.hasNotice("fork"))
        }

    @Test fun failedEmptyDirectoryAllocationRollsBackTheSessionBinding() =
        withStorage { storage, _ ->
            val before = requireNotNull(storage.workspaces.binding("s"))
            val managed = storage.workspaces.managedDirectory(before.workspaceId).parent
            val retained = managed.resolveSibling("retained-managed")
            java.nio.file.Files
                .move(managed, retained)
            java.nio.file.Files
                .write(managed, byteArrayOf(1))
            try {
                assertThrows(Exception::class.java) { RoomConversationWorkspace(storage) { it }.recover("s", 2) }
                assertEquals(before, storage.workspaces.binding("s"))
                assertEquals("s", storage.workspaces.find(before.workspaceId)?.ownerSessionId)
                assertFalse(RoomConversationWorkspace(storage) { it }.hasNotice("s"))
            } finally {
                java.nio.file.Files
                    .delete(managed)
                java.nio.file.Files
                    .move(retained, managed)
            }
        }

    @Test fun checkpointBeforeBoundaryIsRebasedButLaterSummaryCannotLeak() =
        withStorage { storage, _ ->
            text(storage, "old", "USER", "old raw")
            text(storage, "keep", "USER", "pinned constraint")
            storage.messages.append(
                "cp",
                "s",
                null,
                "ASSISTANT",
                ContextCompaction.KIND,
                """{"coveredThrough":1,"summary":"past summary","preservedMessageIds":["keep"]}""",
            )
            text(storage, "target", "ASSISTANT", "branch here")
            text(storage, "later", "USER", "future detail")
            storage.messages.append(
                "future-cp",
                "s",
                null,
                "ASSISTANT",
                ContextCompaction.KIND,
                """{"coveredThrough":4,"summary":"FUTURE SUMMARY"}""",
            )
            fork(storage, "target")
            val snapshot = ContextHistory.load(storage, "fork")
            assertEquals("past summary", snapshot.checkpoint?.summary)
            val bodies = snapshot.rows.map { storage.messages.readContent(it) }
            assertEquals(listOf("pinned constraint", "branch here"), bodies)
            assertTrue(snapshot.checkpoint?.sourceCallId == null)
            SessionFork(storage).create("fork", snapshot.rows.last().id, "nested", "Nested", 3)
            assertEquals("past summary", ContextHistory.load(storage, "nested").checkpoint?.summary)
            SessionFork(storage).create("s", "keep", "earlier", "Earlier", 2)
            assertNull(ContextHistory.load(storage, "earlier").checkpoint)
            assertEquals(2, ContextHistory.load(storage, "earlier").rows.size)
        }

    @Test fun completeToolsStayPairedAndIncompleteBatchRetreatsToPreviousMessage() =
        withStorage { storage, _ ->
            text(storage, "user", "USER", "question")
            val calls =
                """[{"id":"call-a","name":"read","arguments":"{}"},""" +
                    """{"id":"call-b","name":"read","arguments":"{}"}]"""
            storage.messages.append("calls", "s", null, "ASSISTANT", "TOOL_CALLS", calls)
            storage.messages.append(
                "result-a",
                "s",
                null,
                "TOOL",
                "TOOL_RESULT",
                """{"id":"call-a","tool":"read","status":"SUCCEEDED","summary":"a"}""",
            )
            fork(storage, "result-a")
            val partial = ContextHistory.load(storage, "fork").rows.map { storage.messages.readContent(it) }
            assertEquals(listOf("question"), partial)
            storage.messages.append(
                "result-b",
                "s",
                null,
                "TOOL",
                "TOOL_RESULT",
                """{"id":"call-b","tool":"read","status":"SUCCEEDED","summary":"b"}""",
            )
            SessionFork(storage).create("s", "result-b", "complete", "Complete", 2)
            val rows = ContextHistory.load(storage, "complete").rows
            val messages =
                ChatHistoryBuilder.toModelMessagesStrict(
                    rows.map {
                        ChatHistoryBuilder.PersistedRow(null, it.role, it.kind, storage.messages.readContent(it))
                    },
                )
            assertEquals(listOf("call-a", "call-b"), messages[1].toolCalls.map { it.id.value })
            assertEquals(listOf("call-a", "call-b"), messages.drop(2).map { it.toolCallId?.value })
            assertTrue(storage.turns.listBySession("complete").isEmpty())
        }

    @Test fun damagedLaterHistoryDoesNotPreventBranchingBeforeIt() =
        withStorage { storage, _ ->
            text(storage, "good", "USER", "recover here")
            storage.messages.append("bad", "s", null, "ASSISTANT", "TOOL_CALLS", "broken json")
            assertThrows(IllegalArgumentException::class.java) { fork(storage, "bad") }
            assertEquals(listOf("s"), storage.sessions.list().map { it.id })
            fork(storage, "good")
            val saved = ContextHistory.load(storage, "fork").rows.single()
            assertEquals("recover here", storage.messages.readContent(saved))
        }

    @Test fun attachmentBindingsKeepTheirSnapshotAndHash() =
        withStorage { storage, directory ->
            text(storage, "attached", "USER", "attachment")
            val file = File(directory, "fixture.txt").apply { writeText("snapshot") }
            val hash = FileContentStore.sha256Hex(file)
            storage.artifacts.register(
                "artifact",
                "s",
                "scope:app:fixture.txt",
                "text/plain",
                file.length(),
                hash,
                file,
            )
            val bindingSource = MessageAttachmentRepository.Binding("artifact", "document", hash)
            storage.messageAttachments.bind("attached", listOf(bindingSource))
            fork(storage, "attached")
            val copied = ContextHistory.load(storage, "fork").rows.single()
            val binding = storage.messageAttachments.listByMessage(copied.id).single()
            assertTrue("artifact" != binding.artifactId)
            assertEquals("fork", storage.artifacts.resolve(binding.artifactId).sessionId)
            assertEquals(hash, binding.boundSha256)
            assertEquals(0, binding.ordinal)
            val erased = storage.deleteSessionPermanently("s")
            assertTrue(erased.unreferencedWorkspacePaths.isEmpty())
            assertEquals(1, storage.messageAttachments.listByMessage(copied.id).size)
            assertEquals("attachment", storage.messages.readContent(copied))
        }

    @Test fun cancellationDuringCopyRollsBackSessionPermissionsAndMessages() =
        withStorage { storage, _ ->
            repeat(10) { text(storage, "m-$it", "USER", "message $it") }
            assertThrows(CancellationException::class.java) {
                SessionFork(storage).create("s", "m-9", "fork", "Branch", 2) {
                    if (storage.messages.listBySession("fork").size == 3) {
                        throw CancellationException("fixture")
                    }
                }
            }
            assertEquals(listOf("s"), storage.sessions.list().map { it.id })
            assertTrue(storage.messages.listBySession("fork").isEmpty())
            assertNull(storage.sessionPermissionConfigs.forSession("fork"))
            assertNull(storage.workspaces.binding("fork"))
            assertEquals(1, storage.workspaces.list().size)
            assertEquals(1, storage.workspaces.references(requireNotNull(storage.workspaces.binding("s")).workspaceId))
        }

    @Test fun oversizedActiveBodyAndWrongSessionAreRejectedWithoutPartialSession() =
        withStorage { storage, _ ->
            text(storage, "large", "USER", "a".repeat(ContextHistory.MAX_BODY_BYTES + 1))
            assertThrows(IllegalArgumentException::class.java) { fork(storage, "large") }
            storage.sessions.create("other", "Other", null, null, 1)
            assertThrows(IllegalArgumentException::class.java) {
                SessionFork(storage).create("other", "large", "fork", "Branch", 2)
            }
            assertFalse(storage.sessions.list().any { it.id == "fork" })
        }

    @Test fun inheritedHistoryRemainsCompactableAndNestedForkSurvivesDatabaseReopen() =
        withStorage { storage, _ ->
            repeat(4) { text(storage, "m-$it", if (it % 2 == 0) "USER" else "ASSISTANT", "message $it") }
            fork(storage, "m-3")
            val rows = ContextHistory.load(storage, "fork").rows
            assertEquals(
                3,
                ContextSegments
                    .candidates(
                        com.hilex.app.agent.ContextHistoryMapping
                            .rows(storage, rows),
                        "new-turn",
                    ).flatten()
                    .size,
            )
            SessionFork(storage).create("fork", rows[1].id, "nested", "Nested", 3)
            assertEquals(storage.sessions.resolve("s").directoryRef, storage.sessions.resolve("nested").directoryRef)
            assertEquals(1, storage.workspaces.list().size)
            assertEquals(2, ContextHistory.load(storage, "nested").rows.size)
            assertEquals(1, storage.messages.listBySession("nested").count { it.kind == SessionForkPlan.KIND })
        }

    @Test fun compactionKeepsLatestInheritedToolBatchAndItsTail() =
        withStorage { storage, _ ->
            text(storage, "user", "USER", "original question")
            listOf("a", "b").forEach { id ->
                val calls = """[{"id":"$id","name":"read","arguments":"{}"}]"""
                val result = """{"id":"$id","tool":"read","status":"SUCCEEDED","summary":"$id"}"""
                storage.messages.append("calls-$id", "s", null, "ASSISTANT", "TOOL_CALLS", calls)
                storage.messages.append("result-$id", "s", null, "TOOL", "TOOL_RESULT", result)
            }
            text(storage, "tail", "ASSISTANT", "latest result explanation")
            fork(storage, "tail")
            val history = ContextHistory.load(storage, "fork").rows
            val eligible =
                ContextSegments
                    .candidates(
                        com.hilex.app.agent.ContextHistoryMapping
                            .rows(storage, history),
                        "new-turn",
                    ).flatten()
            assertEquals(
                com.hilex.app.agent.ContextHistoryMapping
                    .rows(storage, history.take(3)),
                eligible,
            )
            val eligibleIds = eligible.map { it.id }.toSet()
            assertEquals(history.drop(3), history.filter { it.id !in eligibleIds })
        }

    @Test fun missingToolBodyCannotBeSilentlyImportedAsCompleteHistory() =
        withStorage { storage, _ ->
            text(storage, "good", "USER", "safe prefix")
            storage.messages.append("empty-call", "s", null, "ASSISTANT", "TOOL_CALLS", "")
            assertThrows(IllegalArgumentException::class.java) { fork(storage, "empty-call") }
            assertEquals(listOf("s"), storage.sessions.list().map { it.id })
            fork(storage, "good")
            assertEquals(1, ContextHistory.load(storage, "fork").rows.size)
        }

    @Test fun delegatedHistoryKeepsOriginLabelWithoutCopyingExecutionOrGrant() =
        withStorage { storage, _ ->
            storage.sessions.create("sender", "Sender", null, null, 0)
            val sender = storage.turns.start("sender-turn", "sender", 0)
            listOf(
                com.hilex.core.model.TurnState.BUILDING_CONTEXT,
                com.hilex.core.model.TurnState.WAITING_MODEL,
                com.hilex.core.model.TurnState.RECEIVING_MODEL,
                com.hilex.core.model.TurnState.RUNNING_TOOL,
            ).fold(sender) { current, state -> storage.turns.updateState(current, state, 0, null, null) }
            storage.toolCalls.append("sender-call", "sender-turn", "wire", "session_queue", "1", "{}", "RUNNING")
            storage.sessionAccess.setGrant("sender", "s", false, false, true)
            val spec =
                com.hilex.core.model.input.SessionInputSpec(
                    "delegated",
                    "s",
                    com.hilex.core.model.input.SessionInputDelivery.QUEUE,
                    null,
                    0,
                    "Read source-context /same-name/file",
                    emptyList(),
                    com.hilex.core.model.input
                        .InputConfiguration("p", "m", "ACT", "fingerprint"),
                    1,
                    delegation =
                        com.hilex.core.model.input.ModelDelegationOrigin(
                            "sender",
                            "sender-turn",
                            "sender-call",
                            "key",
                            1,
                        ),
                )
            storage.sessionInputs.accept(spec)
            storage.withTransaction {
                storage.turns.start("delegated-turn", "s", 1, spec.inputId)
                storage.messages.append("delegated-message", "s", "delegated-turn", "USER", "TEXT", spec.text)
                check(storage.sessionInputs.markAppended(spec.inputId, 0, "delegated-turn", "delegated-message", 2))
            }
            fork(storage, "delegated-message")
            val copied = ContextHistory.load(storage, "fork").rows.single()
            val body = storage.messages.readContent(copied).orEmpty()
            assertTrue(body.contains("[MODEL_DELEGATION]"))
            assertTrue(body.contains("Source session: sender"))
            assertNull(storage.sessionInputs.forMessage(copied.id))
            assertTrue(storage.sessionAccess.grants("fork").isEmpty())
            assertTrue(storage.turns.listBySession("fork").isEmpty())
        }

    private fun fork(
        storage: HelixStorage,
        message: String,
    ) = SessionFork(storage).create("s", message, "fork", "Branch", 2)

    private fun text(
        storage: HelixStorage,
        id: String,
        role: String,
        body: String,
    ) = storage.messages.append(id, "s", null, role, "TEXT", body)

    private fun withStorage(block: (HelixStorage, File) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "fork-${UUID.randomUUID()}.db"
        val directory = File(context.filesDir, name)
        val storage = HelixStorage.open(context, name, directory)
        try {
            storage.sessions.create("s", "Source", null, null, 1)
            block(storage, directory)
            val sessions = storage.sessions.list()
            val bindings = sessions.associate { it.id to storage.workspaces.binding(it.id) }
            val notices = sessions.associate { it.id to RoomConversationWorkspace(storage) { it }.hasNotice(it.id) }
            storage.close()
            val reopened = HelixStorage.open(context, name, directory)
            try {
                assertEquals(sessions, reopened.sessions.list())
                assertEquals(
                    notices,
                    sessions.associate {
                        it.id to
                            RoomConversationWorkspace(reopened) { it }.hasNotice(it.id)
                    },
                )
                assertEquals(bindings, sessions.associate { it.id to reopened.workspaces.binding(it.id) })
                if (sessions.any { it.id == "nested" }) {
                    assertEquals(2, ContextHistory.load(reopened, "nested").rows.size)
                }
            } finally {
                reopened.close()
            }
        } finally {
            storage.close()
            context.deleteDatabase(name)
            directory.deleteRecursively()
        }
    }
}
