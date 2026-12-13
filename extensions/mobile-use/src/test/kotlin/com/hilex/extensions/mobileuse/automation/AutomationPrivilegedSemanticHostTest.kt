package com.hilex.extensions.mobileuse.automation

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.extensions.mobileuse.config.MobileUseTestConfiguration
import com.hilex.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AutomationPrivilegedSemanticHostTest {
    private val records = mutableMapOf<String, List<String>>()
    private val store = MobileUseTestConfiguration({ records[it].orEmpty() }, { k, v -> records[k] = v })
    private var grant = store.authorize("chat", setOf("com.example.app"), false)
    private var revoked = false
    private val call =
        ExecutableToolCall(
            "call",
            "mobile_screen",
            "6",
            JsonObject(emptyMap()),
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.now().plusSeconds(60),
            NoCancellation,
            "chat",
            "turn",
            authorizationScopeRef = grant.scope.toScopeRef(),
        )
    private val host = AutomationPrivilegedSemanticHost({ if (revoked) null else grant }, { "shizuku" })
    private val target =
        AutomationDisplayTarget(
            "com.example.app",
            7,
            0,
            100,
            100,
            0,
            AutomationNodeBounds(0, 0, 100, 100),
        )
    private val backend = Backend()

    @Test fun platformServiceRefusalIsNotMisreportedAsAnUnsupportedTree() {
        val token = requireNotNull(host.snapshot(call, backend).snapshot).nodes.single().token
        backend.observedFailure = "PRIVILEGED_SERVICE_UNAVAILABLE"
        val refused = host.snapshot(call, backend)
        assertEquals(AutomationSnapshotStatus.PRIVILEGED_SERVICE_UNAVAILABLE, refused.status)
        assertNull(refused.snapshot)
        assertEquals(
            AutomationActionStatus.STALE_TOKEN,
            host.action(call, AutomationNodeActionRequest(AutomationNodeAction.CLICK, token)).status,
        )
        assertEquals(0, backend.actions)
    }

    @Test fun displayPreflightAndScopedMissingTargetRetainTheirEvidence() {
        for (status in listOf(
            "BACKGROUND_DISPLAY_UNAVAILABLE",
            "BACKGROUND_DISPLAY_STALE",
            "BACKGROUND_BACKEND_UNAVAILABLE",
            "BACKGROUND_ANDROID_UNSUPPORTED",
        )) {
            backend.observedFailure = status
            assertEquals(status, host.snapshot(call, backend).status.name)
        }
        backend.observedFailure = "SCOPED_WINDOW_UNCONFIRMED"
        val missing = host.snapshot(call, backend)
        assertEquals(AutomationSnapshotStatus.TARGET_UNAVAILABLE, missing.status)
        assertEquals(AutomationDisplayIssue.SCOPED_WINDOW_UNCONFIRMED, missing.targetEvidence)
        assertNull(missing.snapshot)
        assertEquals(0, backend.actions)
    }

    @Test fun absentApplicationIsAMissingTargetAndCannotReusePreviousNodeTokens() {
        val token = requireNotNull(host.snapshot(call, backend).snapshot).nodes.single().token
        backend.observed = null
        assertEquals(AutomationSnapshotStatus.TARGET_UNAVAILABLE, host.snapshot(call, backend).status)
        assertEquals(
            AutomationActionStatus.STALE_TOKEN,
            host.action(call, AutomationNodeActionRequest(AutomationNodeAction.CLICK, token)).status,
        )
        assertEquals(0, backend.actions)
    }

    @Test fun treeBlindTargetDoesNotInventSemanticNodesOrRetainOldTokens() {
        val token = requireNotNull(host.snapshot(call, backend).snapshot).nodes.single().token
        backend.observed = target.copy(displayId = 7, displaySession = "owned", semanticAvailable = false, taskId = 42)
        val snapshot = host.snapshot(call, backend)
        assertEquals(AutomationSnapshotStatus.UNSUPPORTED_UI, snapshot.status)
        assertNull(snapshot.snapshot)
        assertEquals(
            AutomationActionStatus.STALE_TOKEN,
            host.action(call, AutomationNodeActionRequest(AutomationNodeAction.CLICK, token)).status,
        )
    }

    @Test fun aNewTurnInTheSameConversationCannotUseThePreviousTurnToken() {
        val node = requireNotNull(host.snapshot(call, backend).snapshot).nodes.single()
        val action = AutomationNodeActionRequest(AutomationNodeAction.CLICK, node.token)
        assertEquals(
            AutomationActionStatus.NO_ACTIVE_SESSION,
            host.action(call.copy(turnId = "next-turn"), action).status,
        )
        assertEquals(0, backend.actions)
    }

    @Test fun freshSnapshotPublishesNodeContentWithinTheAuthorizedWindow() {
        backend.publishedTarget = target
        val result = host.snapshot(call, backend)
        assertEquals(AutomationSnapshotStatus.SUCCESS, result.status)
        assertEquals(
            "Install",
            result.snapshot!!
                .nodes
                .single()
                .text,
        )
    }

    @Test fun freshSnapshotRejectsChangedWindowGeometryOrApplication() {
        for (changed in listOf(
            target.copy(windowId = 8),
            target.copy(packageName = "other"),
            target.copy(displayId = 1),
            target.copy(rotation = 1),
            target.copy(width = 101),
            target.copy(bounds = target.bounds.copy(top = 1)),
        )) {
            backend.publishedTarget = changed
            val result = host.snapshot(call, backend)
            assertEquals(AutomationSnapshotStatus.TARGET_CHANGED, result.status)
            assertNull(result.snapshot)
        }
    }

    @Test fun unrelatedPageChangesDoNotInvalidateAnUnchangedNodeButTargetChangesDo() {
        val node =
            host
                .snapshot(call, backend)
                .snapshot!!
                .nodes
                .single()
        val request =
            AutomationDeviceRequest(
                AutomationDeviceOperation.NODE_ACTION,
                target,
                nodeAction = AutomationNodeActionRequest(AutomationNodeAction.CLICK, node.token),
                nodeFingerprint = node.privilegedFingerprint(),
            )
        assertTrue(privilegedSemanticNodeMatches(request, target, node))
        for (changed in listOf(
            node.copy(text = "Delete"),
            node.copy(enabled = false),
            node.copy(checked = true),
            node.copy(selected = true),
            node.copy(bounds = node.bounds.copy(top = 1)),
            node.copy(token = "other"),
        )) {
            assertFalse(privilegedSemanticNodeMatches(request, target, changed))
        }
        for (changed in listOf(
            target.copy(windowId = 8),
            target.copy(packageName = "other"),
            target.copy(rotation = 1),
            target.copy(bounds = target.bounds.copy(top = 1)),
        )) {
            assertFalse(privilegedSemanticNodeMatches(request, changed, node))
        }
        assertFalse(privilegedSemanticNodeMatches(request.copy(nodeFingerprint = null), target, node))
    }

    @Test fun clickDiagnosticsCompareCanonicalFieldsWithoutChangingAdmission() {
        val node = requireNotNull(host.snapshot(call, backend).snapshot).nodes.single()
        host.action(call, AutomationNodeActionRequest(AutomationNodeAction.CLICK, node.token))
        val request = requireNotNull(backend.lastRequest)
        val original = node.copy(token = requireNotNull(request.nodeAction).token)
        assertEquals("533b782b918c674fe4413746fa97a5ce", request.nodeFingerprint)
        assertEquals(emptyList<String>(), changedPrivilegedClickFields(request, original.copy(hintText = "")))
        val changed = original.copy(text = "private text", hintText = "private hint", checked = true, selected = true)
        assertEquals(listOf("text", "hintText", "checked", "selected"), changedPrivilegedClickFields(request, changed))
        assertFalse(
            privilegedSemanticNodeMatches(
                request.copy(clickFieldDigests = changed.privilegedClickFieldDigests()),
                target,
                changed,
            ),
        )
        assertTrue(privilegedSemanticNodeMatches(request.copy(clickFieldDigests = emptyList()), target, original))
        assertEquals(
            emptyList<String>(),
            changedPrivilegedClickFields(request.copy(clickFieldDigests = listOf(1L)), changed),
        )
    }

    @Test fun otherActionsKeepTheAggregateWithoutClickDiagnostics() {
        val node = requireNotNull(host.snapshot(call, backend).snapshot).nodes.single()
        host.action(call, AutomationNodeActionRequest(AutomationNodeAction.LONG_CLICK, node.token))
        val request = requireNotNull(backend.lastRequest)
        assertEquals(node.privilegedFingerprint(), request.nodeFingerprint)
        assertTrue(request.clickFieldDigests.isEmpty())
        val forged = request.copy(clickFieldDigests = node.privilegedClickFieldDigests())
        assertTrue(changedPrivilegedClickFields(forged, node.copy(text = "changed")).isEmpty())
    }

    @Test fun freshTokensBindBackendAndAreConsumedEvenForUnknownEffects() {
        val result = host.snapshot(call, backend)
        assertEquals("shizuku", result.backend)
        val token =
            result.snapshot!!
                .nodes
                .single()
                .token
        assertTrue(token.startsWith("p"))
        assertNotEquals("remote", token)
        val action = AutomationNodeActionRequest(AutomationNodeAction.CLICK, token)
        assertEquals(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN, host.action(call, action).status)
        assertEquals("remote", backend.lastRequest?.nodeAction?.token)
        assertEquals(AutomationActionStatus.STALE_TOKEN, host.action(call, action).status)
        assertEquals(1, backend.actions)
    }

    @Test fun crossConversationAndReplacementSnapshotsCannotReuseTokens() {
        val first =
            host
                .snapshot(call, backend)
                .snapshot!!
                .nodes
                .single()
                .token
        val second =
            host
                .snapshot(call, backend)
                .snapshot!!
                .nodes
                .single()
                .token
        assertNotEquals(first, second)
        assertEquals(
            AutomationActionStatus.STALE_TOKEN,
            host.action(call, AutomationNodeActionRequest(AutomationNodeAction.CLICK, first)).status,
        )
        val current = AutomationNodeActionRequest(AutomationNodeAction.CLICK, second)
        val other = call.copy(sessionId = "other")
        assertEquals(AutomationActionStatus.NO_ACTIVE_SESSION, host.action(other, current).status)
        assertEquals(0, backend.actions)
        assertEquals(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN, host.action(call, current).status)
        assertEquals(AutomationActionStatus.STALE_TOKEN, host.action(call, current).status)
        assertEquals(1, backend.actions)
    }

    @Test fun revokedGrantRetainsBackendReceiptForDispatchRefusals() {
        val refusals =
            listOf(AutomationActionStatus.ACTION_NOT_DISPATCHED, AutomationActionStatus.TEXT_SET_IME_NOT_DISPATCHED)
        for (status in refusals) {
            revoked = false
            val token = requireNotNull(host.snapshot(call, backend).snapshot).nodes.single().token
            backend.onAction = {
                revoked = true
                status
            }
            val request = AutomationNodeActionRequest(AutomationNodeAction.SET_TEXT, token, "example", submit = true)
            assertEquals(status, host.action(call, request).status)
        }
    }

    @Test fun revokedOrOutOfScopeObservationNeverPublishesNodes() {
        backend.afterSnapshot = { revoked = true }
        assertNull(host.snapshot(call, backend).snapshot)
        revoked = false
        backend.afterSnapshot = {}
        backend.observed = target.copy(packageName = "com.other.app")
        assertEquals(AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED, host.snapshot(call, backend).status)
    }

    @Test fun backendLossBeforeActionNeverFallsBackOrDispatches() {
        val token =
            host
                .snapshot(call, backend)
                .snapshot!!
                .nodes
                .single()
                .token
        backend.ready = false
        assertEquals(
            AutomationActionStatus.NO_ACTIVE_SESSION,
            host.action(call, AutomationNodeActionRequest(AutomationNodeAction.CLICK, token)).status,
        )
        assertEquals(0, backend.actions)
    }

    private inner class Backend : AutomationPrivilegedBackend {
        override val deviceOperations = AutomationDeviceOperation.entries.toSet()
        var observed: AutomationDisplayTarget? = target
        var observedFailure: String? = null
        var publishedTarget = target
        var ready = true
        var actions = 0
        var lastRequest: AutomationDeviceRequest? = null
        var afterSnapshot: () -> Unit = {}
        var onAction = { AutomationActionStatus.ACTION_OUTCOME_UNKNOWN }

        override fun state() = if (ready) AutomationBackendState.READY else AutomationBackendState.LOST

        override fun click(
            selector: AutomationPrivilegedSelector,
            allowed: (Int, Int, Int) -> Boolean,
            mayFinish: () -> Boolean,
        ): AutomationActionResult = error("must not switch to exact click")

        override fun device(
            request: AutomationDeviceRequest,
            allowed: () -> Boolean,
        ): AutomationDeviceReply {
            assertTrue(allowed())
            return when (request.operation) {
                AutomationDeviceOperation.OBSERVE -> {
                    observedFailure?.let { return AutomationDeviceReply(it) }
                    AutomationDeviceReply(if (observed == null) "TARGET_UNAVAILABLE" else "READY", observed)
                }

                AutomationDeviceOperation.SNAPSHOT -> {
                    afterSnapshot()
                    AutomationDeviceReply(
                        "SUCCESS",
                        publishedTarget,
                        snapshot =
                            AutomationSnapshotResult(
                                AutomationSnapshotStatus.SUCCESS,
                                AutomationSnapshot(
                                    target.packageName,
                                    7,
                                    0,
                                    Instant.now(),
                                    listOf(
                                        AutomationSnapshotNode(
                                            "remote",
                                            null,
                                            0,
                                            "Button",
                                            "Install",
                                            null,
                                            null,
                                            target.bounds,
                                            true,
                                            false,
                                            false,
                                            false,
                                            true,
                                        ),
                                    ),
                                    false,
                                ),
                            ),
                    )
                }

                AutomationDeviceOperation.NODE_ACTION -> {
                    assertEquals(32, request.nodeFingerprint?.length)
                    actions++
                    lastRequest = request
                    val status = onAction()
                    AutomationDeviceReply(status.name, action = AutomationActionResult(status))
                }

                else -> {
                    error("unexpected operation")
                }
            }
        }
    }
}
