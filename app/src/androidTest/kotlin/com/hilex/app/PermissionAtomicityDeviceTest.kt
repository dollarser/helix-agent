package com.hilex.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.approval.SessionPermissionEditService
import com.hilex.app.audit.runLog
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.recordAuthorizationChange
import com.hilex.core.model.ApprovalDecision
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.ApprovalBinding
import com.hilex.core.policy.ApprovalMintOutcome
import com.hilex.core.policy.MintRejectionCode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.repository.AuthorizationChange
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PermissionAtomicityDeviceTest {
    private fun withStorage(block: (HelixStorage) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "permission-atomic-${UUID.randomUUID()}"
        val content = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, content, ::recordAuthorizationChange)
        try {
            block(storage)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            content.deleteRecursively()
        }
    }

    private fun service(
        storage: HelixStorage,
        observe: (AuthorizationChange) -> Unit = {},
    ) = SessionPermissionEditService(
        configs = storage.sessionPermissionConfigs,
        availability = storage.toolAvailability,
        observeChange = observe,
        afterCommit = storage::afterCommit,
        transaction = storage::withTransaction,
    )

    @Test
    fun defaultChangesOnlyFutureSessionsAndResetIsASnapshot() =
        withStorage { storage ->
            val edit = service(storage)
            storage.sessions.create("old", "old", null, null, 1L)
            edit.setNewSessionDefault(SessionPermissionMode.APPROVAL_REQUIRED, 2L)
            storage.sessions.create("new", "new", null, null, 3L)
            assertEquals(SessionPermissionMode.FULL_ACCESS, edit.activeConfigFor("old")?.mode)
            assertEquals(SessionPermissionMode.APPROVAL_REQUIRED, edit.activeConfigFor("new")?.mode)
            edit.resetSessionToDefault("old", 4L)
            edit.setNewSessionDefault(SessionPermissionMode.WORKSPACE_TRUSTED, 5L)
            assertEquals(SessionPermissionMode.APPROVAL_REQUIRED, edit.activeConfigFor("old")?.mode)
        }

    @Test
    fun outerRollbackDiscardsConfigDefaultDraftAndTheirEvents() =
        withStorage { storage ->
            storage.sessions.create("s", "session", null, null, 1L)
            val events = mutableListOf<AuthorizationChange>()
            val edit = service(storage) { events.add(it) }
            val failure =
                runCatching {
                    storage.withTransaction {
                        edit.saveSessionConfig(
                            "s",
                            SessionPermissionConfig.of(SessionPermissionMode.APPROVAL_REQUIRED),
                            2L,
                        )
                        edit.setNewSessionDefault(SessionPermissionMode.APPROVAL_REQUIRED, 3L)
                        edit.saveCustomDraft(
                            "s",
                            SessionPermissionMode.APPROVAL_REQUIRED,
                            SessionPermissionConfig.copyPreset(SessionPermissionMode.APPROVAL_REQUIRED),
                            4L,
                        )
                        check(edit.activateCustomDraft("s", 5L))
                        edit.setCustomRule("s", OperationEffect.COMMAND_EXECUTION, OperationRule.DENY, 6L)
                        check(events.isEmpty())
                        error("injected conflict")
                    }
                }.exceptionOrNull()
            assertEquals("injected conflict", failure?.message)
            assertEquals(SessionPermissionMode.FULL_ACCESS, edit.activeConfigFor("s")?.mode)
            assertEquals(SessionPermissionMode.FULL_ACCESS, edit.appDefault().mode)
            assertEquals(null, edit.customDraftFor("s"))
            assertTrue(events.isEmpty())
            storage.withTransaction {
                edit.setNewSessionDefault(SessionPermissionMode.APPROVAL_REQUIRED, 7L)
                assertTrue(events.isEmpty())
            }
            assertEquals(7L, events.single().changedAt)
        }

    @Test
    fun retainedChangesFollowOuterCommitAndClearingThemPreservesGrantAndProof() =
        withStorage { storage ->
            val source = UUID.randomUUID().toString()
            val target = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            storage.sessions.create(source, "source", null, null, now)
            storage.sessions.create(target, "target", null, null, now)
            val config = DiagnosticFilter(event = SessionPermissionEditService.TYPE, sessionId = source)
            val grant = DiagnosticFilter(event = "session.access_grant", sessionId = source)
            val edit = service(storage, ::recordAuthorizationChange)

            fun change() =
                storage.withTransaction {
                    storage.sessionAccess.setGrant(source, target, true, false)
                    edit.saveSessionConfig(
                        source,
                        SessionPermissionConfig.of(SessionPermissionMode.APPROVAL_REQUIRED),
                        now,
                    )
                    assertTrue(runLog(config).isEmpty())
                    assertTrue(runLog(grant).isEmpty())
                }
            assertThrows(IllegalStateException::class.java) {
                storage.withTransaction {
                    change()
                    error("injected outer conflict")
                }
            }
            assertTrue(storage.sessionAccess.grants(source).isEmpty())
            assertTrue(runLog(config).isEmpty())
            assertTrue(runLog(grant).isEmpty())
            change()
            val row = storage.sessionAccess.grants(source).single()

            fun field(
                filter: DiagnosticFilter,
                key: String,
            ): String {
                val fields = Json.parseToJsonElement(runLog(filter).single().body).jsonObject
                return fields.getValue(key).jsonPrimitive.content
            }
            assertEquals(row.revision.toString(), field(grant, "revision"))
            assertEquals("APPROVAL_REQUIRED", field(config, "mode"))
            val approvalId = consumeProof(storage, source, now)
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val report = requireNotNull(app.appContainer.diagnosticReport)
            runBlocking {
                assertEquals(1, report.clearEvents(config))
                assertEquals(1, report.clearEvents(grant))
            }
            assertTrue(runLog(config).isEmpty())
            assertTrue(runLog(grant).isEmpty())
            assertEquals(row, storage.sessionAccess.grants(source).single())
            assertEquals(SessionPermissionMode.APPROVAL_REQUIRED, edit.activeConfigFor(source)?.mode)
            assertEquals(now + 3, storage.approvals.resolve(approvalId).consumedAt)
            assertEquals(
                ApprovalMintOutcome.Rejected(MintRejectionCode.CONSUMED),
                storage.approvals.mint(
                    approvalId,
                    now + 4,
                ),
            )
        }

    private fun consumeProof(
        storage: HelixStorage,
        source: String,
        now: Long,
    ): String {
        val turn = storage.turns.start("turn", source, now)
        val call = storage.toolCalls.append("call", turn.id, "provider-call", "bash", "1", "{}", "PENDING")
        val binding =
            ApprovalBinding(
                toolCallId = call.callId,
                toolName = "bash",
                toolVersion = "1",
                schemaHash = "a".repeat(64),
                contractHash = "f".repeat(64),
                scopeRef = "workspace:test",
                sessionId = source,
                executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                uiToken = "ui:test",
                argsHash = "c".repeat(64),
            )
        val approval = storage.approvals.create("approval", call.id, binding, now, now + 10_000)
        storage.approvals.decide(approval.id, ApprovalDecision.APPROVED, now + 1)
        val proof = (storage.approvals.mint(approval.id, now + 2) as ApprovalMintOutcome.Minted).proof
        storage.approvals.consume(proof, now + 3, now + 3)
        return approval.id
    }

    @Test
    fun concurrentRuleEditsPreserveBothChanges() =
        withStorage { storage ->
            storage.sessions.create("s", "session", null, null, 1L)
            val edit = service(storage)
            edit.saveCustomDraft(
                "s",
                SessionPermissionMode.APPROVAL_REQUIRED,
                SessionPermissionConfig.copyPreset(SessionPermissionMode.APPROVAL_REQUIRED),
                2L,
            )
            edit.activateCustomDraft("s", 3L)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val effects = listOf(OperationEffect.COMMAND_EXECUTION, OperationEffect.FILE_MUTATION_WORKSPACE)
                val futures =
                    effects.map { effect ->
                        pool.submit { edit.setCustomRule("s", effect, OperationRule.DENY, 4L) }
                    }
                futures.forEach { it.get(10, TimeUnit.SECONDS) }
                effects.forEach { assertEquals(OperationRule.DENY, edit.activeConfigFor("s")?.rules?.get(it)) }
            } finally {
                pool.shutdownNow()
            }
        }
}
