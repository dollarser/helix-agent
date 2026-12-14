package com.hilex.app.eval

import android.graphics.Bitmap
import android.util.Base64
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.ToolImageOmission
import com.hilex.provider.api.wire.WireRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Offline instrumentation: no account, transport, helper, or model calls. */
class OwnedVisualRequestProbeDeviceTest {
    @Test fun budgetOmissionRequiresBoundToolResultNotPromptText() {
        val notice = ToolImageOmission.IMAGE_BUDGET_EXCEEDED.notice
        val text = "[SUCCEEDED] {}\nDelivery facts: {\"callRef\":\"turn/local\"}" + notice
        val imageFunction = """{"name":"mobile_screen","arguments":"{\"view\":\"image\"}"}"""
        val assistant =
            Json.parseToJsonElement(
                """{"role":"assistant","tool_calls":[{"id":"wire","function":$imageFunction}]}""",
            )

        fun detect(
            role: String,
            id: String,
            content: String,
        ) = ownedToolImageOmissions(
            JsonArray(
                listOf(
                    assistant,
                    buildJsonObject {
                        put("role", role)
                        put("tool_call_id", id)
                        put("content", JsonPrimitive(content))
                    },
                ),
            ),
            "turn",
        )
        assertEquals(1, detect("tool", "wire", text).size)
        assertTrue(detect("user", "wire", text).isEmpty())
        assertTrue(detect("tool", "different", text).isEmpty())
        assertTrue(detect("tool", "wire", "$notice in ordinary text").isEmpty())
    }

    @Test fun lookupRequiresCompleteUniqueBoundPayload() {
        val payload =
            """{"source":"BUILT_IN","ownerId":"mobile-use","name":"mobile-workflow-abc",""" +
                """"instructions":"# 步骤\na\/b","trust":"untrusted"}"""
        val workflow = Json.parseToJsonElement(payload).jsonObject
        val trailer = """{"callRef":"turn/local","executorPayloadTruncated":false}"""

        fun delivered(
            body: String = payload,
            facts: String = trailer,
            id: String = "wire",
            duplicate: Boolean = false,
            tool: String = "skills_read",
        ): Boolean {
            val assistant =
                Json.parseToJsonElement(
                    """{"role":"assistant","tool_calls":[{"id":"wire","function":{"name":"$tool"}}]}""",
                )
            val result =
                buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", id)
                    put("content", "[SUCCEEDED] $body\nDelivery facts: $facts")
                }
            val messages = listOf(assistant, result) + listOfNotNull(result.takeIf { duplicate })
            val request = buildJsonObject { put("messages", JsonArray(messages)) }
            return lookupWireFacts(request, "wire", "turn/local", workflow).getBoolean("completeBoundResult")
        }
        assertTrue(delivered())
        assertFalse(delivered(payload.replace("# 步骤", "步骤")))
        assertFalse(delivered(payload.replace("mobile-workflow-abc", "android-ui-task")))
        assertFalse(delivered(payload.replace("digest", "other")))
        assertFalse(delivered(payload.replace("mobile-use", "other-owner")))
        assertFalse(delivered(payload.replace("BUILT_IN", "PROJECT")))
        assertFalse(delivered(payload.replace("untrusted", "built-in")))
        assertFalse(delivered(tool = "read"))
        assertFalse(delivered("{}", trailer.dropLast(1) + ",\"copy\":$payload}"))
        assertFalse(delivered(id = "other"))
        assertFalse(delivered(duplicate = true))
        assertFalse(delivered(facts = trailer.replace("turn/local", "other/local")))
        assertFalse(delivered(facts = trailer.replace("false", "true")))
        assertFalse(delivered(payload.dropLast(5)))
        assertFalse(delivered(payload.dropLast(1) + ",\"truncated\":true}"))
    }

    @Test fun reviewTextRequiresExpectedMessageAndRole() {
        val refs = org.json.JSONArray("""[["u","u"],["other","a"],["answer","a"],["review","s"]]""")

        fun message(
            role: String,
            text: String,
        ) = buildJsonObject {
            put("role", role)
            put("content", text)
        }
        val messages =
            listOf(
                message("system", "review"),
                message("user", "answer"),
                message("assistant", "other"),
                message("assistant", "answer"),
                message("system", "review"),
            )
        assertTrue(exactReviewMessage(messages, refs, "answer", "assistant", "answer"))
        assertTrue(exactReviewMessage(messages, refs, "review", "system", "review"))
        assertFalse(exactReviewMessage(messages, refs, "other", "assistant", "answer"))
        assertFalse(exactReviewMessage(messages.dropLast(1), refs, "review", "system", "review"))
        assertFalse(exactReviewMessage(messages, refs, "absent", "assistant", "answer"))
        assertFalse(exactReviewMessage(messages, refs, "answer", "assistant", "ans"))
    }

    @Test fun observationVersionRequiresVisibleNodeInBoundResult() {
        val version = "1.2.3"
        val ref = "turn/local"

        fun inspect(
            value: String = version,
            id: String = "wire",
            callRef: String = ref,
            visible: Boolean = true,
            duplicate: Boolean = false,
            tool: String = "mobile_screen",
            attached: Boolean = false,
        ): Boolean {
            val function = """{"name":"$tool","arguments":"1.2.3"}"""
            val assistant =
                Json
                    .parseToJsonElement(
                        """{"role":"assistant","tool_calls":[{"id":"wire","function":$function}]}""",
                    ).jsonObject

            val observation = """{"hint":"1.2.3","nodes":[{"text":"Chrome $value","visibleToUser":$visible}]}"""
            val payload = if (attached) """{"observation":$observation}""" else observation
            val delivery = """{"callRef":"$callRef","copy":"1.2.3"}"""
            val result =
                buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", id)
                    put("content", "[SUCCEEDED] $payload\nDelivery facts: $delivery")
                }
            val messages = listOf(assistant, result) + listOfNotNull(result.takeIf { duplicate })
            return boundObservationVersion(messages, JsonPrimitive("wire"), tool, ref, version)
        }
        assertTrue(inspect())
        assertTrue(inspect(tool = "mobile_wait", attached = true))
        assertFalse(inspect(tool = "mobile_wait"))
        assertTrue(inspect(tool = "mobile_set_text", attached = true))
        assertFalse(inspect(tool = "mobile_set_text"))
        assertFalse(inspect(tool = "mobile_set_text", attached = true, visible = false))
        assertFalse(inspect("1.2.30"))
        assertFalse(inspect("1.2.3.4"))
        assertFalse(inspect(id = "other"))
        assertFalse(inspect(callRef = "other/local"))
        assertFalse(inspect(visible = false))
        assertFalse(inspect(duplicate = true))
    }

    @Test fun decodableImageCountsButSemanticTextDoesNot() {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream()
        try {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
        } finally {
            bitmap.recycle()
        }
        val encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        assertEquals(1, ownedVisualImageCount(messages("data:image/png;base64,$encoded")))
        val output =
            Json
                .parseToJsonElement(
                    """{"input":[{"type":"function_call_output","call_id":"screen","output":[
                {"type":"input_text","text":"result"},
                {"type":"input_image","image_url":"data:image/png;base64,$encoded"}]}]}""",
                ).jsonObject
        assertEquals(1, ownedVisualImageCount(observedMessages(output)))
        val text = buildJsonObject { put("content", "image tokens=512; pixelsAttached=true; PURPLE") }
        assertEquals(0, ownedVisualImageCount(JsonArray(listOf(text))))
    }

    @Test fun pathsAndInvalidImageBytesCannotBeTransportImages() {
        listOf("/private/screenshot.png", "https://example.com/image.png", "data:image/png;base64,bm90LWltYWdl")
            .forEach { assertTrue(runCatching { ownedVisualImageCount(messages(it)) }.isFailure) }
    }

    @Test fun acceptanceRequiresOwnedDelegatedImageAndSuccessfulResponseTogether() {
        fun row(
            images: Int,
            status: Int?,
            owned: Boolean = true,
            delegated: Boolean = true,
        ) = buildJsonObject {
            put("ownedPromptPresent", owned)
            put("originalRequestDelegated", delegated)
            put("encodedDecodableImages", images)
            put("responseStatus", status)
        }
        assertTrue(acceptedVisualRequest(listOf(row(1, 200))))
        assertFalse(acceptedVisualRequest(emptyList()))
        assertFalse(acceptedVisualRequest(listOf(row(0, 200))))
        assertFalse(acceptedVisualRequest(listOf(row(1, null))))
        assertFalse(acceptedVisualRequest(listOf(row(1, 500))))
        assertFalse(acceptedVisualRequest(listOf(row(1, 200, owned = false))))
        assertFalse(acceptedVisualRequest(listOf(row(1, 200, delegated = false))))
        assertFalse(acceptedVisualRequest(listOf(row(0, 200), row(1, 500))))
    }

    @Test fun ownershipRequiresThisNonceInUserInputAndTheConfiguredModel() {
        fun body(
            marker: String,
            role: String,
            model: String,
        ) = buildJsonObject {
            put("model", model)
            put(
                "messages",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("role", role)
                            put("content", "owned request $marker")
                        },
                    ),
                ),
            )
        }
        val model = BuiltInModel.MODEL_ID
        assertTrue(isOwnedVisualRequest(body("nonce-a", "user", model), "nonce-a"))
        assertFalse(isOwnedVisualRequest(body("nonce-b", "user", model), "nonce-a"))
        assertFalse(isOwnedVisualRequest(body("nonce-a", "tool", model), "nonce-a"))
        assertFalse(isOwnedVisualRequest(body("nonce-a", "user", "other-model"), "nonce-a"))
    }

    @Test fun closedGateStillPassesOtherRequestsThroughWithoutObservation() {
        val body =
            buildJsonObject {
                put("model", BuiltInModel.MODEL_ID)
                put(
                    "input",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("type", "message")
                                put("role", "user")
                                put("content", "owned nonce-a")
                            },
                        ),
                    ),
                )
            }.toString().toByteArray()
        val request =
            WireRequest(
                "POST",
                BuiltInModel.RESPONSES_URL,
                emptyMap(),
                body,
            )
        assertEquals(null, ownedVisualRequestBody(request, "nonce-b", closed = false))
        assertEquals(null, ownedVisualRequestBody(request, "nonce-b", closed = true))
        assertTrue(ownedVisualRequestBody(request, "nonce-a", closed = false) != null)
        assertTrue(runCatching { ownedVisualRequestBody(request, "nonce-a", closed = true) }.isFailure)
        assertTrue(body.contentEquals(request.body))
        val wrongRoute = WireRequest("POST", BuiltInModel.GENERATION_URL, emptyMap(), body)
        assertEquals(null, ownedVisualRequestBody(wrongRoute, "nonce-a", closed = true))
        val malformed = WireRequest("POST", request.url, emptyMap(), "not-json".toByteArray())
        assertEquals(null, ownedVisualRequestBody(malformed, "nonce-a", closed = true))
        val catalog = WireRequest("GET", BuiltInModel.CATALOG_URL, emptyMap(), null)
        assertEquals(null, ownedVisualRequestBody(catalog, "nonce-a", closed = true))
    }

    private fun messages(url: String): JsonArray {
        val image =
            buildJsonObject {
                put("type", "image_url")
                put("image_url", buildJsonObject { put("url", url) })
            }
        return JsonArray(listOf(buildJsonObject { put("content", JsonArray(listOf(image))) }))
    }
}
