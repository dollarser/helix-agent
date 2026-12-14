package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationPauseReason
import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CancellationException

class AutomationPostActionObservationTest {
    private val port = ObservationPort()
    private val tools = AutomationTools(port)

    private fun call(
        name: String = AutomationTools.SET_TEXT,
        cancel: CancelSignal = NoCancellation,
        deadline: Instant = Instant.now().plusSeconds(30),
    ): ExecutableToolCall =
        ExecutableToolCall(
            "call",
            name,
            "1",
            JsonObject(emptyMap()),
            ExecutionTargetType.LOCAL_ANDROID,
            deadline,
            cancel,
            sessionId = "original-session",
            turnId = "original-turn",
            authorizationScopeRef = "original-scope",
        ).let { original ->
            if (name == AutomationTools.SET_TEXT || name == AutomationTools.IME_ACTION) {
                val fields = refArgs(original, "snapshot").toMutableMap()
                if (name ==
                    AutomationTools.SET_TEXT
                ) {
                    fields["value"] = kotlinx.serialization.json.JsonPrimitive("Hello")
                }
                original.copy(args = JsonObject(fields))
            } else {
                original
            }
        }

    private fun execute(call: ExecutableToolCall) = tools.executor(call.toolName).execute(call)

    private fun completed(call: ExecutableToolCall = call()): JsonObject =
        (execute(call) as ToolExecutorResult.Completed).output.jsonObject

    @Test fun clickObservationIsOptInAndKeepsTheOriginalAuthority() {
        val args = refArgs(call(AutomationTools.CLICK))
        val plain = call(AutomationTools.CLICK).copy(args = args)
        assertFalse(completed(plain).containsKey("observation"))
        assertEquals(0, port.observations)
        val disabled =
            plain.copy(
                args =
                    JsonObject(refArgs(plain) + ("after" to kotlinx.serialization.json.JsonPrimitive("none"))),
            )
        assertFalse(completed(disabled).containsKey("observation"))
        assertEquals(0, port.observations)
        val optedIn =
            plain.copy(
                args = JsonObject(refArgs(plain) + ("after" to kotlinx.serialization.json.JsonPrimitive("snapshot"))),
            )
        val result = execute(optedIn) as ToolExecutorResult.Completed
        assertEquals(result.output, result.modelContent)
        val output = result.modelContent.jsonObject
        val hint = output.getValue("actionHint").jsonPrimitive.content
        assertTrue(hint.contains("file tools"))
        assertFalse(hint.contains("memory_write"))
        assertSame(optedIn, port.originalCall)
        assertEquals(3, port.actions)
        assertEquals("ATTACHED", output.getValue("observationStatus").jsonPrimitive.content)
        assertEquals("UNVERIFIED", output.getValue("effectStatus").jsonPrimitive.content)
        val descriptor = tools.descriptors().single { it.name.value == AutomationTools.CLICK }
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, optedIn.args))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, output))
    }

    @Test fun unknownClickReadsThroughOriginalCallWithoutReplay() {
        port.action = AutomationActionStatus.ACTION_OUTCOME_UNKNOWN
        val args =
            refArgs(call(AutomationTools.CLICK), after = "snapshot")
        val output = execute(call(AutomationTools.CLICK).copy(args = args)) as ToolExecutorResult.Failed
        assertTrue(output.requiresReview)
        assertEquals(1, port.actions)
        assertTrue(port.observations > 0)
        assertTrue(output.detail.contains("Observed package fixture."))
        assertFalse(output.detail.contains("ScrollView"))
        assertTrue("effect is unknown" in output.detail)
    }

    @Test fun refusedUnknownActionObservationPreservesReasonAndReview() {
        port.action = AutomationActionStatus.ACTION_OUTCOME_UNKNOWN
        port.result = port.result.copy(status = AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED)
        val args = refArgs(call(AutomationTools.CLICK))
        val result = execute(call(AutomationTools.CLICK).copy(args = args)) as ToolExecutorResult.Failed
        assertEquals(1, port.actions)
        assertTrue(result.requiresReview)
        assertFalse(result.sideEffectFree)
        assertTrue("TARGET_NOT_ALLOWLISTED" in result.detail)
        assertFalse("fixture" in result.detail)
    }

    @Test fun lostFillReceiptObservesFieldWithoutDisclosingTextOrInferringSubmission() {
        val call = call(AutomationTools.SET_TEXT)
        val snapshot = requireNotNull(port.result.snapshot)
        val node = snapshot.nodes.single().copy(text = "Hello", editable = true, isShowingHintText = false)
        port.result = port.result.copy(snapshot = snapshot.copy(nodes = listOf(node)))
        port.action = AutomationActionStatus.ACTION_OUTCOME_UNKNOWN
        val result = execute(call) as ToolExecutorResult.Failed
        assertSame(call, port.originalCall)
        assertEquals(1, port.actions)
        assertTrue(port.observations > 0)
        assertTrue(result.detail.contains("An observed editable field contains the requested value."))
        assertTrue(result.detail.contains("effect is unknown"))
        assertFalse(result.detail.contains("Hello"))
        assertTrue(result.requiresReview)
        assertFalse(result.sideEffectFree)
    }

    @Test fun lostReceiptAfterCancellationDoesNotReadOrLoseOriginalEffectTruth() {
        var stopped = false
        port.action = AutomationActionStatus.ACTION_OUTCOME_UNKNOWN
        port.afterAction = { stopped = true }
        val signal =
            object : CancelSignal {
                override fun isCancelled() = stopped
            }
        val result = execute(call(AutomationTools.SET_TEXT, signal)) as ToolExecutorResult.Failed
        assertTrue(result.requiresReview)
        assertTrue(result.detail.contains("SKIPPED_CANCELLED"))
        assertEquals(0, port.observations)
        assertEquals(1, port.actions)
    }

    @Test fun optedInClickRetainsCancellationScopeAndIncompleteEvidenceBoundaries() {
        for (scenario in listOf("cancelled", "revoked", "changing", "oversized")) {
            val local = ObservationPort()
            var cancelled = false
            var revision = 0
            val original = requireNotNull(local.result.snapshot)
            when (scenario) {
                "cancelled" -> {
                    local.afterAction = { cancelled = true }
                }

                "revoked" -> {
                    local.afterAction = {
                        local.result = AutomationSnapshotResult(AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED)
                    }
                }

                "changing" -> {
                    local.beforeRead = {
                        val nodes = original.nodes.map { it.copy(text = "state-${revision++}") }
                        local.result = local.result.copy(snapshot = original.copy(nodes = nodes))
                    }
                }

                "oversized" -> {
                    val nodes = (1..100).map { original.nodes.single().copy(token = "fresh-$it") }
                    local.result = local.result.copy(snapshot = original.copy(nodes = nodes))
                }
            }
            val cancel =
                object : CancelSignal {
                    override fun isCancelled() = cancelled
                }
            val args =
                refArgs(call(AutomationTools.CLICK), after = "snapshot")
            val call = call(AutomationTools.CLICK, cancel).copy(args = args)
            val result =
                AutomationTools(local)
                    .executor(AutomationTools.CLICK)
                    .execute(call) as ToolExecutorResult.Completed
            val output = result.output.jsonObject
            assertEquals(1, local.actions)
            assertEquals("UNVERIFIED", output.getValue("effectStatus").jsonPrimitive.content)
            val expected =
                when (scenario) {
                    "cancelled" -> "SKIPPED_CANCELLED"
                    "revoked" -> "UNAVAILABLE"
                    "changing" -> "UNSETTLED"
                    else -> "ATTACHED"
                }
            assertEquals(expected, output.getValue("observationStatus").jsonPrimitive.content)
            if (scenario in setOf("cancelled", "revoked")) {
                assertFalse(output["observation"]?.jsonObject?.containsKey("nodes") == true)
            } else if (scenario == "oversized") {
                val observation = output.getValue("observation").jsonObject
                assertEquals("true", observation.getValue("truncated").jsonPrimitive.content)
            }
        }
    }

    @Test fun selectorClickCanReturnFreshStateWithoutAnotherModelRound() {
        val snapshot = requireNotNull(port.result.snapshot)
        port.result =
            port.result.copy(snapshot = snapshot.copy(nodes = snapshot.nodes.map { it.copy(clickable = true) }))
        val args = Json.parseToJsonElement("""{"target":{"selector":{"text":"Form"}},"after":"snapshot"}""").jsonObject
        val call = call(AutomationTools.CLICK).copy(args = args)
        val output = completed(call)
        assertEquals("ATTACHED", output.getValue("observationStatus").jsonPrimitive.content)
        assertEquals(1, port.actions)
        assertSame(call, port.originalCall)
    }

    @Test fun fieldActionsReturnRequestedFreshStateThroughTheOriginalBoundPort() {
        for (name in listOf(AutomationTools.IME_ACTION, AutomationTools.SET_TEXT)) {
            val call = call(name)
            val output = completed(call)
            assertSame(call, port.originalCall)
            assertEquals("DISPATCHED", output.getValue("status").jsonPrimitive.content)
            assertEquals("UNVERIFIED", output.getValue("effectStatus").jsonPrimitive.content)
            assertEquals("ATTACHED", output.getValue("observationStatus").jsonPrimitive.content)
            val fresh =
                output
                    .getValue("observation")
                    .jsonObject
                    .getValue("nodes")
                    .jsonArray
            assertEquals(
                "fresh",
                fresh
                    .single()
                    .jsonObject
                    .getValue("token")
                    .jsonPrimitive.content,
            )
            val descriptor = tools.descriptors().single { it.name.value == name }
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, output))
        }
        assertEquals(2, port.actions)
        assertTrue("Each attached state must have repeated stable observations", port.observations >= 4)
    }

    @Test fun onlyUncertainActionsReadAndNoActionIsReplayed() {
        for (status in listOf(
            AutomationActionStatus.TOKEN_UNKNOWN,
            AutomationActionStatus.STALE_TOKEN,
            AutomationActionStatus.SENSITIVE_UI,
            AutomationActionStatus.ACTION_NOT_SUPPORTED,
            AutomationActionStatus.ACTION_FAILED,
            AutomationActionStatus.ACTION_OUTCOME_UNKNOWN,
        )) {
            val before = port.observations
            port.action = status
            val result = execute(call()) as ToolExecutorResult.Failed
            assertTrue(
                result.detail.startsWith(
                    if (status in
                        setOf(AutomationActionStatus.TOKEN_UNKNOWN, AutomationActionStatus.STALE_TOKEN)
                    ) {
                        "STALE_REF"
                    } else if (status ==
                        AutomationActionStatus.ACTION_OUTCOME_UNKNOWN
                    ) {
                        "OUTCOME_UNKNOWN"
                    } else {
                        status.name
                    },
                ),
            )
            val uncertain =
                status in setOf(AutomationActionStatus.ACTION_FAILED, AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
            assertEquals(uncertain, result.requiresReview)
            assertEquals(!uncertain, result.sideEffectFree)
            assertEquals(uncertain, port.observations > before)
        }
        assertEquals(6, port.actions)
    }

    @Test fun cancellationBeforeExecutionDoesNotDispatchOrRead() {
        val result =
            execute(
                call(
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled() = true
                        },
                ),
            ) as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertEquals(0, port.actions)
        assertEquals(0, port.observations)
    }

    @Test fun cancellationAfterAcknowledgementSkipsReadingWithoutErasingDispatch() {
        var cancelled = false
        port.afterAction = { cancelled = true }
        val output =
            completed(
                call(
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled() = cancelled
                        },
                ),
            )
        assertEquals("DISPATCHED", output.getValue("status").jsonPrimitive.content)
        assertEquals("SKIPPED_CANCELLED", output.getValue("observationStatus").jsonPrimitive.content)
        assertEquals(1, port.actions)
        assertEquals(0, port.observations)
    }

    @Test fun cancellationDuringReadingDoesNotPublishLateTokens() {
        var cancelled = false
        port.beforeRead = { cancelled = true }
        val output =
            completed(
                call(
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled() = cancelled
                        },
                ),
            )
        assertEquals("SKIPPED_CANCELLED", output.getValue("observationStatus").jsonPrimitive.content)
        assertFalse(output.containsKey("observation"))
        assertEquals(1, port.actions)
    }

    @Test fun anExpiredOptionalReadDoesNotEraseAnAlreadyKnownAcknowledgement() {
        val acknowledgement = AutomationActionResult(AutomationActionStatus.SUCCEEDED).toToolOutcome()
        val helper = AutomationPostActionObservation(port::snapshot, { error("Expired read must not encode") })
        val output =
            (
                helper.attach(
                    acknowledgement,
                    call(deadline = Instant.EPOCH),
                ) as ToolExecutorResult.Completed
            ).output.jsonObject
        assertEquals("DISPATCHED", output.getValue("status").jsonPrimitive.content)
        assertEquals("SKIPPED_DEADLINE", output.getValue("observationStatus").jsonPrimitive.content)
        assertEquals(0, port.observations)
    }

    @Test fun refusedReadPreservesItsScopeStatusWithoutGrantingPermission() {
        port.result =
            AutomationSnapshotResult(
                AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED,
                targetPackage = "other.app",
                pauseReason = AutomationPauseReason.TARGET_CHANGED,
            )
        val output = completed()
        assertEquals("DISPATCHED", output.getValue("status").jsonPrimitive.content)
        assertEquals("UNAVAILABLE", output.getValue("observationStatus").jsonPrimitive.content)
        val observation = output.getValue("observation").jsonObject
        assertEquals("TARGET_NOT_ALLOWLISTED", observation.getValue("status").jsonPrimitive.content)
        assertEquals("true", observation.getValue("requiresAuthorization").jsonPrimitive.content)
        assertFalse(observation.containsKey("nodes"))
        assertEquals(1, port.actions)
    }

    @Test fun readExceptionsCannotFabricateAStateOrRewriteTheKnownInput() {
        for (error in listOf(IllegalStateException("private diagnostic"), CancellationException("cancel"))) {
            port.beforeRead = { throw error }
            val output = completed()
            assertEquals("DISPATCHED", output.getValue("status").jsonPrimitive.content)
            assertEquals(
                if (error is CancellationException) "SKIPPED_CANCELLED" else "UNAVAILABLE",
                output.getValue("observationStatus").jsonPrimitive.content,
            )
            assertFalse(output.toString().contains("private diagnostic"))
            assertFalse(output.containsKey("observation"))
        }
        assertEquals(2, port.actions)
    }

    @Test fun oversizedObservationIsExplicitlyIncompleteAndRetainsFreshTokensOnly() {
        val original = requireNotNull(port.result.snapshot)
        port.result =
            port.result.copy(
                snapshot =
                    original.copy(
                        nodes =
                            (1..100).map {
                                original.nodes.single().copy(token = "fresh-$it", text = "界".repeat(2000))
                            },
                    ),
            )
        val observation = completed().getValue("observation").jsonObject
        val nodes = observation.getValue("nodes").jsonArray
        assertTrue(nodes.isNotEmpty())
        assertTrue(nodes.size < 32)
        assertTrue(nodes.toString().toByteArray(Charsets.UTF_8).size <= 12 * 1024 + 2)
        assertEquals("true", observation.getValue("truncated").jsonPrimitive.content)
        assertEquals(nodes.size.toString(), observation.getValue("returnedNodeCount").jsonPrimitive.content)
        assertEquals("100", observation.getValue("capturedNodeCount").jsonPrimitive.content)
        assertEquals(
            listOf("OUTPUT_LIMIT"),
            observation.getValue("truncationReasons").jsonArray.map {
                it.jsonPrimitive.content
            },
        )
        assertTrue(
            observation
                .getValue("recoveryHint")
                .jsonPrimitive.content
                .contains("mobile_find"),
        )
        assertFalse(observation.toString().contains("original"))
    }

    @Test fun nodeLimitMetadataMatchesTheActualPreviewAndPreservesCaptureFacts() {
        val original = requireNotNull(port.result.snapshot)
        for (count in listOf(32, 33, 75, 250)) {
            port.result =
                port.result.copy(
                    snapshot =
                        original.copy(
                            nodes =
                                (1..count).map { index ->
                                    original.nodes.single().copy(token = "fresh-$index", text = "Item $index")
                                },
                        ),
                )
            val output = completed()
            val observation = output.getValue("observation").jsonObject
            assertEquals(minOf(count, 32), observation.getValue("nodes").jsonArray.size)
            assertEquals(minOf(count, 32).toString(), observation.getValue("returnedNodeCount").jsonPrimitive.content)
            assertEquals(count.toString(), observation.getValue("capturedNodeCount").jsonPrimitive.content)
            assertEquals((count > 32).toString(), observation.getValue("truncated").jsonPrimitive.content)
            val reasons = if (count > 32) listOf("OUTPUT_LIMIT") else emptyList()
            assertEquals(
                reasons,
                observation.getValue("truncationReasons").jsonArray.map { it.jsonPrimitive.content },
            )
            if (count > 32) {
                assertTrue(
                    output
                        .getValue("nextObservation")
                        .jsonPrimitive.content
                        .contains("mobile_screen"),
                )
            }
            val schema = tools.descriptors().single { it.name.value == AutomationTools.SET_TEXT }.outputSchema
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, output))
        }
    }

    @Test fun previewLimitRetainsOriginalCollectionReasonsWithoutDuplicates() {
        val original = requireNotNull(port.result.snapshot)
        port.result =
            port.result.copy(
                snapshot =
                    original.copy(
                        nodes = (1..75).map { original.nodes.single().copy(token = "fresh-$it") },
                        truncated = true,
                        truncationReasons = setOf("NODE_LIMIT", "MISSING_CHILD", "OUTPUT_LIMIT"),
                    ),
            )
        val output = completed()
        val observation = output.getValue("observation").jsonObject
        assertEquals("UNSETTLED", output.getValue("observationStatus").jsonPrimitive.content)
        assertEquals("UNVERIFIED", output.getValue("effectStatus").jsonPrimitive.content)
        assertEquals("32", observation.getValue("returnedNodeCount").jsonPrimitive.content)
        assertEquals(
            listOf("NODE_LIMIT", "MISSING_CHILD", "OUTPUT_LIMIT"),
            observation.getValue("truncationReasons").jsonArray.map { it.jsonPrimitive.content },
        )
        val schema = tools.descriptors().single { it.name.value == AutomationTools.SET_TEXT }.outputSchema
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, output))
        assertEquals(1, port.actions)
    }

    @Test fun sourceTruncationRetainsBoundedFreshStateWithoutClaimingStability() {
        val snapshot = requireNotNull(port.result.snapshot)
        port.result = port.result.copy(snapshot = snapshot.copy(truncated = true))
        val output = completed()
        assertEquals("UNSETTLED", output.getValue("observationStatus").jsonPrimitive.content)
        assertEquals("UNVERIFIED", output.getValue("effectStatus").jsonPrimitive.content)
        val observation = output.getValue("observation").jsonObject
        assertEquals("true", observation.getValue("truncated").jsonPrimitive.content)
        assertEquals(1, observation.getValue("nodes").jsonArray.size)
        assertEquals(1, port.actions)
        assertEquals(1, port.observations)
        val schema = tools.descriptors().single { it.name.value == AutomationTools.SET_TEXT }.outputSchema
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, output))
    }

    @Test fun findAndWaitCanReturnOnlyFreshScrollableContainers() {
        val node = requireNotNull(port.result.snapshot).nodes.single()
        port.result =
            port.result.copy(
                snapshot =
                    port.result.snapshot!!.copy(
                        nodes = listOf(node, node.copy(token = "label", scrollable = false)),
                    ),
            )
        for (name in listOf(AutomationTools.FIND, AutomationTools.WAIT)) {
            val call =
                call(name).copy(
                    args =
                        Json
                            .parseToJsonElement(
                                if (name ==
                                    AutomationTools.FIND
                                ) {
                                    """{"selector":{"state":{"scrollable":true}}}"""
                                } else {
                                    """{"condition":"present","selector":{"state":{"scrollable":true}}}"""
                                },
                            ).jsonObject,
                )
            val output = completed(call)
            if (name == AutomationTools.WAIT) {
                assertEquals(
                    "1",
                    output
                        .getValue("evidence")
                        .jsonObject
                        .getValue("matches")
                        .jsonPrimitive.content,
                )
            } else {
                assertEquals(
                    "fresh",
                    output
                        .getValue("nodes")
                        .jsonArray
                        .single()
                        .jsonObject
                        .getValue("token")
                        .jsonPrimitive.content,
                )
            }
            val descriptor = tools.descriptors().single { it.name.value == name }
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, call.args))
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, output))
        }
        assertEquals(0, port.actions)
    }

    @Test fun refusedOrMalformedObservationsCannotPublishNodesOrClaimSuccess() {
        val original = port.result
        port.result = original.copy(status = AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED)
        val denied = completed()
        assertEquals("UNAVAILABLE", denied.getValue("observationStatus").jsonPrimitive.content)
        assertFalse(denied.getValue("observation").jsonObject.containsKey("nodes"))
        port.result = AutomationSnapshotResult(AutomationSnapshotStatus.SUCCESS)
        val malformed = completed()
        assertEquals("UNAVAILABLE", malformed.getValue("observationStatus").jsonPrimitive.content)
        assertFalse(malformed.containsKey("observation"))
    }

    @Test(expected = CancellationException::class)
    fun cancellationDuringTheOriginalActionStillPropagatesWithoutReading() {
        port.afterAction = { throw CancellationException("original action") }
        try {
            execute(call())
        } finally {
            assertEquals(0, port.observations)
        }
    }

    @Test fun unknownTokenRecoveryDoesNotClaimAWindowOrFilteringCause() {
        val failed =
            AutomationActionResult(
                AutomationActionStatus.TOKEN_UNKNOWN,
            ).toToolOutcome() as ToolExecutorResult.Failed
        assertTrue(failed.sideEffectFree)
        assertFalse(failed.requiresReview)
        assertTrue(failed.detail.contains("no action was dispatched"))
        assertTrue(failed.detail.contains("scrollable=true"))
        assertFalse(failed.detail.contains("filtered"))
    }
}

private class ObservationPort : AutomationToolPort {
    var originalCall: ExecutableToolCall? = null
    var actions = 0
    var observations = 0
    var action = AutomationActionStatus.SUCCEEDED
    var afterAction: () -> Unit = {}
    var beforeRead: () -> Unit = {}
    var result =
        AutomationSnapshotResult(
            AutomationSnapshotStatus.SUCCESS,
            AutomationSnapshot(
                "fixture",
                1,
                2,
                Instant.EPOCH,
                listOf(
                    AutomationSnapshotNode(
                        "fresh",
                        null,
                        0,
                        "ScrollView",
                        "Form",
                        null,
                        "form",
                        AutomationNodeBounds(0, 0, 100, 100),
                        false,
                        false,
                        false,
                        true,
                        true,
                    ),
                ),
                false,
            ),
        )

    override fun forCall(call: ExecutableToolCall): AutomationToolPort {
        originalCall = call
        return this
    }

    override fun snapshot(): AutomationSnapshotResult {
        observations++
        beforeRead()
        return result
    }

    override fun nodeAction(request: AutomationNodeActionRequest): AutomationActionResult {
        actions++
        afterAction()
        return AutomationActionResult(action)
    }

    override fun globalAction(action: AutomationGlobalAction) = error("No global actions expected")
}

internal fun refArgs(
    call: ExecutableToolCall,
    after: String? = null,
): JsonObject {
    val snapshot = requireNotNull(ObservationPort().result.snapshot)
    val clickable = snapshot.nodes.single().copy(clickable = true)
    val node = AutomationNodeRefs.publish(call, snapshot.copy(nodes = listOf(clickable)), listOf(clickable)).single()
    return kotlinx.serialization.json.buildJsonObject {
        put("target", kotlinx.serialization.json.buildJsonObject { put("ref", node.getValue("ref")) })
        after?.let { put("after", kotlinx.serialization.json.JsonPrimitive(it)) }
    }
}
