package com.hilex.app.plugin

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.approval.SessionPermissionService
import com.hilex.app.eval.MobileInteractionSession
import com.hilex.app.eval.OwnedAccessibilityBackend
import com.hilex.app.tool.SessionToolEffectClassifier
import com.hilex.core.model.AgentMode
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SystemClock
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.PolicyEngine
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.tools.framework.AuditSink
import com.hilex.tools.framework.DispatchAuditEvent
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolDispatchRequest
import com.hilex.tools.framework.ToolDispatcher
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MobileUseDeadlineDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer

    @Test fun registeredSnapshotAndClickReportTimeoutAtTheObservedStage() {
        OwnedAccessibilityBackend(app).use { backend ->
            runBlocking { backend.connectForMobileTools() }
            MobileInteractionSession(app, setOf(app.packageName)).use {
                // This fixture requires no active turn on entry and owns exactly one while open.
                val turn =
                    container.storage.turns
                        .listActive()
                        .single()
                checkStage(turn.sessionId, turn.id, "mobile_screen", "READ_ONLY")
                checkStage(turn.sessionId, turn.id, "mobile_click", "BEFORE_DISPATCH")
                checkStage(turn.sessionId, turn.id, "mobile_click", "UNCERTAIN")
            }
        }
    }

    private fun checkStage(
        session: String,
        turn: String,
        name: String,
        stage: String,
    ) {
        val binding = requireNotNull(container.toolPipeline.registry.resolveLatestBinding(name))
        assertEquals("mobile-use", (binding.descriptor.origin as ToolOrigin.PluginOrigin).pluginId)
        val entered = CountDownLatch(1)
        val exited = CountDownLatch(1)

        fun holdUntilInterrupted(): Nothing {
            entered.countDown()
            CountDownLatch(1).await(12, TimeUnit.SECONDS)
            error("Watchdog did not interrupt $name at $stage")
        }

        // Keep the live catalog untouched. Delegate the deadline policy and execution to the exact
        // installed binding, changing only where its worker waits for the watchdog interrupt.
        val registry = ToolRegistry()
        registry.register(
            binding.descriptor,
            object : ToolExecutor by binding.executor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    val controlled =
                        if (name == "mobile_screen") {
                            call.copy(
                                cancel =
                                    object : CancelSignal {
                                        override fun isCancelled(): Boolean = holdUntilInterrupted()
                                    },
                            )
                        } else {
                            call.copy(beginDeadlineEffect = {
                                val enter = requireNotNull(call.beginDeadlineEffect)
                                if (stage == "UNCERTAIN") check(enter() == null)
                                holdUntilInterrupted()
                            })
                        }
                    return try {
                        binding.executor.execute(controlled)
                    } finally {
                        exited.countDown()
                    }
                }
            },
        )
        val dispatcher = deadlineDispatcher(registry)
        val outcome =
            dispatcher.dispatch(
                ToolDispatchRequest(
                    toolCallId = "$turn-$stage",
                    turnId = turn,
                    sessionId = session,
                    toolName = binding.descriptor.name,
                    toolVersion = binding.descriptor.version,
                    args =
                        buildJsonObject {
                            if (name ==
                                "mobile_click"
                            ) {
                                put("target", buildJsonObject { put("ref", "unused-fixture-token") })
                            }
                        },
                    mode = AgentMode.ACT,
                    profile = SafetyProfile.ADVANCED,
                    executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                    dataOrigin = DataOrigin.WORKSPACE,
                    scope = requireNotNull(AutomationPermissionCenter(app).conversationGrant(session)).scope,
                    uiToken = "chat:$session",
                    remainingExecutionMillis = { 4_000L },
                ),
            )
        assertEquals("Worker did not reach $stage ($outcome)", 0L, entered.count)
        assertTrue("Worker did not exit at $stage", exited.await(5, TimeUnit.SECONDS))
        assertTrue("$name returned $outcome", outcome is ToolDispatchOutcome.ExecutionFailed)
        val failure = outcome as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.TIMEOUT, failure.code)
        assertTrue(failure.detail, failure.detail.startsWith("MOBILE_USE_TIMEOUT_$stage:"))
        assertEquals(stage != "UNCERTAIN", failure.sideEffectFree)
        assertEquals(stage == "UNCERTAIN", failure.requiresReview)
    }

    private fun deadlineDispatcher(registry: ToolRegistry): ToolDispatcher {
        val permissions =
            SessionPermissionService(
                container.storage.sessionPermissionConfigs,
                container.storage.toolAvailability,
                { null },
                container.pluginService.catalog::sourceAvailable,
            )
        val clock = SystemClock()
        return ToolDispatcher(
            clock,
            registry,
            container.capabilityCenter,
            PolicyEngine(clock),
            container.toolPipeline.broker,
            object : AuditSink {
                override fun record(event: DispatchAuditEvent) {
                    assertEquals(DispatchOutcomeCode.TIMEOUT, event.code)
                    assertEquals(
                        "WATCHDOG_DEADLINE",
                        event.executionDetail
                            ?.get("cancelSource")
                            ?.jsonPrimitive
                            ?.content,
                    )
                }
            },
            sessionPermissions = permissions,
            toolAvailability = permissions,
            effectClassifier = SessionToolEffectClassifier { null },
        )
    }
}
