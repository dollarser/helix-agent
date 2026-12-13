package com.hilex.app.chat

import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolModelResultTest {
    @Test fun savedResultReaderDefaultsFirstPageOffsetAndRejectsFileParameters() {
        val input =
            kotlinx.serialization.json.buildJsonObject {
                put("resultRef", kotlinx.serialization.json.JsonPrimitive("turn/call"))
            }
        assertEquals(0, ToolResultReadTool.requestedOffset(input))
        assertEquals(
            com.hilex.tools.framework.ToolSchemaValidation.Valid,
            com.hilex.tools.framework.ToolSchemaValidator
                .validate(ToolResultReadTool.descriptor.inputSchema, input),
        )
        val wrong =
            kotlinx.serialization.json.buildJsonObject {
                put("path", kotlinx.serialization.json.JsonPrimitive("scope:ws:note.txt"))
            }
        assertTrue(
            com.hilex.tools.framework.ToolSchemaValidator
                .validate(ToolResultReadTool.descriptor.inputSchema, wrong)
                is com.hilex.tools.framework.ToolSchemaValidation.Invalid,
        )
        for (offset in listOf(
            kotlinx.serialization.json.JsonPrimitive(-1),
            kotlinx.serialization.json.JsonPrimitive(0.5),
            kotlinx.serialization.json.JsonPrimitive(2147483648L),
        )) {
            val args = kotlinx.serialization.json.JsonObject(input + ("offset" to offset))
            assertTrue(
                com.hilex.tools.framework.ToolSchemaValidator
                    .validate(ToolResultReadTool.descriptor.inputSchema, args)
                    is com.hilex.tools.framework.ToolSchemaValidation.Invalid,
            )
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                ToolResultReadTool.requestedOffset(args)
            }
        }
    }

    @Test fun savedResultWindowCapsPositiveIntegersAndDefaultsOnlyWhenOmitted() {
        val schema = ToolResultReadTool.descriptor.inputSchema

        fun args(value: String) = Json.parseToJsonElement("""{"resultRef":"t/c","maxCharacters":$value}""").jsonObject
        assertEquals(8192, ToolResultReadTool.requestedMaxCharacters(Json.parseToJsonElement("{}").jsonObject))
        for ((token, expected) in listOf("2.0" to 2, "8192" to 8192, "8193" to 8192, "1e30" to 8192)) {
            val input = args(token)
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, input))
            assertEquals(expected, ToolResultReadTool.requestedMaxCharacters(input))
        }
        for (token in listOf("0", "-1", "1.5", "null", "\"2\"")) {
            val input = args(token)
            assertTrue(ToolSchemaValidator.validate(schema, input) is ToolSchemaValidation.Invalid)
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                ToolResultReadTool.requestedMaxCharacters(input)
            }
        }
    }

    @Test fun producerModelContentIsUsedBeforeApplyingTheInlineBudget() {
        val data = "\"".repeat(9000)
        val result =
            com.hilex.core.model.BoundToolResult(
                payload = "x".repeat(40_000),
                modelContent = kotlinx.serialization.json.JsonPrimitive(data),
                outputHash =
                    com.hilex.core.model
                        .Sha256("a".repeat(64)),
                truncated = false,
                executionMillis = 1,
            )
        val draft =
            ChatToolMessageEncoder { _, _ -> "" }.toolResultDraft(
                com.hilex.core.agent.SettledCall(
                    "wire",
                    "future_tool",
                    com.hilex.core.model.ToolDispatchOutcome
                        .Succeeded(result),
                ),
            )
        val body =
            kotlinx.serialization.json.Json
                .parseToJsonElement(draft.content)
                .jsonObject
        assertEquals(result.modelContent.toString(), body.getValue("summary").jsonPrimitive.content)
        assertFalse(body.getValue("inlineLimited").jsonPrimitive.boolean)
    }

    @Test fun stillLargeDecodedResultsKeepOffsetsIntoOriginalSavedBody() {
        val original =
            kotlinx.serialization.json
                .buildJsonObject {
                    put("result", kotlinx.serialization.json.JsonPrimitive("\"" + "x".repeat(40_000) + "\""))
                    put("outputBytes", kotlinx.serialization.json.JsonPrimitive(40_002))
                }.toString()
        val projected =
            kotlinx.serialization.json.Json
                .parseToJsonElement(
                    ToolModelResult.project("code_javascript_run", original, "t/c"),
                ).jsonObject
        val preview = projected.getValue("preview").jsonPrimitive.content
        val offset = projected.getValue("nextOffset").jsonPrimitive.int
        assertEquals(original.take(offset), preview)
        assertEquals(
            original.substring(offset, offset + 2048),
            ToolResultReadTool
                .page("t/c", original, offset)
                .getValue("content")
                .jsonPrimitive.content,
        )
    }

    @Test fun largeProjectionPreservesSourceCutAndUnicodeDiagnosticBoundary() {
        val error = "x" + "😀".repeat(600)
        val payload =
            kotlinx.serialization.json
                .buildJsonObject {
                    put("error", kotlinx.serialization.json.JsonPrimitive(error))
                    put("truncated", kotlinx.serialization.json.JsonPrimitive(true))
                    put("status", kotlinx.serialization.json.JsonPrimitive("UNKNOWN"))
                    put("data", kotlinx.serialization.json.JsonPrimitive("x".repeat(40_000)))
                }.toString()
        val projected =
            kotlinx.serialization.json.Json
                .parseToJsonElement(
                    ToolModelResult.project("future_tool", payload, "t/c"),
                ).jsonObject
        assertTrue(projected.getValue("sourceTruncated").jsonPrimitive.boolean)
        assertEquals("UNKNOWN", projected.getValue("status").jsonPrimitive.content)
        assertEquals(
            error.substring(0, error.offsetByCodePoints(0, 512)) + "…",
            projected.getValue("error").jsonPrimitive.content,
        )
    }

    @Test fun historyDoesNotGuessAudienceFromAToolNameOrFieldName() {
        val payload =
            """{"usageBytesAfter":100,"result":"{not business JSON}","outputBytes":10,"encoding":"business"}"""
        for (tool in listOf("write", "edit", "files_copy", "files_delete", "code_javascript_run", "mcp.write")) {
            assertEquals(payload, ToolModelResult.project(tool, payload))
        }
    }

    @Test fun contentAndExecutionToolsNeverDropStreamsOrMatchingUserFields() {
        val payload =
            """{"stdout":"essential answer","stderr":"warning","exitCode":7,"usageBytesAfter":12,""" +
                """"outputBytes":50,"error":"diagnosis","text":"file body"}"""
        for (name in listOf(
            "read",
            "grep",
            "glob",
            "mobile_screen",
            "bash",
            "skills_run",
            "mcp_server_write_fixture",
        )) {
            assertEquals(payload, ToolModelResult.project(name, payload, "t/c"))
        }
    }

    @Test fun inlineLimitIsExactly32KiBUtf8AcrossToolsAndUnicodeWidths() {
        for (unit in listOf("a", "中", "😀")) {
            for (size in listOf(16_384, 18_000, 32_767, 32_768, 32_769)) {
                val width = unit.toByteArray().size
                val payload = unit.repeat(size / width) + "a".repeat(size % width)
                assertEquals(size, payload.toByteArray().size)
                for (tool in listOf("mobile_screen", "mcp.search", "future_tool")) {
                    assertInlineBoundary(tool, payload, size)
                }
            }
        }
    }

    private fun assertInlineBoundary(
        tool: String,
        payload: String,
        size: Int,
    ) {
        val result = ToolModelResult.project(tool, payload, "turn/call")
        if (size <= 32_768) {
            assertEquals(payload, result)
        } else {
            val projected =
                kotlinx.serialization.json.Json
                    .parseToJsonElement(result)
                    .jsonObject
            assertTrue(projected.getValue("truncated").jsonPrimitive.boolean)
            val preview = projected.getValue("preview").jsonPrimitive.content
            val nextOffset = projected.getValue("nextOffset").jsonPrimitive.int
            assertEquals(2048, preview.codePointCount(0, preview.length))
            assertFalse(preview.last().isHighSurrogate())
            assertEquals(payload.substring(0, payload.offsetByCodePoints(0, nextOffset)), preview)
        }
    }

    @Test fun unreadableOverLimitBodyCarriesAnHonestUnicodePreviewWithoutAReadAction() {
        val payload = "😀".repeat(10_000)
        val preview =
            kotlinx.serialization.json.Json
                .parseToJsonElement(
                    ToolModelResult.project("mobile_screen", payload),
                ).jsonObject
        assertEquals(10_000, preview.getValue("totalCharacters").jsonPrimitive.int)
        assertEquals("😀".repeat(2048), preview.getValue("preview").jsonPrimitive.content)
        assertTrue("paginationUnavailable" in preview)
        assertFalse("readTool" in preview || "nextOffset" in preview || "resultRef" in preview)
        assertEquals(payload, ToolModelResult.project(ToolResultReadTool.NAME, payload, "turn/call"))
    }

    @Test fun savedExecutionPagesKeepOriginalLogHandleWithoutRepeatingTheAction() {
        for (name in listOf("bash", "skills_run")) {
            val content = "{\"error\":\"${"x".repeat(3000)}\",\"exitCode\":7,\"logTruncated\":true}"
            val page = ToolResultReadTool.page("original/call", content, 0, name, logAvailable = true)
            assertEquals("original/call", page.getValue("logRef").jsonPrimitive.content)
            assertEquals("code_linux_job_read_log", page.getValue("logReadTool").jsonPrimitive.content)
            assertEquals(7, page.getValue("exitCode").jsonPrimitive.int)
            assertTrue(page.getValue("logTruncated").jsonPrimitive.boolean)
            assertTrue(page.getValue("truncated").jsonPrimitive.boolean)
            assertFalse(
                page
                    .getValue("content")
                    .jsonPrimitive.content
                    .contains("exitCode"),
            )
            assertEquals(
                com.hilex.tools.framework.ToolSchemaValidation.Valid,
                com.hilex.tools.framework.ToolSchemaValidator
                    .validate(ToolResultReadTool.outputSchema, page),
            )
        }
        assertFalse(ToolResultReadTool.page("t/c", "failure", 0, "files_archive").containsKey("logRef"))
    }

    @Test fun completeResultBodyDoesNotClaimSeparateStreamsWereRead() {
        val body = """{"error":"inspect stderr","exitCode":7,"logTruncated":false}"""
        for (offset in listOf(0, body.length)) {
            val page = ToolResultReadTool.page("t/c", body, offset, "bash")
            assertEquals("result_body", page.getValue("paginationScope").jsonPrimitive.content)
            assertFalse(page.getValue("truncated").jsonPrimitive.boolean)
            assertFalse("logRef" in page)
            assertFalse("logReadTool" in page)
            assertFalse(page.getValue("logTruncated").jsonPrimitive.boolean)
            val logs = page.getValue("logContent").jsonObject
            assertEquals("absent_from_result_body", logs.getValue("stderr").jsonPrimitive.content)
            assertEquals("absent_from_result_body", logs.getValue("stdout").jsonPrimitive.content)
        }
    }

    @Test fun inlineStreamPreviewsRemainDistinctFromTheSeparateCapture() {
        val body = """{"stdout":"","stderr":"partial","logTruncated":true}"""
        val page = ToolResultReadTool.page("t/c", body, 0, "bash")
        val logs = page.getValue("logContent").jsonObject
        assertEquals("inline_preview", logs.getValue("stdout").jsonPrimitive.content)
        assertEquals("inline_preview", logs.getValue("stderr").jsonPrimitive.content)
        assertEquals(body, page.getValue("content").jsonPrimitive.content)
        val unrelated = ToolResultReadTool.page("t/c", body, 0, "mcp.example")
        assertFalse(unrelated.containsKey("logContent"))
        assertFalse(unrelated.containsKey("logReadTool"))
    }

    @Test fun unrecognizedLogBodiesStayUnknownRatherThanClaimingAbsence() {
        val unknownBodies =
            listOf("not json", "[]", "null", """{"stderr":42,"stdout":false}""", """{"stderr":[],"stdout":{}}""")
        for (content in unknownBodies) {
            val page = ToolResultReadTool.page("t/c", content, 0, "bash")
            val logs = page.getValue("logContent").jsonObject
            assertEquals("unknown", logs.getValue("stderr").jsonPrimitive.content)
            assertEquals("unknown", logs.getValue("stdout").jsonPrimitive.content)
            assertEquals(
                com.hilex.tools.framework.ToolSchemaValidation.Valid,
                com.hilex.tools.framework.ToolSchemaValidator
                    .validate(ToolResultReadTool.outputSchema, page),
            )
        }
        val nullOrMissing = ToolResultReadTool.page("t/c", """{"stderr":null}""", 0, "bash")
        val absent = nullOrMissing.getValue("logContent").jsonObject
        assertEquals("absent_from_result_body", absent.getValue("stderr").jsonPrimitive.content)
        assertEquals("absent_from_result_body", absent.getValue("stdout").jsonPrimitive.content)
    }

    @Test fun largeResultCanBeReadLosslesslyWithoutRepeatingTheOriginalTool() {
        val payload = "{\"userContent\":\"" + "😀\\\"data".repeat(5000) + "\"}"
        val reference = "turn/call"
        val projected =
            kotlinx.serialization.json.Json
                .parseToJsonElement(
                    ToolModelResult.project("mcp.search", payload, reference),
                ).jsonObject
        assertTrue(projected.getValue("truncated").jsonPrimitive.boolean)
        assertEquals("tools_read_result", projected.getValue("readTool").jsonPrimitive.content)
        assertEquals("result_body", projected.getValue("paginationScope").jsonPrimitive.content)
        assertEquals(ToolResultReadTool.PAGINATION_HINT, projected.getValue("readHint").jsonPrimitive.content)
        var offset = 0
        val restored = StringBuilder()
        do {
            val page = ToolResultReadTool.page(reference, payload, offset)
            assertEquals(
                com.hilex.tools.framework.ToolSchemaValidation.Valid,
                com.hilex.tools.framework.ToolSchemaValidator
                    .validate(ToolResultReadTool.outputSchema, page),
            )
            assertTrue(page.toString().toByteArray().size < 16_384)
            if (page.getValue("truncated").jsonPrimitive.boolean) {
                assertEquals(ToolResultReadTool.PAGINATION_HINT, page.getValue("readHint").jsonPrimitive.content)
                assertTrue(page.getValue("nextOffset").jsonPrimitive.int > offset)
            } else {
                assertFalse(page.containsKey("readHint"))
                assertFalse(page.containsKey("nextOffset"))
            }
            restored.append(page.getValue("content").jsonPrimitive.content)
            offset = page["nextOffset"]?.jsonPrimitive?.int ?: -1
        } while (offset >= 0)
        assertEquals(payload, restored.toString())
        assertTrue(ToolModelResult.project("mcp.search", payload).contains("paginationUnavailable"))
    }

    @Test fun largerResultPagesAreBoundedAndUnicodeLossless() {
        for (payload in listOf("😀".repeat(9000), "\u0001".repeat(9000), "中".repeat(9000))) {
            val first = ToolResultReadTool.page("t/c", payload, 0, maxCharacters = 8192)
            val content = first.getValue("content").jsonPrimitive.content
            assertEquals(8192, content.codePointCount(0, content.length))
            assertEquals(8192, first.getValue("nextOffset").jsonPrimitive.int)
            assertTrue(first.toString().toByteArray().size < 65_536)
            assertEquals(
                com.hilex.tools.framework.ToolSchemaValidation.Valid,
                com.hilex.tools.framework.ToolSchemaValidator
                    .validate(ToolResultReadTool.outputSchema, first),
            )
            val last = ToolResultReadTool.page("t/c", payload, 8192, maxCharacters = 8192)
            assertFalse(last.getValue("truncated").jsonPrimitive.boolean)
            assertEquals(payload, content + last.getValue("content").jsonPrimitive.content)
        }
        assertEquals(
            "a",
            ToolResultReadTool
                .page("t/c", "abc", 0, maxCharacters = 1)
                .getValue("content")
                .jsonPrimitive.content,
        )
        for (limit in listOf(0, -1, 8193, Int.MAX_VALUE)) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                ToolResultReadTool.page("t/c", "abc", 0, maxCharacters = limit)
            }
        }
    }

    @Test fun exactEndAndLargeReadResultRemainTruthful() {
        val payload = "\u0001".repeat(8192)
        val page = ToolResultReadTool.page("r".repeat(260), payload, 0, maxCharacters = 8192)
        assertFalse(page.getValue("truncated").jsonPrimitive.boolean)
        assertFalse(page.containsKey("nextOffset"))
        assertTrue(page.toString().toByteArray().size < 65_536)
        assertEquals(page.toString(), ToolModelResult.project("tools_read_result", page.toString(), "t/c"))
        val empty = ToolResultReadTool.page("t/c", payload, 8192, maxCharacters = 8192)
        assertEquals("", empty.getValue("content").jsonPrimitive.content)
        assertFalse(empty.getValue("truncated").jsonPrimitive.boolean)
        assertFalse(empty.containsKey("nextOffset"))
    }

    @Test fun finishingResultPagesPreservesSourceTruncationAndDoesNotRefreshTokens() {
        val payload = """{"truncated":true,"token":"original-token","items":"${"x".repeat(5000)}"}"""
        val restored = StringBuilder()
        var offset = 0
        do {
            val page = ToolResultReadTool.page("turn/call", payload, offset, "mobile_screen")
            restored.append(page.getValue("content").jsonPrimitive.content)
            offset = page["nextOffset"]?.jsonPrimitive?.int ?: -1
        } while (offset >= 0)
        assertEquals(payload, restored.toString())
        val source =
            kotlinx.serialization.json.Json
                .parseToJsonElement(restored.toString())
                .jsonObject
        assertTrue(source.getValue("truncated").jsonPrimitive.boolean)
        assertEquals("original-token", source.getValue("token").jsonPrimitive.content)
    }

    @Test fun pageOffsetCannotExceedSavedText() {
        org.junit.Assert.assertThrows(
            IllegalArgumentException::class.java,
        ) { ToolResultReadTool.page("t/c", "abc", -1) }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { ToolResultReadTool.page("t/c", "abc", 4) }
    }

    @Test fun readsExternalToolsAndUnrecognizedFormatsRemainLossless() {
        val payload = """{"content":{"usageBytesAfter":"user text"},"sha256":"hash","truncated":true,"next":123}"""
        for (name in listOf("read", "browser_snapshot", "mcp_server_write_fixture", "future_tool")) {
            assertEquals(payload, ToolModelResult.project(name, payload))
        }
        assertEquals("not json", ToolModelResult.project("write", "not json"))
        assertEquals(payload, ToolModelResult.project("write", payload))
    }
}
