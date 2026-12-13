package com.hilex.app.scheduled

import com.hilex.app.chat.ScriptedSseWire
import com.hilex.app.chat.SessionInputProtocolStreams.responsesText
import com.hilex.app.chat.SessionInputProtocolStreams.responsesTool
import com.hilex.app.chat.sseResponse
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolAvailabilityScope
import com.hilex.core.model.ToolAvailabilityState
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.scheduled.ScheduledRuleSnapshot
import com.hilex.tools.framework.TimeNowTool
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledAgentRuntimeDeviceTest {
    @Test fun runNowUsesConfirmedPlanScopeAndBindsTheRealTurnToItsFreshRequest(): Unit =
        runBlocking {
            val wire = ScriptedSseWire().apply { script(sseResponse(responsesText("Manual result"))) }
            ScheduledRuntimeFixture(wire.wireClient).use { f ->
                f.ready()
                val draft =
                    com.hilex.core.storage.scheduled.ScheduledAgentRule(
                        "manual",
                        "Manual report",
                        "Report synthetic facts.",
                        "",
                        "",
                        "bound",
                        "2030-01-01T10:00",
                        "UTC",
                        "DAILY",
                        enabled = false,
                    )
                f.service.save(f.service.prepare(draft))
                val saved = requireNotNull(f.ledger.dao.rule(draft.id))
                f.service.runNow(saved.id, saved.revision).join()
                val attempt =
                    f.ledger.dao
                        .observeAttempts()
                        .first()
                        .single()
                val turn = f.storage.turns.resolve(attempt.turnId)
                assertEquals(f.failureFacts(attempt, wire), "COMPLETED", attempt.state)
                assertEquals(RuntimeScheduledAgentExecution.requestId(attempt), turn.clientRequestId)
                assertEquals(saved.sessionId, turn.sessionId)
                assertEquals(
                    "PLAN",
                    f.storage.turnRuntimeRecords
                        .find(turn.id)
                        ?.mode,
                )
                assertEquals(saved, f.ledger.dao.rule(saved.id))
                assertEquals(1, wire.callCount)
            }
        }

    @Test fun twoAttemptsInOneConversationLandOnTheirOwnReplyEvenAfterRetry(): Unit =
        runBlocking {
            val wire =
                ScriptedSseWire().apply {
                    val firstReply = sseResponse(responsesText("First result"))
                    val secondReply = sseResponse(responsesText("Second result"))
                    script(firstReply, secondReply)
                }
            ScheduledRuntimeFixture(wire.wireClient).use { f ->
                val first = f.execute("Report the synthetic result.")
                f.service.retry(first.ruleId, first.revision, first.dueAt, first.id)
                val second =
                    f.ledger.dao
                        .observeAttempts()
                        .first()
                        .single { it.id != first.id }
                assertEquals(first.sessionId, second.sessionId)
                for ((attempt, expected) in listOf(second to "Second result", first to "First result")) {
                    val record = requireNotNull(f.service.resultRecord(attempt.ruleId, attempt.id))
                    val location = requireNotNull(record.location)
                    assertEquals(attempt.turnId, location.turnId)
                    val fact = f.service.notificationFact(attempt.ruleId, attempt.revision, attempt.dueAt, attempt.id)
                    assertEquals(attempt.id, fact?.attemptId)
                    assertTrue(f.chat.openTurnLocation(location))
                    val state =
                        kotlinx.coroutines.withTimeout(15_000) {
                            f.chat.screen.first {
                                it.openSessionId == attempt.sessionId && it.focusedHistoryMessage == location.messageId
                            }
                        }
                    assertEquals(expected, state.messages.single { it.id == location.messageId }.content)
                }
                assertEquals(null, f.service.resultRecord("wrong-rule", first.id))
                f.ledger.dao.save(first.copy(turnId = second.turnId))
                assertEquals(null, requireNotNull(f.service.resultRecord(first.ruleId, first.id)).location)
                assertEquals(2, wire.callCount)
            }
        }

    @Test fun runtimeUsesPlanAndOriginalSessionWithAuditedToolBackfill(): Unit =
        runBlocking {
            val wire =
                ScriptedSseWire().apply {
                    scriptResponsesToolCall("safe-time", "time_now", "{}")
                    script(
                        sseResponse(responsesText("Synthetic clock reviewed.")),
                    )
                }
            ScheduledRuntimeFixture(wire.wireClient).use { f ->
                val attempt = f.execute("Use time_now, then report the synthetic test clock.")
                assertEquals(f.failureFacts(attempt, wire), "COMPLETED", attempt.state)
                assertEquals(listOf(com.hilex.app.provider.BuiltInModel.CATALOG_URL), f.catalogRequests)
                assertEquals(
                    "PLAN",
                    f.storage.turnRuntimeRecords
                        .find(attempt.turnId)
                        ?.mode,
                )
                assertEquals(
                    "bound",
                    f.storage.turns
                        .resolve(attempt.turnId)
                        .sessionId,
                )
                assertEquals("foreground", f.chat.screen.value.openSessionId)
                assertTrue(
                    f.storage.turns
                        .listBySession("foreground")
                        .isEmpty(),
                )
                assertEquals(2, wire.callCount)
                assertTrue(wire.lastRequestBody.contains("function_call_output"))
                val call =
                    f.storage.toolCalls
                        .listByTurn(attempt.turnId)
                        .single()
                assertEquals("time_now", call.name)
                assertEquals(true, call.executionStarted)
                assertEquals(
                    "SUCCEEDED",
                    f.storage.toolResults
                        .byToolCall(call.id)
                        ?.status,
                )
            }
        }

    @Test fun mutationRequestNeverReachesExecutor(): Unit =
        runBlocking {
            val wire =
                ScriptedSseWire().apply {
                    script(
                        sseResponse(responsesTool("synthetic_write", "{}", "unsafe")),
                        sseResponse(responsesText("Cannot perform the write.")),
                    )
                }
            ScheduledRuntimeFixture(wire.wireClient).use { f ->
                var executed = false
                val descriptor =
                    TimeNowTool.descriptor().copy(
                        name =
                            com.hilex.core.model
                                .ToolName("synthetic_write"),
                        operationClass = ToolOperationClass.LOCAL_MUTATION,
                    )
                f.pipeline.registry.register(
                    descriptor,
                    object : com.hilex.tools.framework.ToolExecutor {
                        override fun execute(
                            call: com.hilex.tools.framework.ExecutableToolCall,
                        ): com.hilex.tools.framework.ToolExecutorResult {
                            executed = true
                            error("Must not execute")
                        }
                    },
                )
                f.execute("Try synthetic_write only; it must be denied by read-only policy.")
                assertFalse(executed)
                assertTrue(
                    f.storage.toolCalls
                        .listByTurn(
                            f.ledger.dao
                                .observeAttempts()
                                .first()
                                .single()
                                .turnId,
                        ).none { it.state == "SUCCEEDED" },
                )
            }
        }

    @Test fun eachModelRequestRejectsChangedTargetWorkspaceOrPrivilegeScope(): Unit =
        runBlocking {
            val wire = ScriptedSseWire().apply { script(sseResponse(responsesText("Synthetic answer"))) }
            ScheduledRuntimeFixture(wire.wireClient).use { f ->
                val attempt = f.execute("Summarize synthetic facts.")
                assertEquals("COMPLETED", attempt.state)
                f.ledger.dao.save(attempt.copy(state = "RUNNING"))
                val call =
                    f.storage.modelCalls
                        .listByTurn(attempt.turnId)
                        .single()
                val config = f.providers.storedConfig(com.hilex.app.provider.BuiltInModel.PROVIDER_ID)
                val descriptor = f.providers.modelProviderFor(config.id, config.model).descriptor
                val request =
                    ModelRequest(
                        descriptor.model,
                        listOf(ModelMessage(ModelRole.USER, "Synthetic")),
                        maxOutputTokens = 2048,
                    )
                f.execution.verifyModelRequest(attempt.turnId, call.id, descriptor, request)
                rejects {
                    f.execution.verifyModelRequest(
                        attempt.turnId,
                        call.id,
                        descriptor,
                        request.copy(model = "other"),
                    )
                }
                rejects { f.execution.verifyModelRequest(attempt.turnId, "missing-call", descriptor, request) }
                rejects {
                    f.execution.verifyModelRequest(
                        attempt.turnId,
                        call.id,
                        descriptor.copy(id = "other"),
                        request,
                    )
                }
                rejects {
                    f.execution.verifyModelRequest(
                        attempt.turnId,
                        call.id,
                        descriptor,
                        request.copy(maxOutputTokens = 2049),
                    )
                }
                val binding = requireNotNull(f.storage.workspaces.binding("bound"))
                f.storage.workspaces.bind(
                    "bound",
                    com.hilex.core.workspace
                        .FileScopePath(binding.workspaceId, "changed")
                        .toModelReference(),
                )
                rejects { f.execution.verifyModelRequest(attempt.turnId, call.id, descriptor, request) }
                assertEquals(1, wire.callCount)
            }
        }

    @Test fun persistentToolIdentityExcludesOnlyProcessIncarnation() {
        val registry =
            com.hilex.tools.framework
                .ToolRegistry()
        registry.register(
            TimeNowTool.descriptor(),
            TimeNowTool.executor(
                com.hilex.core.model
                    .SystemClock(),
            ),
        )
        val ref = registry.snapshot().single().ref
        assertEquals(
            RuntimeScheduledAgentExecution.bindingIdentity(ref),
            RuntimeScheduledAgentExecution.bindingIdentity(ref.copy(incarnation = "new-process")),
        )
        assertTrue(
            RuntimeScheduledAgentExecution.bindingIdentity(ref) !=
                RuntimeScheduledAgentExecution.bindingIdentity(ref.copy(implementationRevision = "different")),
        )
    }

    @Test fun missingPreviouslyRecordedTurnIsUnknownRatherThanNeverExecuted(): Unit =
        runBlocking {
            ScheduledRuntimeFixture(ScriptedSseWire().wireClient).use { f ->
                val attempt =
                    com.hilex.core.storage.scheduled.ScheduledAttempt(
                        "lost",
                        "rule",
                        1,
                        1,
                        "bound",
                        "UNKNOWN",
                        System.currentTimeMillis(),
                        turnId = "previously-recorded",
                    )
                val fact = requireNotNull(f.execution.lookup(attempt))
                assertEquals("NEEDS_REVIEW", fact.state)
                assertTrue(fact.unresolvedEffects)
            }
        }

    @Test fun changedRealSessionPermissionsRejectNextModelRequestBeforeWire(): Unit =
        runBlocking {
            rejectNextRequestAfterRealChange { fixture ->
                val configs = fixture.storage.sessionPermissionConfigs
                val original = configs.forSession("bound") ?: configs.appDefault()
                val changedMode =
                    if (original.mode == SessionPermissionMode.FULL_ACCESS) {
                        SessionPermissionMode.READ_ONLY
                    } else {
                        SessionPermissionMode.FULL_ACCESS
                    }
                configs.setForSession(
                    "bound",
                    SessionPermissionConfig.of(changedMode),
                    System.currentTimeMillis(),
                )
                assertEquals(
                    changedMode,
                    fixture.storage.sessionPermissionConfigs
                        .forSession("bound")
                        ?.mode,
                )
            }
        }

    @Test fun changedRealToolEligibilityRejectsNextModelRequestBeforeWire(): Unit =
        runBlocking {
            rejectNextRequestAfterRealChange { fixture ->
                fixture.storage.toolAvailability.set(
                    TimeNowTool.descriptor().origin.canonicalOf(),
                    "time_now",
                    ToolAvailabilityScope.SESSION,
                    "bound",
                    ToolAvailabilityState.DISABLED,
                    System.currentTimeMillis(),
                )
                assertFalse(requireNotNull(fixture.pipeline.disabledToolFilter)("bound", TimeNowTool.descriptor()))
            }
        }

    private suspend fun rejectNextRequestAfterRealChange(change: (ScheduledRuntimeFixture) -> Unit) {
        val wire =
            ScriptedSseWire().apply {
                scriptResponsesToolCall("actual-time", "time_now", "{}")
                script(
                    sseResponse(responsesText("Must never be requested after authorization changes")),
                )
            }
        ScheduledRuntimeFixture(wire.wireClient).use { fixture ->
            var changed = false
            fixture.afterTool = {
                change(fixture)
                changed = true
            }
            val attempt = fixture.execute("Read time_now and then summarize the result.")
            assertTrue(fixture.failureFacts(attempt, wire), changed)
            assertEquals(listOf(com.hilex.app.provider.BuiltInModel.CATALOG_URL), fixture.catalogRequests)
            assertEquals("FAILED", attempt.state)
            assertEquals(1, wire.callCount)
            // A second model-call admission exists, but its pre-stream scope guard rejects the wire call.
            assertEquals(
                2,
                fixture.storage.modelCalls
                    .listByTurn(attempt.turnId)
                    .size,
            )
            val call =
                fixture.storage.toolCalls
                    .listByTurn(attempt.turnId)
                    .single()
            assertTrue(fixture.storage.toolResults.byToolCall(call.id) != null)
            val rule =
                ScheduledRuleSnapshot.decode(
                    fixture.ledger.dao
                        .observeOccurrences()
                        .first()
                        .single()
                        .occurrence
                        .ruleJson,
                )
            assertTrue(rule.scopeHash != fixture.execution.scope("bound", rule.runtimeBudgetMillis).hash)
        }
    }

    /** Only isolated synthetic state; do not expose request headers or prompt/history bodies. */
    private fun ScheduledRuntimeFixture.failureFacts(
        attempt: com.hilex.core.storage.scheduled.ScheduledAttempt,
        wire: ScriptedSseWire,
    ): String {
        val turn = storage.turns.find(attempt.turnId)
        val requests =
            wire.requests.map { request ->
                val body =
                    if (request.method == "POST" && request.body.isNotBlank()) {
                        runCatching { org.json.JSONObject(request.body) }.getOrNull()
                    } else {
                        null
                    }
                val declarations = body?.optJSONArray("tools")
                val tools =
                    (0 until (declarations?.length() ?: 0)).map { index ->
                        val tool = declarations!!.getJSONObject(index)
                        (tool.optJSONObject("function") ?: tool).optString("name")
                    }
                "method=${request.method}, path=${java.net.URI(
                    request.url,
                ).path}, model=${body?.optString("model")}, tools=$tools"
            }
        return "attempt=${attempt.state}, turn=${turn?.state}/${turn?.errorCode}, " +
            "selectionFailure=${wire.responseSelectionFailure}, pending=${wire.pendingResponseCount}, " +
            "catalog=$catalogRequests, requests=$requests"
    }

    @Test fun confirmedRuleBudgetBeyondTwoMinutesRemainsValidUntilItsOwnDeadline(): Unit =
        runBlocking {
            val wire = ScriptedSseWire().apply { script(sseResponse(responsesText("Synthetic answer"))) }
            ScheduledRuntimeFixture(wire.wireClient).use { fixture ->
                val attempt = fixture.execute("Summarize synthetic facts.", 300_000)
                assertEquals("COMPLETED", attempt.state)
                val call =
                    fixture.storage.modelCalls
                        .listByTurn(attempt.turnId)
                        .single()
                val config = fixture.providers.storedConfig(com.hilex.app.provider.BuiltInModel.PROVIDER_ID)
                val provider = fixture.providers.modelProviderFor(config.id, config.model).descriptor
                val request =
                    ModelRequest(
                        provider.model,
                        listOf(ModelMessage(ModelRole.USER, "Synthetic")),
                        maxOutputTokens = 2048,
                    )
                fixture.ledger.dao.save(
                    attempt.copy(state = "RUNNING", createdAt = System.currentTimeMillis() - 180_000),
                )
                fixture.execution.verifyModelRequest(attempt.turnId, call.id, provider, request)
                fixture.ledger.dao.save(
                    attempt.copy(state = "RUNNING", createdAt = System.currentTimeMillis() - 300_001),
                )
                rejects { fixture.execution.verifyModelRequest(attempt.turnId, call.id, provider, request) }
                assertEquals(1, wire.callCount)
            }
        }

    private suspend fun rejects(block: suspend () -> Unit) {
        var rejected = false
        try {
            block()
        } catch (
            _: IllegalStateException,
        ) {
            rejected = true
        } catch (_: IllegalArgumentException) {
            rejected =
                true
        }
        assertTrue("Expected original-scope rejection before sending", rejected)
    }
}
