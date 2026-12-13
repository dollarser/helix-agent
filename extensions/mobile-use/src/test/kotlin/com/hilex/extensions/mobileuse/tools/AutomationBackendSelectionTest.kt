package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationBackendSelection
import com.hilex.extensions.mobileuse.automation.AutomationBackendState
import com.hilex.extensions.mobileuse.automation.AutomationClickBackend
import com.hilex.extensions.mobileuse.automation.AutomationDeviceOperation
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationPrivilegedBackend
import com.hilex.extensions.mobileuse.automation.AutomationPrivilegedSelector
import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AutomationBackendSelectionTest {
    @Test fun onlyReadyGrantsQualifyAndRootWinsEveryCombination() {
        for ((root, adb, shizuku) in availabilityCombinations()) {
            val expected =
                when {
                    root == AutomationBackendState.READY -> AutomationClickBackend.ROOT
                    adb == AutomationBackendState.READY -> AutomationClickBackend.ADB
                    shizuku == AutomationBackendState.READY -> AutomationClickBackend.SHIZUKU
                    else -> AutomationClickBackend.ACCESSIBILITY
                }
            val computer = GrantBackend(adb)
            val selected = AutomationBackendSelection(GrantBackend(root), GrantBackend(shizuku)) { computer }
            assertEquals(
                expected,
                selected.preferred(AutomationDeviceOperation.OBSERVE) ?: AutomationClickBackend.ACCESSIBILITY,
            )
        }
    }

    private fun availabilityCombinations() =
        AutomationBackendState.entries.flatMap { root ->
            AutomationBackendState.entries.flatMap { adb ->
                AutomationBackendState.entries.map { shell -> Triple(root, adb, shell) }
            }
        }

    @Test fun autoChoosesTheHostSelectedBackendBeforeAnyAction() {
        val port = SelectionPort()
        for (choice in AutomationClickBackend.entries) {
            port.selected = choice
            val result = execute(port) as ToolExecutorResult.Completed
            assertEquals(choice.name.lowercase(), (result.output as JsonObject)["backend"]?.jsonPrimitive?.content)
        }
        assertEquals(listOf("root", "adb", "shizuku", "accessibility"), port.actions)
    }

    @Test fun optionalObservationDoesNotChangeTheSelectedPrivilegedClickRoute() {
        for (choice in listOf(
            AutomationClickBackend.ROOT,
            AutomationClickBackend.ADB,
            AutomationClickBackend.SHIZUKU,
        )) {
            val port = SelectionPort().apply { selected = choice }
            val result = execute(port, observeAfter = true) as ToolExecutorResult.Completed
            assertEquals(listOf(choice.name.lowercase()), port.actions)
            assertTrue(port.snapshots > 0)
            assertEquals("ATTACHED", (result.output as JsonObject)["observationStatus"]?.jsonPrimitive?.content)
        }
    }

    @Test fun unknownRootEffectNeverReplaysOnAnotherBackend() {
        val port = SelectionPort().apply { status = AutomationActionStatus.ACTION_OUTCOME_UNKNOWN }
        val result = execute(port) as ToolExecutorResult.Failed
        assertTrue(result.requiresReview)
        assertFalse(result.sideEffectFree)
        assertEquals(listOf("root"), port.actions)
        assertTrue(port.snapshots > 0)
    }

    @Test fun selectorRecoveryKeepsTheOriginalPrivilegedBackendWithoutRetry() {
        for (backend in listOf(
            AutomationClickBackend.ROOT,
            AutomationClickBackend.ADB,
            AutomationClickBackend.SHIZUKU,
        )) {
            for (refusal in listOf(AutomationActionStatus.TARGET_NOT_FOUND, AutomationActionStatus.TARGET_AMBIGUOUS)) {
                val port =
                    SelectionPort().apply {
                        selected = backend
                        status = refusal
                    }
                val failed = execute(port) as ToolExecutorResult.Failed
                assertTrue(
                    failed.detail.startsWith(
                        if (refusal ==
                            AutomationActionStatus.TARGET_NOT_FOUND
                        ) {
                            "NO_MATCH"
                        } else {
                            "AMBIGUOUS_TARGET"
                        },
                    ),
                )
                if (refusal == AutomationActionStatus.TARGET_NOT_FOUND) {
                    assertTrue(failed.detail.contains("IMMEDIATE_ZERO_MATCHES"))
                    val expected = mapOf("clickMatchReason" to JsonPrimitive("IMMEDIATE_ZERO_MATCHES"))
                    assertEquals(expected, failed.auditDetail)
                    assertFalse(failed.detail.contains("pollCount"))
                    assertFalse(failed.detail.contains("finalCaptureTruncated"))
                }
                assertTrue(failed.detail.contains("mobile_screen") || failed.detail.contains("mobile_find"))
                assertTrue(failed.sideEffectFree)
                assertFalse(failed.requiresReview)
                assertEquals(listOf(backend.name.lowercase()), port.actions)
                assertEquals(0, port.snapshots)
            }
        }
    }

    @Test fun rootDisappearingAfterSelectionFailsWithoutDowngrade() {
        val port = SelectionPort().apply { status = AutomationActionStatus.ROOT_UNAVAILABLE }
        val result = execute(port) as ToolExecutorResult.Failed
        assertTrue(result.sideEffectFree)
        assertEquals(listOf("root"), port.actions)
    }

    @Test fun backendOverrideIsRefusedAndAdditionalFiltersUseFreshObservation() {
        val port = SelectionPort()
        assertTrue(execute(port, mapOf("backend" to "shizuku")) is ToolExecutorResult.Failed)
        assertTrue(execute(port, mapOf("className" to "Button")) is ToolExecutorResult.Completed)
        assertEquals(listOf("accessibility"), port.actions)
    }

    @Test fun accessibilityFallbackStillChecksTheRequestedPackage() {
        val port = SelectionPort().apply { selected = AutomationClickBackend.ACCESSIBILITY }
        val result = execute(port, mapOf("package" to "com.other.app")) as ToolExecutorResult.Failed
        assertTrue(result.detail.startsWith("PACKAGE_MISMATCH"))
        assertTrue(result.sideEffectFree)
        assertTrue(port.actions.isEmpty())
    }

    private fun execute(
        port: SelectionPort,
        extra: Map<String, String> = emptyMap(),
        observeAfter: Boolean? = null,
    ): ToolExecutorResult {
        val fields =
            mapOf("package" to "com.example.target", "resourceId" to "android:id/button1", "text" to "Click") + extra
        return AutomationTools(port).executor(AutomationTools.CLICK).execute(
            ExecutableToolCall(
                "call",
                AutomationTools.CLICK,
                "1",
                JsonObject(
                    mapOf(
                        "target" to
                            JsonObject(mapOf("selector" to JsonObject(fields.mapValues { JsonPrimitive(it.value) }))),
                    ) +
                        (
                            observeAfter?.let { mapOf("after" to JsonPrimitive(if (it) "snapshot" else "none")) }
                                ?: emptyMap()
                        ),
                ),
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                NoCancellation,
            ),
        )
    }
}

private class SelectionPort : AutomationToolPort {
    var selected = AutomationClickBackend.ROOT
    var status = AutomationActionStatus.SUCCEEDED
    var snapshots = 0
    val actions = mutableListOf<String>()

    override fun preferredClickBackend() = selected

    override fun rootClick(selector: AutomationPrivilegedSelector) = record("root")

    override fun shizukuClick(selector: AutomationPrivilegedSelector) = record("shizuku")

    override fun adbClick(selector: AutomationPrivilegedSelector) = record("adb")

    override fun nodeAction(request: AutomationNodeActionRequest) = record("accessibility")

    override fun globalAction(action: AutomationGlobalAction): AutomationActionResult =
        error("Unexpected global action")

    override fun snapshot(): AutomationSnapshotResult {
        snapshots++
        return AutomationSnapshotResult(
            AutomationSnapshotStatus.SUCCESS,
            AutomationSnapshot(
                "com.example.target",
                1,
                1,
                Instant.now(),
                listOf(
                    AutomationSnapshotNode(
                        "fresh-token",
                        null,
                        0,
                        "Button",
                        "Click",
                        null,
                        "android:id/button1",
                        AutomationNodeBounds(0, 0, 100, 100),
                        true,
                        false,
                        false,
                        false,
                        true,
                    ),
                ),
                false,
            ),
        )
    }

    private fun record(backend: String): AutomationActionResult {
        actions += backend
        return AutomationActionResult(status)
    }
}

private class GrantBackend(
    private val availability: AutomationBackendState,
) : AutomationPrivilegedBackend {
    override val deviceOperations = AutomationDeviceOperation.entries.toSet()

    override fun state() = availability

    override fun click(
        selector: AutomationPrivilegedSelector,
        allowed: (Int, Int, Int) -> Boolean,
        mayFinish: () -> Boolean,
    ): AutomationActionResult = error("Selection cannot execute input")
}
