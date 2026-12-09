@file:Suppress("TooManyFunctions") // the scenario list is the test class's purpose

package com.hilex.app.proot

import com.hilex.app.R
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolOperationClass
import com.hilex.feature.conversation.presentation.ApprovalCardUi
import com.hilex.runtime.proot.ipc.ProotJobCommand
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HXA-085 (app, JVM): the `bash` tool contract — the registered descriptor
 * (L2 CODE_EXECUTION / LOCAL_PROOT / offline), the bounded script parser, stable failures,
 * and the approval-card code section
 * (full script and network scope). The production executor's job flow is
 * device-verified (E2E) because it crosses the APK boundary.
 */
class LinuxRunToolTest {
    @Test fun synchronousAndDetachedEnvironmentsValidateEachEntryBeforeSubmission() {
        val valid =
            buildJsonObject {
                put("LANG", "C.UTF-8")
                put("TERM", 2)
                put("USER", true)
            }
        val expected = mapOf("LANG" to "C.UTF-8", "TERM" to "2", "USER" to "true")
        val invalidValues = listOf(emptyArgs(), jsonArrayOf("C"), JsonNull)
        val descriptor = LinuxRunTool.descriptor()
        for (background in listOf(false, true)) {
            fun parse(arguments: JsonObject): LinuxRunTool.ParsedResult {
                val input = call(arguments).copy(toolName = descriptor.name.value)
                return if (background) {
                    DetachedJobTools.parsed(input)
                } else {
                    LinuxRunTool.parsed(input)
                }
            }

            fun command(environment: JsonObject) =
                args {
                    put("script", "pwd")
                    put("environment", environment)
                    put("run_in_background", background)
                }

            val arguments = command(valid)
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, arguments))
            assertEquals(expected, (parse(arguments) as LinuxRunTool.ParsedResult.Ok).call.environment)
            for (value in invalidValues) {
                val invalid = command(buildJsonObject { put("LANG", value) })
                val validation = ToolSchemaValidator.validate(descriptor.inputSchema, invalid)
                assertTrue(validation is ToolSchemaValidation.Invalid)
                assertTrue(parse(invalid) is LinuxRunTool.ParsedResult.ParseFailure)
            }
        }
    }

    @Test fun productionLogTruncationFlagIsAcceptedButNotCoerced() {
        val output =
            buildJsonObject {
                put("state", "SUCCEEDED")
                put("exitCode", 0)
                put("stdout", "ok")
                put("stderr", "")
                put("logTruncated", false)
            }
        val schema = LinuxRunTool.descriptor().outputSchema
        assertTrue(ToolSchemaValidator.validate(schema, output) is ToolSchemaValidation.Valid)
        assertTrue(
            ToolSchemaValidator.validate(schema, JsonObject(output + ("logTruncated" to JsonPrimitive("no"))))
                is ToolSchemaValidation.Invalid,
        )
    }

    @Test fun approvalShowsTheBoundInPlaceWorkspaceAndCwd() {
        val ui =
            com.hilex.app.approval.ApprovalUiMapper.codeExecutionUi(
                LinuxRunTool.descriptor(),
                args {
                    put("script", "echo modified > report.txt")
                    put("workspace", "scope:ws:project")
                    put("cwd", "src")
                },
            )!!
        assertEquals(com.hilex.app.R.string.approval_input_proot_inplace, ui.inputSourceRes)
        assertEquals(listOf("scope:ws:project", "src"), ui.inputSourceArgs)
        assertEquals("echo modified > report.txt", ui.code)
    }

    @Test
    fun modelExposurePreservesLinuxBusinessContractAndAddsCommandDescription() {
        val descriptor = LinuxRunTool.descriptor()
        val exposed =
            ToolModelSchemaProjection.project(descriptor)
        assertEquals("bash", exposed.name.value)
        assertEquals(descriptor.description, exposed.description)
        val schema =
            kotlinx.serialization.json.Json
                .parseToJsonElement(exposed.inputSchemaJson) as JsonObject
        val properties = schema["properties"] as JsonObject
        val original = descriptor.inputSchema["properties"] as JsonObject
        for (field in listOf("cwd", "script", "files")) {
            val executionField = original.getValue(field) as JsonObject
            val modelField = properties.getValue(field) as JsonObject
            val modelKeys = setOf("type", "description")
            val expectedKeys = if (field == "files") modelKeys + "items" else modelKeys
            assertEquals(field, expectedKeys, modelField.keys)
            for (key in expectedKeys) {
                assertEquals("$field.$key", executionField.getValue(key), modelField.getValue(key))
            }
        }
        assertEquals(descriptor.inputSchema["required"], schema["required"])
        assertFalse("description" in schema)
        val workspace = properties.getValue("workspace") as JsonObject
        val pathHelp = (workspace.getValue("description") as JsonPrimitive).content
        assertTrue(pathHelp.contains("current session working directory"))
        assertTrue(exposed.description.contains("/workspace"))
        assertTrue(exposed.description.contains("/sdcard"))
        assertTrue(exposed.description.contains("/tmp is per job"))
        assertTrue(exposed.description.contains("view_image"))
        assertEquals(jsonArrayOf("script"), schema["required"])
        assertFalse("argv" in original)
        assertFalse("description" in original)
        assertTrue("run_in_background" in original)
        assertEquals(original.keys + "description", properties.keys)
    }

    // ------------------------------------------------------------------ descriptor

    @Test
    fun descriptorIsL2CodeExecutionOnTheProotLaneOffline() {
        val d = LinuxRunTool.descriptor()
        assertEquals("bash", d.name.value)
        assertEquals(ToolOperationClass.CODE_EXECUTION, d.operationClass)
        assertEquals(ExecutionTargetType.LOCAL_PROOT, d.executionTarget)
        // Generic L2: no auto-approve path can mint approval (ADR-0012).
        assertEquals(Idempotency.NON_IDEMPOTENT, d.idempotency)
        // The model cannot raise the fixed deadline.
        assertTrue(d.timeout.inWholeMilliseconds >= LinuxRunTool.DEFAULT_DEADLINE_SECONDS * 1000)
        // PRoot shares the app UID; command arguments cannot grant or restrict network access.
        val props = d.inputSchema["properties"] as JsonObject
        assertFalse(props.containsKey("network"))
        assertFalse(props.containsKey("internet"))
    }

    // ------------------------------------------------------------------ parsing

    @Test fun undeclaredCommandArgumentsCannotReachExecution() {
        for ((name, value) in listOf(
            "unknownOption" to "value",
            "workspaceMode" to "snapshot",
            "output" to "scope:app:out.txt",
        )) {
            val arguments =
                args {
                    put("script", "true")
                    put(name, value)
                }
            assertTrue(
                ToolSchemaValidator.validate(
                    LinuxRunTool.descriptor().inputSchema,
                    arguments,
                ) is ToolSchemaValidation.Invalid,
            )
            assertTrue(DetachedJobTools.parsed(backgroundCall(arguments)) is LinuxRunTool.ParsedResult.ParseFailure)
            val result =
                LinuxRunTool
                    .executor {
                        _,
                        _,
                        ->
                        error("Invalid arguments reached execution")
                    }.execute(call(arguments))
            assertTrue(result is ToolExecutorResult.Failed && result.sideEffectFree)
        }
    }

    @Test fun cancelledCallNeverResolvesOrExecutesTheWorkspace() {
        val cancelled =
            object : CancelSignal {
                override fun isCancelled() = true
            }
        val runner = LinuxRunTool.executor { _, _ -> error("cancelled request reached execution") }
        assertEquals(
            ToolExecutorResult.Cancelled,
            runner.execute(
                call(
                    args {
                        put("script", "true")
                    },
                ).copy(cancel = cancelled),
            ),
        )
    }

    @Test
    fun onlyBoundedNonblankScriptCanReachTheRunner() {
        val malformed =
            listOf(
                emptyArgs(),
                args { put("argv", jsonArrayOf("pwd")) },
                args {
                    put("argv", jsonArrayOf("pwd"))
                    put("script", "pwd")
                },
                args { put("script", kotlinx.serialization.json.JsonNull) },
                args { put("script", JsonPrimitive(42)) },
                args { put("script", jsonArrayOf("pwd")) },
                args { put("script", "") },
                args { put("script", "x".repeat(8193)) },
            )
        for (arguments in malformed) {
            val validation = ToolSchemaValidator.validate(LinuxRunTool.descriptor().inputSchema, arguments)
            assertTrue(validation is ToolSchemaValidation.Invalid)
        }
        val runner = LinuxRunTool.executor { _, _ -> error("Invalid command was executed") }
        for (arguments in malformed + listOf(args { put("script", " \t") }, args { put("script", "a\u0000b") })) {
            assertTrue(DetachedJobTools.parsed(backgroundCall(arguments)) is LinuxRunTool.ParsedResult.ParseFailure)
            val result = runner.execute(call(arguments))
            assertTrue(result is ToolExecutorResult.Failed && result.sideEffectFree)
        }
        for (text in listOf(":", "x".repeat(8192), "𐐀".repeat(8192), "  printf '%s' 'a b'\nprintf done\n")) {
            val arguments = args { put("script", text) }
            val expected = ProotJobCommand.Script(text)
            assertEquals(expected, parsedOk(arguments).command)
            val detached = DetachedJobTools.parsed(backgroundCall(arguments)) as LinuxRunTool.ParsedResult.Ok
            assertEquals(expected, detached.call.command)
        }
    }

    @Test
    fun scriptAndOptionsParseIntoTheExecutionView() {
        val defaultCall = parsedOk(args { put("script", "git log -1") })
        // The deadline is bound to the CALL deadline (never past it) — here the call
        // deadline (+120 s) is later than the default 60 s cap, so the cap wins.
        assertTrue(
            defaultCall.deadlineEpochMs in
                (System.currentTimeMillis() - 5_000L)..(System.currentTimeMillis() + 60_000L + 5_000L),
        )

        val scriptCall =
            parsedOk(
                args {
                    put("script", "ls -la && pwd")
                    put("cwd", "src")
                    put("timeoutSeconds", JsonPrimitive(15))
                    put("artifacts", jsonArrayOf("result.txt"))
                },
            )
        val s = scriptCall
        assertTrue(s.command is com.hilex.runtime.proot.ipc.ProotJobCommand.Script)
        assertEquals("ls -la && pwd", (s.command as com.hilex.runtime.proot.ipc.ProotJobCommand.Script).script)
        assertEquals("src", s.cwd)
        // The per-call 15 s clamps below the call deadline (+120 s).
        assertTrue(
            s.deadlineEpochMs in (System.currentTimeMillis() - 5_000L)..(System.currentTimeMillis() + 15_000L + 5_000L),
        )
        assertEquals(listOf("result.txt"), s.artifactPaths)
    }

    @Test
    fun dotSelectsTheBoundWorkspaceForForegroundAndBackgroundJobs() {
        val omitted = args { put("script", "pwd") }
        val dot = JsonObject(omitted + ("cwd" to JsonPrimitive(".")))
        assertEquals("", parsedOk(omitted).cwd)
        assertEquals(parsedOk(omitted).cwd, parsedOk(dot).cwd)
        val detached = DetachedJobTools.parsed(backgroundCall(dot)) as LinuxRunTool.ParsedResult.Ok
        assertEquals(parsedOk(omitted).cwd, detached.call.cwd)
        assertParseFailure(JsonObject(omitted + ("cwd" to JsonPrimitive("/workspace"))), "workspace-relative")
    }

    @Test
    fun cwdEnvironmentAndFilesCapsAreEnforced() {
        assertEquals(
            "a/b",
            parsedOk(
                args {
                    put("script", "echo x")
                    put("cwd", "a/b")
                },
            ).cwd,
        )
        assertParseFailure(
            args {
                put("script", "echo x")
                put("cwd", "..")
            },
            "workspace-relative",
        )
        assertParseFailure(
            args {
                put("script", "echo x")
                put("cwd", "../x")
            },
            "workspace-relative",
        )

        val tooManyEnv =
            buildJsonObject {
                repeat(65) { i -> put("VAR$i", JsonPrimitive("v")) }
            }
        assertParseFailure(
            args {
                put("script", "echo x")
                put("environment", tooManyEnv)
            },
            "at most 64",
        )

        val tooManyFiles =
            buildJsonArray { repeat(65) { i -> add(JsonPrimitive("scope:app:work/f$i")) } }
        assertParseFailure(
            args {
                put("script", "echo x")
                put("files", tooManyFiles)
            },
            "at most 64",
        )

        assertParseFailure(
            args {
                put("script", "echo x")
                put("timeoutSeconds", JsonPrimitive(61))
            },
            "1..60",
        )
        assertParseFailure(
            args {
                put("script", "echo x")
                put("timeoutSeconds", JsonPrimitive(0))
            },
            "1..60",
        )
    }

    @Test
    fun environmentValuesPassThroughRawForScreening() {
        val call =
            parsedOk(
                args {
                    put("script", "echo x")
                    put(
                        "environment",
                        buildJsonObject {
                            put("LANG", JsonPrimitive("C.UTF-8"))
                            put("MY_TOKEN", JsonPrimitive("hunter2"))
                        },
                    )
                },
            )
        // The tool does NOT screen (the production executor does, with the live SecretStore
        // snapshot): the raw map is what reaches the screen call, and the screen is what
        // refuses. This test pins the tool's contract boundary.
        assertEquals(mapOf("LANG" to "C.UTF-8", "MY_TOKEN" to "hunter2"), call.environment)
    }

    // ------------------------------------------------------------------ approval card

    @Test
    fun approvalCardShowsFullScriptNetworkAndOriginalWorkspace() {
        val d = LinuxRunTool.descriptor()
        val args =
            buildJsonObject {
                put("script", JsonPrimitive("git log -1 && echo done"))
                put("workspace", "scope:app:work")
                put(
                    "files",
                    buildJsonArray {
                        add(JsonPrimitive("scope:app:work/a.txt"))
                        add(JsonPrimitive("scope:app:work/b.txt"))
                    },
                )
            }
        val ui =
            com.hilex.app.approval.ApprovalUiMapper
                .codeExecutionUi(d, args)
        assertTrue("a CODE_EXECUTION tool with a script arg must render the code section", ui != null)
        val e = ui!!
        // The FULL script (审批 UI 必须展示完整 script), not truncated.
        assertEquals("git log -1 && echo done", e.code)
        // ADR-RUNTIME-001: the runtime shares the developer app network permission.
        assertEquals(com.hilex.feature.conversation.R.string.approval_yes, e.networkRes)
        // The limits line names the fixed deadline and execution boundary.
        // (HXA-069 localization merge: the card fields are string-resource IDs +
        // args resolved by the UI; the JVM test asserts the resource wiring.)
        assertEquals(R.string.approval_limits_proot, e.limitsRes)
        assertEquals(listOf("60"), e.limitsArgs)
        // Show the bound directory, never copied input bodies.
        assertEquals(R.string.approval_input_proot_inplace, e.inputSourceRes)
        assertEquals(listOf("scope:app:work", "."), e.inputSourceArgs)
    }

    @Test
    fun approvalCardBindsTheFullUntrimmedScript() {
        val d = LinuxRunTool.descriptor()

        fun approval(script: String) =
            requireNotNull(
                com.hilex.app.approval.ApprovalUiMapper
                    .codeExecutionUi(d, args { put("script", script) }),
            )
        for (arguments in listOf(
            args { put("argv", jsonArrayOf("pwd")) },
            args {
                put("argv", jsonArrayOf("pwd"))
                put("script", "pwd")
            },
        )) {
            assertEquals(
                null,
                com.hilex.app.approval.ApprovalUiMapper
                    .codeExecutionUi(d, arguments),
            )
        }
        val script = "  printf hello\nprintf done\n"
        val ui = approval(script)
        assertEquals(script, ui.code)
        assertFalse(approval(script.trim()).codeSha256Short == ui.codeSha256Short)
        assertEquals(com.hilex.feature.conversation.R.string.approval_yes, ui.networkRes)
        assertEquals(ApprovalCardUi.NO_INPUT, ui.inputSourceRes)
    }

    // ------------------------------------------------------------------ helpers

    private fun parsedOk(args: JsonObject): LinuxRunTool.ParsedLinuxCall {
        val result = LinuxRunTool.parsed(call(args))
        assertTrue("expected Ok but got $result", result is LinuxRunTool.ParsedResult.Ok)
        return (result as LinuxRunTool.ParsedResult.Ok).call
    }

    private fun assertParseFailure(
        args: JsonObject,
        messagePart: String,
    ) {
        val result = LinuxRunTool.parsed(call(args))
        assertTrue(
            "expected a ParseFailure containing '$messagePart' but got $result",
            result is LinuxRunTool.ParsedResult.ParseFailure &&
                (result as LinuxRunTool.ParsedResult.ParseFailure).detail.contains(messagePart),
        )
    }

    private fun backgroundCall(args: JsonObject) = call(JsonObject(args + ("run_in_background" to JsonPrimitive(true))))

    private fun call(args: JsonObject): ExecutableToolCall =
        ExecutableToolCall(
            toolCallId = "tc-linux-test",
            toolName = "bash",
            toolVersion = "1",
            args = args,
            executionTarget = ExecutionTargetType.LOCAL_PROOT,
            deadline =
                java.time.Instant
                    .now()
                    .plusSeconds(120),
            cancel =
                object : CancelSignal {
                    override fun isCancelled(): Boolean = false
                },
        )

    private fun emptyArgs(): JsonObject = buildJsonObject {}

    private fun args(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject(block)

    private fun jsonArrayOf(vararg items: String): JsonArray =
        buildJsonArray { items.forEach { add(JsonPrimitive(it)) } }
}
