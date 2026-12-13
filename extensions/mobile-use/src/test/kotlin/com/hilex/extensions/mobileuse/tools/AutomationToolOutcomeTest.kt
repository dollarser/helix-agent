package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.PrivilegedClickReason
import com.hilex.extensions.mobileuse.automation.PrivilegedClickStage
import com.hilex.extensions.mobileuse.automation.PrivilegedGestureReason
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationToolOutcomeTest {
    @Test fun gestureWindowEvidenceOnlyChangesFailureAuditAndPreservesPartialEffects() {
        for ((status, phase) in listOf(
            AutomationActionStatus.TARGET_CHANGED to "BEFORE_FIRST_DOWN",
            AutomationActionStatus.GESTURE_OCCLUDED to "BEFORE_FIRST_DOWN",
            AutomationActionStatus.ACTION_OUTCOME_UNKNOWN to "DURING_INPUT",
        )) {
            val baseline =
                AutomationActionResult(
                    status,
                ).toToolOutcome(coordinateAction = true) as ToolExecutorResult.Failed
            for (reason in PrivilegedGestureReason.entries) {
                val action = AutomationActionResult(status, privilegedGestureReason = reason)
                val result = action.toToolOutcome(coordinateAction = true) as ToolExecutorResult.Failed
                assertEquals(baseline, result.copy(auditDetail = null))
                assertEquals(phase == "BEFORE_FIRST_DOWN", result.sideEffectFree)
                assertEquals(phase == "DURING_INPUT", result.requiresReview)
                assertEquals(
                    JsonObject(
                        mapOf(
                            "privilegedGestureReason" to JsonPrimitive(reason.name),
                            "privilegedGesturePhase" to JsonPrimitive(phase),
                        ),
                    ),
                    result.auditDetail,
                )
            }
        }
    }

    @Test fun privilegedClickDiagnosticsOnlyChangeFailureAuditMetadata() {
        val fingerprint = "NODE_FINGERPRINT:bounds,contentDescription"
        val status = AutomationActionStatus.STALE_TOKEN
        val baseline = AutomationActionResult(status).toToolOutcome() as ToolExecutorResult.Failed
        for (raw in PrivilegedClickStage.entries.map { it.name } + fingerprint) {
            val reason = requireNotNull(PrivilegedClickReason.parse(raw))
            val result = AutomationActionResult(status, reason).toToolOutcome() as ToolExecutorResult.Failed
            assertEquals(baseline, result.copy(auditDetail = null))
            assertEquals(JsonObject(mapOf("privilegedClickReason" to JsonPrimitive(raw))), result.auditDetail)
            assertEquals(
                AutomationActionResult(AutomationActionStatus.SUCCEEDED).toToolOutcome(),
                AutomationActionResult(AutomationActionStatus.SUCCEEDED, reason).toToolOutcome(),
            )
        }
    }

    @Test fun malformedOrUnrecognizedClickDiagnosticsAreDroppedInFull() {
        val invalid =
            listOf(
                null,
                "",
                "OTHER",
                "NODE_FINGERPRINT:",
                "NODE_FINGERPRINT:text,",
                "NODE_FINGERPRINT:text,text",
                "NODE_FINGERPRINT:bounds,contentDescription=secret",
                "NODE_FINGERPRINT:unknownField",
                "NODE_FINGERPRINT:text\n",
                "DISPATCH_WINDOW:bounds",
                "SNAPSHOT_REFUSED".repeat(100),
            )
        for (raw in invalid) assertEquals(null, PrivilegedClickReason.parse(raw))
    }

    @Test fun disconnectedServiceExplainsUserControlledRecoveryWithoutReplay() {
        val result =
            AutomationActionResult(AutomationActionStatus.SERVICE_NOT_CONNECTED).toToolOutcome()
                as ToolExecutorResult.Failed
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertTrue(result.detail.contains("Helix System permissions"))
        assertTrue(result.detail.contains("in Android settings"))
        assertTrue(result.detail.contains("fresh observation"))
        assertTrue(result.detail.contains("do not replay"))
    }

    @Test fun coordinateStalenessRequiresDeviceFrameRatherThanSemanticToken() {
        val result =
            AutomationActionResult(AutomationActionStatus.STALE_TOKEN)
                .toToolOutcome(coordinateAction = true) as ToolExecutorResult.Failed
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertTrue(result.detail.contains("Call mobile_screen"))
        assertTrue(result.detail.contains("generation numbers are not coordinate frames"))
        assertTrue(result.detail.contains("consumes its frame"))
        assertFalse(result.detail.contains("mobile_click"))
    }

    @Test fun inaccessiblePlatformServicesExplainRootIdentityWithoutInventingAnInputEffect() {
        val result =
            AutomationActionResult(AutomationActionStatus.PRIVILEGED_SERVICE_UNAVAILABLE).toToolOutcome()
                as ToolExecutorResult.Failed
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertTrue(result.detail.contains("Root UID alone"))
        assertTrue(result.detail.contains("SELinux/service configuration"))
        assertTrue(result.detail.contains("reconnect and observe"))
    }

    @Test fun staleAndUnknownTokensOfferRecoveryWithoutInventingExpiryOrReplay() {
        for (status in listOf(AutomationActionStatus.STALE_TOKEN, AutomationActionStatus.TOKEN_UNKNOWN)) {
            val result = AutomationActionResult(status).toToolOutcome() as ToolExecutorResult.Failed
            assertTrue(result.sideEffectFree)
            assertFalse(result.requiresReview)
            assertTrue(result.detail.contains("mobile_click"))
        }
        val unknown =
            AutomationActionResult(
                AutomationActionStatus.TOKEN_UNKNOWN,
            ).toToolOutcome() as ToolExecutorResult.Failed
        assertTrue(unknown.detail.contains("does not prove time-based expiry"))
        val changed =
            AutomationActionResult(
                AutomationActionStatus.TARGET_CHANGED,
            ).toToolOutcome() as ToolExecutorResult.Failed
        assertTrue(changed.detail.contains("still needed"))
        assertTrue(changed.detail.contains("mobile_screen"))
        assertTrue(changed.sideEffectFree)
        assertFalse(changed.requiresReview)
    }

    @Test fun unsupportedActionExplainsRecoveryWithoutClaimingAFocusCause() {
        val result =
            AutomationActionResult(AutomationActionStatus.ACTION_NOT_SUPPORTED).toToolOutcome()
                as ToolExecutorResult.Failed
        assertTrue(result.detail.startsWith("ACTION_NOT_SUPPORTED:"))
        assertTrue(result.detail.contains("mobile_screen"))
        assertTrue(result.detail.contains("scrollable container"))
        assertTrue(result.detail.contains("mobile_screen(view=summary).systemActions"))
        assertTrue(result.detail.contains("use back to close the shade"))
        assertTrue(result.detail.contains("scrollDirections"))
        assertTrue(result.detail.contains("not finger motion"))
        assertFalse(result.detail.contains("focus"))
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
    }

    @Test fun uncertainActionsKeepReviewAndNeverSuggestReplay() {
        listOf(AutomationActionStatus.ACTION_FAILED, AutomationActionStatus.ACTION_OUTCOME_UNKNOWN).forEach { status ->
            val result = AutomationActionResult(status).toToolOutcome() as ToolExecutorResult.Failed
            assertTrue(result.detail.startsWith("${status.name}:"))
            assertEquals(status == AutomationActionStatus.ACTION_FAILED, "returned false" in result.detail)
            assertTrue("effect is unknown" in result.detail)
            assertTrue("Do not replay" in result.detail)
            assertFalse(result.sideEffectFree)
            assertTrue(result.requiresReview)
        }
    }

    @Test fun completedInputCannotClaimTargetAcceptanceOrBusinessSuccess() {
        val result = AutomationActionResult(AutomationActionStatus.SUCCEEDED).toToolOutcome()
        assertTrue(result is ToolExecutorResult.Completed)
        val output = (result as ToolExecutorResult.Completed).output.jsonObject
        assertEquals("DISPATCHED", output.getValue("status").jsonPrimitive.content)
        assertEquals("UNVERIFIED", output.getValue("effectStatus").jsonPrimitive.content)
        assertEquals("true", output.getValue("observationRequired").jsonPrimitive.content)
        assertFalse(output.containsKey("rejectionReason"))
        assertFalse(output.containsKey("touchFiltered"))
        assertTrue(
            output
                .getValue("actionHint")
                .jsonPrimitive.content.length <= 384,
        )
        for (backend in listOf(false, true)) {
            assertEquals(
                ToolSchemaValidation.Valid,
                ToolSchemaValidator.validate(automationActionOutputSchema(backend), output),
            )
        }
    }

    @Test fun schemasRejectFalseSuccessClaimsAndMissingEffectQualification() {
        val completed =
            AutomationActionResult(AutomationActionStatus.SUCCEEDED).toToolOutcome()
                as ToolExecutorResult.Completed
        val output = completed.output.jsonObject
        val invalid =
            listOf(
                JsonObject(output + ("status" to JsonPrimitive("SUCCEEDED"))),
                JsonObject(output + ("effectStatus" to JsonPrimitive("VERIFIED"))),
                JsonObject(output - "effectStatus"),
                JsonObject(output + ("observationRequired" to JsonPrimitive(false))),
                JsonObject(output + ("touchFiltered" to JsonPrimitive(true))),
            )
        invalid.forEach {
            assertTrue(ToolSchemaValidator.validate(automationActionOutputSchema(), it) is ToolSchemaValidation.Invalid)
        }
    }

    @Test fun knownRefusalsAndUncertainEffectsRetainTheirOriginalRecoveryTruth() {
        val uncertain =
            setOf(
                AutomationActionStatus.ACTION_FAILED,
                AutomationActionStatus.ACTION_OUTCOME_UNKNOWN,
                AutomationActionStatus.TEXT_SET_IME_UNKNOWN,
            )
        val dispatched =
            uncertain +
                setOf(
                    AutomationActionStatus.IME_ENTER_REJECTED,
                    AutomationActionStatus.TEXT_SET_IME_NOT_DISPATCHED,
                    AutomationActionStatus.TEXT_SET_IME_REJECTED,
                )
        AutomationActionStatus.entries.filter { it != AutomationActionStatus.SUCCEEDED }.forEach { status ->
            val result = AutomationActionResult(status).toToolOutcome()
            assertTrue("$status", result is ToolExecutorResult.Failed)
            val failed = result as ToolExecutorResult.Failed
            assertTrue(failed.detail.startsWith(status.name))
            assertEquals(status.name, status !in dispatched, failed.sideEffectFree)
            assertEquals(status.name, status in uncertain, failed.requiresReview)
        }
    }

    @Test fun localSensitiveRefusalDoesNotPretendToHaveAnAndroidFilteringReceipt() {
        val result =
            AutomationActionResult(AutomationActionStatus.SENSITIVE_UI).toToolOutcome()
                as ToolExecutorResult.Failed
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertTrue(result.detail.contains("Helix refused"))
        assertTrue(result.detail.contains("before dispatch"))
        assertFalse(result.detail.contains("Android filtered"))
    }
}
