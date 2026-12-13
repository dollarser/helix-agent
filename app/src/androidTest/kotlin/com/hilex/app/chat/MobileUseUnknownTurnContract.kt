package com.hilex.app.chat

import com.hilex.app.AppContainer
import com.hilex.app.test.discoverFixtureTool
import com.hilex.app.test.findDeclaredFixtureToolName
import com.hilex.app.test.registeredFixtureToolDescription
import com.hilex.app.test.registeredFixtureToolName
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolAvailabilityScope
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolBinding
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.bindingOwner
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Real chat, Room, native bindings and authorization. Only the fixture session's executor output is scripted. */
abstract class MobileUseUnknownTurnContract {
    protected abstract suspend fun withMobileUse(
        session: String,
        block: suspend () -> Unit,
    )

    private val chat = ResourceReferenceConsumptionDeviceTest()

    @get:Rule val compose = chat.compose

    @Test fun unknownClickBackfillsInOrderAndAllowsObservation() = runCase(FollowUp.OBSERVE)

    @Test fun revokingAnExposedObservationAfterUnknownPreventsExecution() = runCase(FollowUp.REVOKE)

    @Test fun staleClickAfterUnknownIsRejectedWithoutDispatch() = runCase(FollowUp.REPEAT)

    private enum class FollowUp { OBSERVE, REVOKE, REPEAT }

    private fun runCase(followUp: FollowUp) =
        chat.withLocalProvider { app, session, server ->
            val registry = app.toolPipeline.registry
            val owner = bindingOwner("plugin", "mobile-use")
            val executions = CopyOnWriteArrayList<String>()
            withMobileUse(session) {
                val originals = registry.ownerBindings(owner).map { it.binding }
                val probes = originals.map { instrument(it, session, executions) }
                registry.replaceOwner(owner, probes)
                try {
                    app.sessionPermissionEdit.saveSessionConfig(
                        session,
                        SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                        System.currentTimeMillis(),
                    )
                    listOf(CLICK, SNAPSHOT).forEach { discoverFixtureTool(app.toolPipeline, session, it) }
                    val requests = CopyOnWriteArrayList<String>()
                    server.scriptedChat = { body ->
                        requests += body
                        when (requests.size) {
                            1 -> batch(body, "click" to CLICK, "sibling" to SNAPSHOT)
                            2 -> followUpReply(followUp, requests, app, session)
                            else -> textAnswerStream("Inspection finished")
                        }
                    }
                    verifyTurn(app, session, requests, executions, followUp)
                } finally {
                    try {
                        app.storage.turns
                            .listBySession(session)
                            .forEach { app.chatService.stopTurn(it.id) }
                        compose.waitUntil(10_000) { !app.chatService.screen.value.isSending }
                    } finally {
                        registry.replaceOwner(owner, originals)
                    }
                }
            }
        }

    private fun followUpReply(
        followUp: FollowUp,
        requests: List<String>,
        app: AppContainer,
        session: String,
    ): String {
        if (followUp == FollowUp.REPEAT) return batch(requests.first(), "repeat" to CLICK)
        val response = batch(requests.last(), "inspect" to SNAPSHOT)
        if (followUp == FollowUp.REVOKE) {
            val source = requireNotNull(app.toolPipeline.registry.resolveLatestBinding(SNAPSHOT)).descriptor.origin
            check(
                app.sessionPermissionEdit.setToolAvailability(
                    source.canonicalOf(),
                    SNAPSHOT,
                    ToolAvailabilityScope.SESSION,
                    session,
                    true,
                    System.currentTimeMillis(),
                ),
            )
        }
        return response
    }

    private suspend fun submitAndWait(
        app: AppContainer,
        session: String,
    ): String {
        val submission =
            ChatSubmission(session, 0, UUID.randomUUID().toString(), "Inspect the fixture after clicking once")
        val admission =
            app.chatService
                .sendSubmission(submission)
                .await()
                .outcome
        assertTrue(admission.toString(), admission is ChatSubmissionOutcome.Accepted)
        val turn = (admission as ChatSubmissionOutcome.Accepted).turnId
        compose.waitUntil(60_000) {
            val state =
                TurnState.valueOf(
                    app.storage.turns
                        .resolve(turn)
                        .state,
                )
            state.isTerminal || state == TurnState.NEEDS_REVIEW
        }
        return turn
    }

    private suspend fun verifyTurn(
        app: AppContainer,
        session: String,
        requests: List<String>,
        executions: List<String>,
        followUp: FollowUp,
    ) {
        val turn = submitAndWait(app, session)
        assertNull(
            app.storage.turns
                .resolve(turn)
                .recoveryFromTurnId,
        )
        assertNull(app.storage.goalTurnBindings.byTurn(turn))
        assertEquals(
            listOf(turn),
            app.storage.turns
                .listBySession(session)
                .map { it.id },
        )
        val modelCalls = app.storage.modelCalls.listByTurn(turn)
        val expectedRequests = if (followUp == FollowUp.REPEAT) 2 else 3
        assertEquals(expectedRequests, requests.size)
        assertEquals(expectedRequests, modelCalls.size)
        assertEquals(
            TurnState.INTERRUPTED.name,
            app.storage.turns
                .resolve(turn)
                .state,
        )
        assertInspectionRequest(requests[1])
        val calls = app.storage.toolCalls.listByTurn(turn)
        val original = calls.single { it.name == CLICK && it.executionStarted == true }
        assertEquals("NEEDS_REVIEW", original.state)
        assertFalse(requireNotNull(app.storage.toolResults.byToolCall(original.id)).verified)
        assertEquals(listOf(original.id), app.storage.toolCallReviews.unresolvedToolCallIds(turn))
        assertEquals(1, executions.count { it == CLICK })
        if (followUp == FollowUp.REPEAT) {
            assertEquals(
                "PROTOCOL",
                app.storage.turns
                    .resolve(turn)
                    .errorCode,
            )
            assertEquals(2, calls.size)
            return
        }
        assertEquals("COMPLETED", modelCalls.last().state)
        val answers =
            app.storage.messages
                .byTurn(turn)
                .filter { it.role == "ASSISTANT" && it.kind == "TEXT" }
        assertEquals(listOf("Inspection finished"), answers.map(app.storage.messages::readContent))
        val inspect = chat.toolOutput(requests[2], "inspect")
        if (followUp == FollowUp.REVOKE) {
            val denied = calls.single { it.name == SNAPSHOT && it.modelCallId != original.modelCallId }
            assertEquals("DENIED", denied.state)
            assertEquals(false, denied.executionStarted)
            assertTrue(inspect, inspect.contains("disabled", ignoreCase = true))
            assertEquals(1, executions.count { it == SNAPSHOT })
        } else {
            assertTrue(inspect, inspect.contains("snapshot-2"))
            assertEquals(2, executions.count { it == SNAPSHOT })
        }
    }

    private fun assertInspectionRequest(body: String) {
        assertNull(findDeclaredFixtureToolName(body, CLICK, registeredFixtureToolDescription(CLICK)))
        registeredFixtureToolName(body, SNAPSHOT)
        assertEquals(listOf("click", "sibling"), results(body).map { it.getString("tool_call_id") })
        assertTrue(chat.toolOutput(body, "click").contains("ACTION_OUTCOME_UNKNOWN"))
        assertTrue(chat.toolOutput(body, "sibling").contains("snapshot-1"))
    }

    private fun results(body: String): List<JSONObject> {
        val messages = JSONObject(body).getJSONArray("messages")
        return (0 until messages.length()).map(messages::getJSONObject).filter { it.optString("role") == "tool" }
    }

    private fun batch(
        body: String,
        vararg steps: Pair<String, String>,
    ): String {
        val calls = JSONArray()
        steps.forEachIndexed { index, (id, tool) ->
            val function =
                JSONObject()
                    .put("name", registeredFixtureToolName(body, tool))
                    .put("arguments", if (tool == CLICK) """{"target":{"ref":"fixture-target"}}""" else "{}")
            calls.put(
                JSONObject()
                    .put("id", id)
                    .put("index", index)
                    .put("type", "function")
                    .put("function", function),
            )
        }
        return "data: {\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"tool_calls\":$calls}," +
            "\"finish_reason\":null}]}\n\ndata: {\"choices\":[{\"index\":0,\"delta\":{}," +
            "\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n"
    }

    private fun instrument(
        binding: ToolBinding,
        session: String,
        executions: MutableList<String>,
    ): ToolBinding {
        val name = binding.descriptor.name.value
        if (name != CLICK && name != SNAPSHOT) return binding
        val origin = binding.descriptor.origin as ToolOrigin.PluginOrigin
        check(origin.pluginId == "mobile-use" && origin.runtimeId == "mobile-use")
        val executor =
            object : ToolExecutor by binding.executor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    if (call.sessionId != session) return binding.executor.execute(call)
                    executions += name
                    return if (name == CLICK) {
                        ToolExecutorResult.Failed(
                            "ACTION_OUTCOME_UNKNOWN: no conclusive click receipt",
                            requiresReview = true,
                        )
                    } else {
                        ToolExecutorResult.Completed(
                            buildJsonObject { put("status", "snapshot-${executions.count { it == SNAPSHOT }}") },
                        )
                    }
                }
            }
        return binding.copy(executor = executor)
    }

    private companion object {
        const val CLICK = "mobile_click"
        const val SNAPSHOT = "mobile_screen"
    }
}
