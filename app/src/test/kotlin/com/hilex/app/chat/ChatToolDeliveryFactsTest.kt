package com.hilex.app.chat

import com.hilex.core.agent.SettledCall
import com.hilex.core.model.BoundToolResult
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolDispatchOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatToolDeliveryFactsTest {
    private val encoder = ChatToolMessageEncoder { _, _ -> "cancelled" }

    @Test fun directCaptureRequiresTypedRegistrationAndSuccessfulNativeScreenshot() {
        val capture =
            com.hilex.core.model
                .VisualArtifact("image", "a".repeat(64), "image/png", 3, 1, 1, true)
        val result = BoundToolResult("""{"registeredScreenCapture":true}""", Sha256("b".repeat(64)), false, 1, capture)

        fun draft(
            name: String,
            outcome: ToolDispatchOutcome,
            imageRequest: Boolean = name == "mobile_capture_series",
        ) = encoder.toolResultDraft(SettledCall("c", name, outcome, nativeScreenImageRequest = imageRequest))
        assertEquals(
            capture,
            draft("mobile_capture_series", ToolDispatchOutcome.Succeeded(result)).visualArtifacts.singleOrNull(),
        )
        val ordinary = capture.copy(registeredScreenCapture = false)
        assertEquals(
            ordinary,
            draft("browser_screenshot", ToolDispatchOutcome.Succeeded(result)).visualArtifacts.singleOrNull(),
        )
        val succeeded = ToolDispatchOutcome.Succeeded(result)
        assertEquals(capture, draft("mobile_screen", succeeded, true).visualArtifacts.single())
        assertEquals(ordinary, draft("mobile_screen", succeeded, false).visualArtifacts.single())
        val unmarked = ToolDispatchOutcome.Succeeded(result.copy(visualArtifact = ordinary))
        assertEquals(ordinary, draft("mobile_capture_series", unmarked).visualArtifacts.singleOrNull())
        val failure = ToolDispatchOutcome.ExecutionFailed(DispatchOutcomeCode.TOOL_FAILED, "failed", result = result)
        assertEquals(ordinary, draft("mobile_capture_series", failure).visualArtifacts.singleOrNull())
        val payloadOnly = ToolDispatchOutcome.Succeeded(result.copy(visualArtifact = null))
        assertEquals(null, draft("mobile_capture_series", payloadOnly).visualArtifacts.singleOrNull())
    }

    @Test fun requestPreviewOffsetsAlwaysAddressSavedUnicodeNotTheProducerProjection() {
        val saved = "😀".repeat(4000) + "actual saved tail"
        for (semantic in listOf("x".repeat(40_000), "y".repeat(8000))) {
            val result =
                BoundToolResult(
                    saved,
                    Sha256("a".repeat(64)),
                    false,
                    1,
                    modelContent = kotlinx.serialization.json.JsonPrimitive(semantic),
                )
            val draft =
                encoder.toolResultDraft(
                    SettledCall("wire", "future", ToolDispatchOutcome.Succeeded(result), "turn/local"),
                )
            val row =
                com.hilex.app.agent.ChatHistoryBuilder
                    .PersistedRow("turn", "TOOL", draft.kind, draft.content)
            val message =
                com.hilex.app.agent.ChatHistoryBuilder
                    .toModelMessagesStrict(listOf(row))
                    .single()
            val delivery = requireNotNull(message.toolTextDelivery)
            val prefix = saved.substring(0, saved.offsetByCodePoints(0, delivery.nextOffset))
            assertTrue(delivery.previewText.contains(prefix))
            assertFalse(delivery.previewText.contains(semantic.take(192)))
            assertEquals("turn/local", delivery.readReference)
            assertEquals(semantic.length > 32_768, delivery.inlineLimited)
            val suffix = ToolResultReadTool.page("turn/local", saved, delivery.nextOffset, maxCharacters = 8192)
            assertEquals(saved, prefix + suffix.getValue("content").jsonPrimitive.content)
            val forked =
                com.hilex.app.agent.ChatHistoryBuilder
                    .toModelMessagesStrict(
                        listOf(row.copy(turnId = null)),
                    ).single()
            assertEquals(null, forked.toolTextDelivery?.readReference)
        }
    }

    @Test fun orderedVisualsAndOmissionsComeOnlyFromHostMetadataEvenOnExecutionFailure() {
        val captures =
            listOf("first", "second").map {
                com.hilex.core.model
                    .VisualArtifact(it, "a".repeat(64), "image/png", 3, 1, 1, true)
            }
        val business = """{"inlineLimited":true,"mediaOmissions":["ATTACKER"],"visualArtifacts":["unverified"]}"""
        val result =
            BoundToolResult(
                business,
                Sha256("b".repeat(64)),
                false,
                1,
                visualArtifacts = captures,
                mediaOmissions = setOf(com.hilex.core.model.ToolMediaOmission.AUDIO_NOT_SUPPORTED),
            )
        for (outcome in listOf(
            ToolDispatchOutcome.Succeeded(result),
            ToolDispatchOutcome.ExecutionFailed(DispatchOutcomeCode.TOOL_FAILED, "failed", result = result),
        )) {
            val draft = encoder.toolResultDraft(SettledCall("c", "remote", outcome))
            assertEquals(captures.map { it.copy(registeredScreenCapture = false) }, draft.visualArtifacts)
            val row =
                com.hilex.app.agent.ChatHistoryBuilder
                    .PersistedRow("t", "TOOL", draft.kind, draft.content)
            val message =
                com.hilex.app.agent.ChatHistoryBuilder
                    .toModelMessagesStrict(listOf(row))
                    .single()
            assertEquals(result.mediaOmissions, message.toolMediaOmissions)
            assertEquals(null, message.toolTextPreview)
        }
    }

    @Test fun declaredFailureRetainsStructuredOutputInModelHistory() {
        val payload = """{"blocks":[{"text":"use another value"}],"structuredContent":{"retry":false}}"""
        val failure =
            ToolDispatchOutcome.ExecutionFailed(
                DispatchOutcomeCode.TOOL_FAILED,
                "Tool returned a failure result",
                result = BoundToolResult(payload, Sha256("a".repeat(64)), false, 1),
            )
        val draft = encoder.toolResultDraft(SettledCall("call", "remote", failure, "t/c"))
        val body = Json.parseToJsonElement(draft.content).jsonObject
        assertEquals("TOOL_FAILED", body.getValue("status").jsonPrimitive.content)
        val summary = Json.parseToJsonElement(body.getValue("summary").jsonPrimitive.content).jsonObject
        assertEquals(Json.parseToJsonElement(payload), summary["output"])
        assertEquals("false", body.getValue("requiresReview").jsonPrimitive.content)
    }

    @Test fun modelHistoryOmitsAuditHashButRetainsFileVersionAndDeliveryTruth() {
        val result = BoundToolResult("""{"sha256":"file-version","text":"body"}""", Sha256("a".repeat(64)), true, 1)
        val draft = encoder.toolResultDraft(SettledCall("wire", "read", ToolDispatchOutcome.Succeeded(result), "t/c"))
        assertTrue(draft.content.contains("executorOutputHash"))
        val history =
            com.hilex.app.agent.ChatHistoryBuilder
                .toModelMessagesStrict(
                    listOf(
                        com.hilex.app.agent.ChatHistoryBuilder
                            .PersistedRow("t", "TOOL", draft.kind, draft.content),
                    ),
                ).single()
                .text
        assertFalse(history.contains("executorOutputHash"))
        assertTrue(history.contains("file-version"))
        assertTrue(history.contains("\"executorPayloadTruncated\":true"))
        assertTrue(history.contains("\"callRef\":\"t/c\""))
    }

    @Test fun savedResultAndSeparateLogIdentitySurviveTheModelHistoryPath() {
        val page = ToolResultReadTool.page("original/call", "{\"exitCode\":7}", 0, "bash", logAvailable = true)
        val result = BoundToolResult(page.toString(), Sha256("b".repeat(64)), false, 1)
        val draft =
            encoder.toolResultDraft(
                SettledCall("reader", ToolResultReadTool.NAME, ToolDispatchOutcome.Succeeded(result), "current/reader"),
            )
        val history =
            com.hilex.app.agent.ChatHistoryBuilder
                .toModelMessagesStrict(
                    listOf(
                        com.hilex.app.agent.ChatHistoryBuilder
                            .PersistedRow("current", "TOOL", draft.kind, draft.content),
                    ),
                ).single()
                .text
        assertTrue(history.contains("\"contentKind\":\"tool_result\""))
        assertTrue(history.contains("\"paginationScope\":\"result_body\""))
        assertTrue(history.contains("\"stderr\":\"absent_from_result_body\""))
        assertTrue(history.contains("\"logRef\":\"original/call\""))
        assertTrue(history.contains("\"logReadTool\":\"code_linux_job_read_log\""))
        assertTrue(history.contains("\"exitCode\":7"))
    }

    @Test fun logHandlesAreIndependentOfResultReaderAndRequireAnExecutedCall() {
        val failure = ToolDispatchOutcome.ExecutionFailed(DispatchOutcomeCode.TOOL_FAILED, "no output")
        val call = SettledCall("wire", "bash", failure, "turn/local-call")
        for (available in listOf(false, true)) {
            val draft = encoder.toolResultDraft(call, logAvailable = available)
            val body = Json.parseToJsonElement(draft.content).jsonObject
            assertEquals(available, "logReadTool" in body)
            assertEquals(if (available) "turn/local-call" else null, body["logRef"]?.jsonPrimitive?.content)
            assertEquals("turn/local-call", body.getValue("callRef").jsonPrimitive.content)
        }
        val denied = ToolDispatchOutcome.Denied(DispatchOutcomeCode.POLICY_DENIED, "denied")
        for (outcome in listOf(denied, ToolDispatchOutcome.Cancelled)) {
            val draft = encoder.toolResultDraft(call.copy(outcome = outcome), logAvailable = true)
            val body = Json.parseToJsonElement(draft.content).jsonObject
            assertFalse("logRef" in body)
            assertFalse("logReadTool" in body)
        }
    }

    @Test fun failedActionDeliversEffectTruthAndLocalIdentityWithoutAFalseResultReaderHandle() {
        val failure =
            ToolDispatchOutcome.ExecutionFailed(
                DispatchOutcomeCode.TIMEOUT,
                "response lost",
                sideEffectFree = false,
                requiresReview = true,
            )
        val message = encoder.toolResultDraft(SettledCall("wire-call", "device_share_text", failure, "turn/local-call"))
        val content = Json.parseToJsonElement(message.content).jsonObject
        assertEquals("TIMEOUT", content.getValue("status").jsonPrimitive.content)
        assertEquals("false", content.getValue("sideEffectFree").jsonPrimitive.content)
        assertEquals("true", content.getValue("requiresReview").jsonPrimitive.content)
        assertEquals("turn/local-call", content.getValue("callRef").jsonPrimitive.content)
        assertFalse(content.containsKey("resultRef"))
    }

    @Test fun anEarlierExecutorCutIsReportedSeparatelyFromModelPreviewTruncation() {
        val result = BoundToolResult("partial saved payload", Sha256("a".repeat(64)), true, 1)
        val message = encoder.toolResultDraft(SettledCall("wire", "read", ToolDispatchOutcome.Succeeded(result), "t/c"))
        val content = Json.parseToJsonElement(message.content).jsonObject
        assertEquals("true", content.getValue("executorPayloadTruncated").jsonPrimitive.content)
        assertEquals("a".repeat(64), content.getValue("executorOutputHash").jsonPrimitive.content)
    }
}
