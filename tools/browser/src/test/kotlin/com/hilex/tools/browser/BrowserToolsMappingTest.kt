package com.hilex.tools.browser

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * HXA-062 (verification matrix row `:tools:browser:test`): the browser.* tools' fail-closed
 * outcome → result mapping. A [FakeBridge] returns canned [BrowserToolBridge] outcomes; each
 * tool's executor must never claim success on a refusal, a stale token, an unknown tab or a
 * timeout. The mapping IS the tool layer — the WebView / token / policy work lives in the port
 * impl (:feature:browser), so this exercises the model-facing contract in isolation.
 */
class BrowserToolsMappingTest {
    @Test fun registeredModelInputsRetainOnlyTheReviewedBrowserKeywords() {
        val origin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "0.1.0", "browser")
        val descriptors = BrowserTools.bindings(bridge, origin).map { it.descriptor }
        assertEquals(18, descriptors.size)
        for (tool in descriptors) {
            val model = requireNotNull(tool.modelInputOverride)
            val name = tool.name.value
            val closed = name !in setOf("browser_submit", "browser_search", "browser_download")
            assertEquals(name, closed, "additionalProperties" in model)
            assertEquals(name, name != "browser_tabs", "required" in model)
            val fields = model.getValue("properties").jsonObject
            assertEquals(
                tool.inputSchema
                    .getValue("properties")
                    .jsonObject.keys,
                fields.keys,
            )
            for ((field, schema) in fields) {
                val keys =
                    if (name == "browser_history" && field == "direction") {
                        setOf("type", "description", "enum")
                    } else {
                        setOf("type", "description")
                    }
                assertEquals("$name.$field", keys, schema.jsonObject.keys)
            }
        }
    }

    @Test fun publishedActionsDeclareTheirObservationTools() {
        val origin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "0.1.0", "browser")
        val descriptors = BrowserTools.bindings(bridge, origin).map { it.descriptor }
        val click = descriptors.single { it.name.value == "browser_click" }
        assertEquals(setOf("browser_snapshot", "browser_find"), click.discoveryCompanions.map { it.value }.toSet())
        assertTrue(descriptors.all { it.origin == origin })
        val wait = descriptors.single { it.name.value == BrowserWaitTool.NAME }
        assertTrue("Text alone provides no action token" in wait.description)
        for (name in listOf(BrowserFindTool.NAME, BrowserWaitTool.NAME)) {
            val guidance = descriptors.single { it.name.value == name }.description
            assertTrue(name, "paragraph" in guidance && "browser_snapshot" in guidance && "view=text" in guidance)
        }
    }

    @Test
    fun longSnapshotMetadataFitsItsSchemaWithoutChangingPageIdentity() {
        val original =
            bridge.snapshotResult.copy(
                url = "a".repeat(MAX_URL - 1) + "😀tail",
                title = "a".repeat(MAX_NODE_TEXT - 1) + "😀tail",
                text = "a".repeat(11999) + "😀tail",
            )
        bridge.snapshotResult = original
        val output =
            json(
                run(
                    BrowserSnapshotTool.NAME,
                    BrowserSnapshotTool.executor(bridge),
                    buildJsonObject { put("tabId", JsonPrimitive("t1")) },
                ),
            )
        assertEquals("a".repeat(MAX_URL - 1), output.getValue("url").jsonPrimitive.content)
        assertEquals("a".repeat(MAX_NODE_TEXT - 1), output.getValue("title").jsonPrimitive.content)
        assertEquals("true", output.getValue("urlTruncated").jsonPrimitive.content)
        assertEquals("true", output.getValue("titleTruncated").jsonPrimitive.content)
        assertEquals("a".repeat(11999), output.getValue("text").jsonPrimitive.content)
        assertEquals("true", output.getValue("textTruncated").jsonPrimitive.content)
        assertTrue(output.keys.indexOf("text") < output.keys.indexOf("nodes"))
        assertEquals(original, bridge.snapshotResult)
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(
                BrowserSnapshotTool
                    .descriptor(
                        com.hilex.tools.framework.ToolOrigin
                            .PluginOrigin("browser", "0.1.0", "browser"),
                    ).outputSchema,
                output,
            ),
        )
        bridge.snapshotResult = original.copy(url = "a".repeat(MAX_URL), title = "a".repeat(MAX_NODE_TEXT))
        val exact =
            json(
                run(
                    BrowserSnapshotTool.NAME,
                    BrowserSnapshotTool.executor(bridge),
                    buildJsonObject { put("tabId", JsonPrimitive("t1")) },
                ),
            )
        assertEquals("false", exact.getValue("urlTruncated").jsonPrimitive.content)
        assertEquals("false", exact.getValue("titleTruncated").jsonPrimitive.content)
    }

    @Test
    fun textSnapshotOmitsNodesButPreservesObservationAndDefaultFullView() {
        val nodes =
            List(100) { index ->
                BrowserNodeView(index, "link", "Page $index", "", "https://example.com/$index", "", "token-$index")
            }
        val original =
            bridge.snapshotResult.copy(
                nodes = nodes,
                nodeCount = nodes.size,
                truncated = true,
                text = "Ordinary page paragraph.",
                textTruncated = false,
                observedAtMillis = 1234,
                navigationGeneration = 7,
            )
        bridge.snapshotResult = original
        val descriptor =
            BrowserSnapshotTool.descriptor(
                com.hilex.tools.framework.ToolOrigin
                    .PluginOrigin("browser", "0.1.0", "browser"),
            )

        fun snapshot(view: String?): JsonObject {
            val args =
                buildJsonObject {
                    put("tabId", "t1")
                    if (view != null) put("view", view)
                }
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, args))
            val output = json(run(BrowserSnapshotTool.NAME, BrowserSnapshotTool.executor(bridge), args))
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, output))
            return output
        }
        val full = snapshot(null)
        assertEquals(full, snapshot("full"))
        assertEquals("full", full.getValue("view").jsonPrimitive.content)
        assertEquals(
            "token-0",
            full
                .getValue("nodes")
                .let { it as kotlinx.serialization.json.JsonArray }[0]
                .jsonObject
                .getValue("token")
                .jsonPrimitive.content,
        )
        val text = snapshot("text")
        assertEquals("text", text.getValue("view").jsonPrimitive.content)
        assertFalse(text.containsKey("nodes"))
        assertEquals("100", text.getValue("nodeCount").jsonPrimitive.content)
        assertEquals(
            full.filterKeys { it != "nodes" && it != "view" },
            text.filterKeys {
                it != "view" && it != "links" &&
                    it != "linksTruncated"
            },
        )
        assertTrue(text.toString().length < full.toString().length / 2)
        assertEquals(original, bridge.snapshotResult)
        assertEquals(3, bridge.snapshotCalls)

        bridge.snapshotResult = original.copy(truncated = false)
        val compact = snapshot("text")
        assertEquals(JsonPrimitive(false), compact["truncated"])
        assertEquals(JsonPrimitive(true), compact["linksTruncated"])
        bridge.snapshotResult = original.copy(nodes = nodes.take(1), nodeCount = 1)
        val limitedTree = snapshot("text")
        assertEquals(JsonPrimitive(true), limitedTree["truncated"])
        assertEquals(JsonPrimitive(true), limitedTree["linksTruncated"])
        assertTrue(descriptor.description.contains("uncaptured nodes are outside the search"))
    }

    @Test
    fun textSnapshotKeepsIndependentTextAndSourceTruncationFacts() {
        bridge.snapshotResult =
            bridge.snapshotResult.copy(
                url = "a".repeat(MAX_URL - 1) + "😀tail",
                title = "a".repeat(MAX_NODE_TEXT - 1) + "😀tail",
                text = "a".repeat(11999) + "😀tail",
                truncated = false,
            )
        val output =
            json(
                run(
                    BrowserSnapshotTool.NAME,
                    BrowserSnapshotTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", "t1")
                        put("view", "text")
                    },
                ),
            )
        assertEquals("a".repeat(MAX_URL - 1), output.getValue("url").jsonPrimitive.content)
        assertEquals("a".repeat(MAX_NODE_TEXT - 1), output.getValue("title").jsonPrimitive.content)
        assertEquals("a".repeat(11999), output.getValue("text").jsonPrimitive.content)
        for (key in listOf("urlTruncated", "titleTruncated", "textTruncated")) {
            assertEquals("true", output.getValue(key).jsonPrimitive.content)
        }
        assertEquals("false", output.getValue("truncated").jsonPrimitive.content)
        assertFalse(output.containsKey("nodes"))
    }

    @Test
    fun textSnapshotPreservesSourceTextTruncationWithoutTreeTruncation() {
        bridge.snapshotResult =
            bridge.snapshotResult.copy(
                text = "Partial paragraph within the output length limit.",
                textTruncated = true,
                truncated = false,
            )
        val output =
            json(
                run(
                    BrowserSnapshotTool.NAME,
                    BrowserSnapshotTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", "t1")
                        put("view", "text")
                    },
                ),
            )
        assertEquals(bridge.snapshotResult.text, output.getValue("text").jsonPrimitive.content)
        assertEquals("true", output.getValue("textTruncated").jsonPrimitive.content)
        assertEquals("false", output.getValue("truncated").jsonPrimitive.content)
        assertEquals("text", output.getValue("view").jsonPrimitive.content)
        assertFalse(output.containsKey("nodes"))
    }

    @Test
    fun invalidSnapshotViewsFailBeforeObservation() {
        for (view in listOf(JsonPrimitive("unknown"), JsonPrimitive(1), JsonNull)) {
            val result =
                run(
                    BrowserSnapshotTool.NAME,
                    BrowserSnapshotTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", "t1")
                        put("view", view)
                    },
                )
            assertTrue(failed(result).detail.contains("'view'"))
        }
        assertEquals(0, bridge.snapshotCalls)
    }

    @Test
    fun textSnapshotPreservesFailureAndCancellation() {
        val args =
            buildJsonObject {
                put("tabId", "t1")
                put("view", "text")
            }
        val executor = BrowserSnapshotTool.executor(bridge)
        val cancelled =
            call(BrowserSnapshotTool.NAME, args).copy(
                cancel =
                    object : CancelSignal {
                        override fun isCancelled(): Boolean = true
                    },
            )
        assertEquals(ToolExecutorResult.Cancelled, executor.execute(cancelled))
        assertEquals(0, bridge.snapshotCalls)
        bridge.snapshotResult = bridge.snapshotResult.copy(ok = false, message = "no page")
        assertEquals("no page", failed(executor.execute(call(BrowserSnapshotTool.NAME, args))).detail)
        assertEquals(1, bridge.snapshotCalls)
    }

    @Test
    fun searchEncodesTheQueryAndRetainsTheOriginalSession() {
        bridge.echoOpenUrl = true
        val args =
            buildJsonObject {
                put("query", "中文 &x=1#frag +")
                put("engine", "bing")
            }
        val output =
            json(
                BrowserSearchTool.executor(bridge).execute(
                    call(BrowserSearchTool.NAME, args).copy(sessionId = "search-owner"),
                ),
            )
        assertEquals("search-owner", bridge.openSession)
        assertEquals(
            "https://www.bing.com/search?q=%E4%B8%AD%E6%96%87+%26x%3D1%23frag+%2B",
            bridge.openUrl,
        )
        assertEquals("started", output.getValue("status").jsonPrimitive.content)
        assertEquals("bing", output.getValue("engine").jsonPrimitive.content)
        assertFalse(output.containsKey("results"))
        val origin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "0.1.0", "browser")
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(
                BrowserSearchTool.descriptor(origin).outputSchema,
                output,
            ),
        )
    }

    @Test
    fun boundSearchDoesNotRetargetAfterPreferencesChange() {
        bridge.echoOpenUrl = true
        bridge.savedEngine = SearchEngines.BAIDU
        val executor = BrowserSearchTool.executor(bridge)
        val raw = buildJsonObject { put("query", "example.com") }
        val bound = requireNotNull(executor.bindEngine(raw))
        assertTrue(executor.execute(call(BrowserSearchTool.NAME, raw)) is ToolExecutorResult.Failed)
        bridge.savedEngine = SearchEngines.BING
        val output = json(executor.execute(call(BrowserSearchTool.NAME, bound)))
        assertEquals("https://www.baidu.com/s?wd=example.com", bridge.openUrl)
        assertEquals("baidu", output.getValue("engine").jsonPrimitive.content)
        bridge.savedEngine = null
        assertEquals(null, executor.bindEngine(raw))
        for (override in listOf(JsonPrimitive("google"), JsonPrimitive("invalid"), JsonNull)) {
            val explicit = JsonObject(raw + ("engine" to override))
            assertEquals(explicit, executor.bindEngine(explicit))
        }
    }

    @Test
    fun searchValidatesEngineQueryAndCancellationBeforeOpening() {
        val executor = BrowserSearchTool.executor(bridge)
        val valid =
            buildJsonObject {
                put("query", "query")
                put("engine", "google")
            }
        for (args in listOf(
            buildJsonObject {
                put("query", " ")
                put("engine", "bing")
            },
            buildJsonObject {
                put("query", "q")
                put("engine", "deepseek")
            },
            buildJsonObject {
                put("query", "q")
                put("engine", "https://evil.example/")
            },
            buildJsonObject {
                put("query", "x".repeat(201))
                put("engine", "bing")
            },
            buildJsonObject {
                put("query", "q")
                put("engine", "bing")
                put("sessionId", "other")
            },
        )) {
            assertTrue(executor.execute(call(BrowserSearchTool.NAME, args)) is ToolExecutorResult.Failed)
        }
        assertEquals(
            ToolExecutorResult.TimedOut,
            executor.execute(
                call(BrowserSearchTool.NAME, valid).copy(deadline = Instant.EPOCH),
            ),
        )
        assertEquals(
            ToolExecutorResult.Cancelled,
            executor.execute(
                call(BrowserSearchTool.NAME, valid).copy(
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled() = true
                        },
                ),
            ),
        )
        assertEquals(null, bridge.openUrl)
    }

    @Test
    fun searchUsesEveryExplicitEngineAndPropagatesHostFailure() {
        bridge.echoOpenUrl = true
        val executor = BrowserSearchTool.executor(bridge)
        for ((engine, prefix) in mapOf(
            "baidu" to "https://www.baidu.com/s?wd=",
            "google" to "https://www.google.com/search?q=",
            "bing" to "https://www.bing.com/search?q=",
            "duckduckgo" to "https://duckduckgo.com/?q=",
        )) {
            json(
                executor.execute(
                    call(
                        BrowserSearchTool.NAME,
                        buildJsonObject {
                            put("query", "中".repeat(200))
                            put("engine", engine)
                        },
                    ),
                ),
            )
            assertTrue(bridge.openUrl!!.startsWith(prefix))
            assertTrue(bridge.openUrl!!.length <= MAX_URL)
        }
        bridge.openResult = OpenOutcome("", "", "", "browser-host-unavailable")
        assertEquals(
            "browser-host-unavailable",
            failed(
                executor.execute(
                    call(
                        BrowserSearchTool.NAME,
                        buildJsonObject {
                            put("query", "q")
                            put("engine", "bing")
                        },
                    ),
                ),
            ).detail,
        )
    }

    @Test
    fun searchDoesNotClaimResultsForDeniedOrUncertainNavigation() {
        val args =
            buildJsonObject {
                put("query", "q")
                put("engine", "bing")
            }
        bridge.openResult = OpenOutcome("t", "about:blank", "about:blank")
        assertTrue(
            BrowserSearchTool.executor(bridge).execute(call(BrowserSearchTool.NAME, args))
                is ToolExecutorResult.Failed,
        )
        bridge.openResult = OpenOutcome("", "", "", "browser-open-outcome-unknown")
        assertTrue(
            failed(BrowserSearchTool.executor(bridge).execute(call(BrowserSearchTool.NAME, args))).requiresReview,
        )
    }

    private val bridge = FakeBridge()

    @Test fun escapedTabMetadataFitsTheDeclaredOutputBudget() {
        bridge.tabsResult =
            BrowserTabsOutcome(
                (0..31).map {
                    BrowserTabView(
                        "tab-$it",
                        "\u0000".repeat(BrowserTabView.MAX_URL_CHARS),
                        "\u0000".repeat(BrowserTabView.MAX_TITLE_CHARS),
                        false,
                        "READY",
                        true,
                        1,
                        true,
                        true,
                    )
                },
                true,
                false,
            )
        val result =
            BrowserTabsTool.executor(bridge).execute(call(BrowserTabsTool.NAME, buildJsonObject {}))
                as ToolExecutorResult.Completed
        val origin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "0.1.0", "browser")
        assertTrue(
            result.output
                .toString()
                .toByteArray()
                .size <= BrowserTabsTool.descriptor(origin).maxOutputBytes,
        )
    }

    @Test
    fun scopedDiscoveryUsesOnlyTrustedCallIdentityAndWaitDoesNotInventUniqueToken() {
        val contextCall =
            call(BrowserTabsTool.NAME, buildJsonObject {}).copy(sessionId = "s", authorizationScopeRef = "scope")
        json(BrowserTabsTool.executor(bridge).execute(contextCall))
        assertEquals(BrowserObservationContext("s", "scope"), bridge.tabsContext)
        val args =
            buildJsonObject {
                put("tabId", JsonPrimitive("t1"))
                put("query", JsonPrimitive("Same"))
                put("condition", JsonPrimitive("PRESENT"))
                put("timeoutMillis", JsonPrimitive(500))
            }
        bridge.waitResult =
            BrowserWaitOutcome(
                BrowserWaitStatus.SATISFIED,
                FindOutcome(
                    true,
                    "t1",
                    "Same",
                    2,
                    listOf(BrowserFindMatch(0, "button", "Same", "token")),
                    "",
                    true,
                    false,
                ),
            )
        val output = json(BrowserWaitTool.executor(bridge).execute(contextCall.copy(args = args)))
        assertEquals("true", output.getValue("ambiguous").jsonPrimitive.content)
        assertTrue(!output.containsKey("token"))
        assertEquals(contextCall.deadline, bridge.waitRequest!!.deadline)
        assertEquals(BrowserObservationContext("s", "scope"), bridge.waitRequest!!.context)
        bridge.waitResult = BrowserWaitOutcome(BrowserWaitStatus.CANCELLED)
        assertEquals(
            ToolExecutorResult.Cancelled,
            BrowserWaitTool.executor(bridge).execute(contextCall.copy(args = args)),
        )
        assertTrue(
            BrowserWaitTool.executor(bridge).execute(
                contextCall.copy(
                    args =
                        JsonObject(
                            args +
                                ("timeoutMillis" to JsonPrimitive(10001)),
                        ),
                ),
            ) is ToolExecutorResult.Failed,
        )
    }

    @Test
    fun uploadRequiresSourceIdentityAndNeverReportsUnknownAsAttached() {
        val args =
            buildJsonObject {
                put("tabId", JsonPrimitive("t1"))
                put("token", JsonPrimitive("token"))
                put("pageUrl", JsonPrimitive("https://example.com/"))
                put("path", JsonPrimitive("scope:app:fixture.txt"))
                put("sha256", JsonPrimitive("a".repeat(64)))
            }
        bridge.uploadResult = BrowserUploadOutcome(ActionOutcome(ActionStatus.PERFORMED, 1, "input", "field", ""), 3)
        assertEquals(
            "attached",
            json(
                run(BrowserUploadTool.NAME, BrowserUploadTool.executor(bridge), args),
            )["status"]!!.jsonPrimitive.content,
        )
        bridge.uploadResult = BrowserUploadOutcome(ActionOutcome(ActionStatus.UNKNOWN, 1, "", "", "lost-page"))
        val uncertain = failed(run(BrowserUploadTool.NAME, BrowserUploadTool.executor(bridge), args))
        assertTrue(uncertain.requiresReview)
        assertFalse(uncertain.sideEffectFree)
        assertTrue(
            failed(
                run(BrowserUploadTool.NAME, BrowserUploadTool.executor(bridge), JsonObject(args - "sha256")),
            ).sideEffectFree,
        )
    }

    @Test
    fun browserContributionHasOnePluginOwnerForEveryContract() {
        val origin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "0.1.0", "browser")
        val bindings = BrowserTools.bindings(bridge, origin)
        assertEquals(18, bindings.size)
        assertEquals(18, bindings.map { it.descriptor.name }.distinct().size)
        assertTrue(bindings.all { it.descriptor.origin == origin })
        assertTrue(
            bindings.all {
                it.descriptor.name.value
                    .startsWith("browser_")
            },
        )
    }

    @Test
    fun nodeActionsRemainNonIdempotentAndUnknownRequiresReview() {
        val origin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "1", "browser")
        assertEquals(
            BrowserTypeTool.descriptor(origin),
            BrowserNodeActionTool.descriptor(origin, BrowserNodeAction.APPEND),
        )
        for (action in BrowserNodeAction.entries) {
            assertEquals(
                com.hilex.tools.framework.Idempotency.NON_IDEMPOTENT,
                BrowserNodeActionTool.descriptor(origin, action).idempotency,
            )
        }
        val result =
            actionResult(ActionOutcome(ActionStatus.UNKNOWN, 0, "button", "button", ""))
                as ToolExecutorResult.Failed
        assertTrue(result.requiresReview)
        assertFalse(result.sideEffectFree)
    }

    @Test
    fun invalidSyntheticKeyNeverReachesBridge() {
        val args =
            buildJsonObject {
                put("tabId", "tab")
                put("token", "token")
                put("key", "Unrecognized")
            }
        assertTrue(
            BrowserNodeActionTool
                .executor(bridge, BrowserNodeAction.PRESS)
                .execute(call("browser_press", args)) is ToolExecutorResult.Failed,
        )
    }

    private val noCancel =
        object : CancelSignal {
            override fun isCancelled(): Boolean = false
        }

    private fun call(
        name: String,
        args: JsonObject,
    ): ExecutableToolCall =
        ExecutableToolCall(
            toolCallId = "call-1",
            toolName = name,
            toolVersion = "1",
            args = args,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            deadline = Instant.now().plusSeconds(30),
            cancel = noCancel,
        )

    private fun run(
        name: String,
        executor: ToolExecutor,
        args: JsonObject,
    ): ToolExecutorResult = executor.execute(call(name, args))

    private fun json(result: ToolExecutorResult): JsonObject {
        val c = result as? ToolExecutorResult.Completed ?: error("expected Completed, got $result")
        return c.output.jsonObject
    }

    private fun failed(result: ToolExecutorResult): ToolExecutorResult.Failed {
        val f = result as? ToolExecutorResult.Failed ?: error("expected Failed, got $result")
        return f
    }

    // ── open ───────────────────────────────────────────────────────────────────────────

    @Test
    fun navigationReceiptsPreserveTheFullTargetAndMarkTheLongOriginPrefix() {
        val host = List(4) { "a".repeat(62) }.joinToString(".")
        val origin = "https://$host"
        val url = "$origin/" + "界".repeat(1750)
        val plugin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "1", "browser")
        bridge.openResult = OpenOutcome("t1", url, origin)
        bridge.navResult = NavigateOutcome(NavStatus.STARTED, url, origin, "")
        bridge.snapshotResult = bridge.snapshotResult.copy(url = url, origin = origin)
        val inputs =
            mapOf(
                BrowserOpenTool.NAME to buildJsonObject { put("url", url) },
                BrowserNavigateTool.NAME to
                    buildJsonObject {
                        put("tabId", "t1")
                        put("url", url)
                    },
                BrowserSnapshotTool.NAME to buildJsonObject { put("tabId", "t1") },
            )
        for (binding in BrowserTools.bindings(bridge, plugin)) {
            val descriptor = binding.descriptor
            val args = inputs[descriptor.name.value] ?: continue
            val receipt = json(run(descriptor.name.value, binding.executor, args))
            assertEquals(url, receipt.getValue("url").jsonPrimitive.content)
            assertEquals("false", receipt.getValue("urlTruncated").jsonPrimitive.content)
            assertEquals(origin.take(MAX_ORIGIN), receipt.getValue("origin").jsonPrimitive.content)
            assertEquals("true", receipt.getValue("originTruncated").jsonPrimitive.content)
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, receipt))
            assertTrue(receipt.toString().toByteArray().size <= descriptor.maxOutputBytes)
        }
    }

    @Test
    fun navigationAcceptsTheFullCodePointLimitAndRejectsOverflowBeforeDispatch() {
        val prefix = "https://example.org/"
        val target = prefix + "a".repeat(MAX_NAVIGATION_URL_POINTS - prefix.length - 1) + "😀"
        val plugin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "1", "browser")
        for (binding in BrowserTools.bindings(bridge, plugin)) {
            val name = binding.descriptor.name.value
            if (name !in setOf(BrowserNavigateTool.NAME, BrowserOpenTool.NAME)) continue
            for (url in listOf(target, target + "x")) {
                bridge.openUrl = null
                bridge.navigateUrl = null
                val args =
                    buildJsonObject {
                        put("url", url)
                        if (name == BrowserNavigateTool.NAME) put("tabId", "t1")
                    }
                val valid =
                    ToolSchemaValidator.validate(binding.descriptor.inputSchema, args) == ToolSchemaValidation.Valid
                val result = run(name, binding.executor, args)
                assertEquals(url == target, valid)
                assertEquals(valid, result is ToolExecutorResult.Completed)
                assertEquals(if (valid) target else null, bridge.openUrl ?: bridge.navigateUrl)
            }
        }
    }

    @Test
    fun openReportsTheNewTab() {
        bridge.openResult = OpenOutcome("t7", "https://example.com/", "example.com")
        val out =
            json(
                run(
                    BrowserOpenTool.NAME,
                    BrowserOpenTool.executor(bridge),
                    buildJsonObject { put("url", JsonPrimitive("https://example.com/")) },
                ),
            )
        assertEquals("t7", out.getValue("tabId").jsonPrimitive.content)
        assertEquals("https://example.com/", out.getValue("url").jsonPrimitive.content)
        assertEquals("example.com", out.getValue("origin").jsonPrimitive.content)
    }

    @Test
    fun missingBrowserHostIsAFailureInsteadOfASuccessfulBlankTab() {
        bridge.openResult = OpenOutcome("", "", "", "browser-host-unavailable")
        val result =
            run(
                BrowserOpenTool.NAME,
                BrowserOpenTool.executor(bridge),
                buildJsonObject { put("url", JsonPrimitive("https://example.com/")) },
            )
        assertTrue(result is ToolExecutorResult.Failed)
    }

    // ── navigate: the policy / unknown-tab / timeout outcomes ──────────────────────────

    @Test
    fun navigateStartedEmitsTheCommittedUrlWithEmptyReason() {
        bridge.navResult = NavigateOutcome(NavStatus.STARTED, "https://a.example/", "a.example", "")
        val out =
            json(
                run(
                    BrowserNavigateTool.NAME,
                    BrowserNavigateTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("t1"))
                        put("url", JsonPrimitive("https://a.example/"))
                    },
                ),
            )
        assertEquals("started", out.getValue("status").jsonPrimitive.content)
        assertEquals("https://a.example/", out.getValue("url").jsonPrimitive.content)
        assertEquals("", out.getValue("reason").jsonPrimitive.content)
    }

    @Test
    fun navigateDeniedKeepsTheReasonAndEmitsAnEmptyUrl() {
        bridge.navResult = NavigateOutcome(NavStatus.DENIED, "", "", "scheme not allowed")
        val out =
            json(
                run(
                    BrowserNavigateTool.NAME,
                    BrowserNavigateTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("t1"))
                        put("url", JsonPrimitive("file:///etc/passwd"))
                    },
                ),
            )
        assertEquals("denied", out.getValue("status").jsonPrimitive.content)
        assertEquals("", out.getValue("url").jsonPrimitive.content)
        assertEquals("scheme not allowed", out.getValue("reason").jsonPrimitive.content)
    }

    @Test
    fun navigateUnknownTabIsAFailClosedFailure() {
        bridge.navResult = NavigateOutcome(NavStatus.NO_TAB, "", "", "")
        val f =
            failed(
                run(
                    BrowserNavigateTool.NAME,
                    BrowserNavigateTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("nope"))
                        put("url", JsonPrimitive("https://a.example/"))
                    },
                ),
            )
        assertTrue(f.detail.contains("unknown tab"))
        assertTrue(f.sideEffectFree)
    }

    @Test
    fun navigateTimeoutIsATimedOutResult() {
        bridge.navResult = NavigateOutcome(NavStatus.TIMED_OUT, "", "", "")
        val r =
            run(
                BrowserNavigateTool.NAME,
                BrowserNavigateTool.executor(bridge),
                buildJsonObject {
                    put("tabId", JsonPrimitive("t1"))
                    put("url", JsonPrimitive("https://a.example/"))
                },
            )
        assertEquals(ToolExecutorResult.TimedOut, r)
    }

    // ── back / forward / reload history outcomes ───────────────────────────────────────

    @Test
    fun backMovedEmitsTheResultingFlags() {
        bridge.backResult = HistoryOutcome(HistStatus.MOVED, "https://a.example/", "a.example", true, false, "")
        val out =
            json(
                run(
                    BrowserHistoryTool.NAME,
                    BrowserHistoryTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", "t1")
                        put("direction", "back")
                    },
                ),
            )
        assertEquals(listOf("back:t1"), bridge.historyCalls)
        assertEquals("moved", out.getValue("status").jsonPrimitive.content)
        assertEquals(
            true,
            out
                .getValue("canGoBack")
                .jsonPrimitive.content
                .toBoolean(),
        )
        assertEquals(
            false,
            out
                .getValue("canGoForward")
                .jsonPrimitive.content
                .toBoolean(),
        )
    }

    @Test
    fun forwardNoChangeKeepsTheReason() {
        bridge.forwardResult =
            HistoryOutcome(HistStatus.NO_CHANGE, "https://a.example/", "a.example", false, false, "no history")
        val out =
            json(
                run(
                    BrowserHistoryTool.NAME,
                    BrowserHistoryTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", "t1")
                        put("direction", "forward")
                    },
                ),
            )
        assertEquals("no-change", out.getValue("status").jsonPrimitive.content)
        assertEquals("no history", out.getValue("reason").jsonPrimitive.content)
    }

    @Test
    fun historyBoundsMovedAndUnchangedLocationReceipts() {
        val plugin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "1", "browser")
        val descriptor = BrowserHistoryTool.descriptor(plugin)
        val url = "\u0001".repeat(MAX_URL - 1) + "😀"
        val origin = "\u0002".repeat(MAX_ORIGIN + 1)
        val reason = "\u0003".repeat(MAX_DETAIL_CHARS + 1)
        val outcome = HistoryOutcome(HistStatus.MOVED, url, origin, true, false, reason)
        bridge.backResult = outcome
        bridge.forwardResult = outcome.copy(status = HistStatus.NO_CHANGE)
        for (direction in listOf("back", "forward")) {
            val args =
                buildJsonObject {
                    put("tabId", "t1")
                    put("direction", direction)
                }
            val receipt = json(run(BrowserHistoryTool.NAME, BrowserHistoryTool.executor(bridge), args))
            assertEquals(url.dropLast(2), receipt.getValue("url").jsonPrimitive.content)
            assertEquals("true", receipt.getValue("urlTruncated").jsonPrimitive.content)
            assertEquals("true", receipt.getValue("originTruncated").jsonPrimitive.content)
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, receipt))
            assertTrue(receipt.toString().toByteArray().size <= descriptor.maxOutputBytes)
        }
    }

    @Test
    fun historyValidatesDirectionAndPreservesFailureBoundaries() {
        val executor = BrowserHistoryTool.executor(bridge)
        val origin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "1", "browser")
        val descriptor = BrowserHistoryTool.descriptor(origin)
        assertEquals(com.hilex.core.model.ToolOperationClass.LOCAL_MUTATION, descriptor.operationClass)
        for (direction in listOf(null, "reload")) {
            val args =
                buildJsonObject {
                    put("tabId", "t1")
                    if (direction != null) put("direction", direction)
                }
            assertTrue(ToolSchemaValidator.validate(descriptor.inputSchema, args) != ToolSchemaValidation.Valid)
            assertTrue(failed(executor.execute(call(BrowserHistoryTool.NAME, args))).sideEffectFree)
        }
        val args =
            buildJsonObject {
                put("tabId", "t1")
                put("direction", "forward")
            }
        val move = call(BrowserHistoryTool.NAME, args)
        val cancelled =
            move.copy(
                cancel =
                    object : CancelSignal {
                        override fun isCancelled() = true
                    },
            )
        assertEquals(ToolExecutorResult.Cancelled, executor.execute(cancelled))
        assertTrue(bridge.historyCalls.isEmpty())
        assertTrue(failed(executor.execute(move)).sideEffectFree)
        bridge.forwardResult = bridge.forwardResult.copy(status = HistStatus.TIMED_OUT)
        assertEquals(ToolExecutorResult.TimedOut, executor.execute(move))
        assertEquals(listOf("forward:t1", "forward:t1"), bridge.historyCalls)
    }

    @Test
    fun reloadUnknownTabIsAFailClosedFailure() {
        bridge.reloadResult = ReloadOutcome(ReloadStatus.NO_TAB, "", "", "")
        val f =
            failed(
                run(
                    BrowserReloadTool.NAME,
                    BrowserReloadTool.executor(bridge),
                    buildJsonObject { put("tabId", JsonPrimitive("nope")) },
                ),
            )
        assertTrue(f.detail.contains("unknown tab"))
        assertTrue(f.sideEffectFree)
    }

    // ── click / type: the token + sensitive-field outcomes ─────────────────────────────

    @Test
    fun clickPerformedEmitsPerformedWithAnEmptyReason() {
        bridge.clickResult = ActionOutcome(ActionStatus.PERFORMED, 3, "button", "button", "")
        val out =
            json(
                run(
                    BrowserClickTool.NAME,
                    BrowserClickTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("t1"))
                        put("token", JsonPrimitive("tok"))
                    },
                ),
            )
        assertEquals("performed", out.getValue("status").jsonPrimitive.content)
        assertEquals("3", out.getValue("nodeIndex").jsonPrimitive.content)
        assertEquals("", out.getValue("reason").jsonPrimitive.content)
    }

    @Test
    fun clickRefusedEmitsTheRefusalCategoryNeverPerformed() {
        bridge.clickResult = ActionOutcome(ActionStatus.REFUSED, 5, "input", "field", "payment")
        val out =
            json(
                run(
                    BrowserClickTool.NAME,
                    BrowserClickTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("t1"))
                        put("token", JsonPrimitive("tok"))
                    },
                ),
            )
        assertEquals("refused", out.getValue("status").jsonPrimitive.content)
        assertEquals("payment", out.getValue("reason").jsonPrimitive.content)
    }

    @Test
    fun clickStaleTokenIsACompletedStaleTokenNotAFailure() {
        bridge.clickResult = ActionOutcome(ActionStatus.STALE_TOKEN, -1, "", "", "unknown-token")
        val out =
            json(
                run(
                    BrowserClickTool.NAME,
                    BrowserClickTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("t1"))
                        put("token", JsonPrimitive("tok"))
                    },
                ),
            )
        assertEquals("stale-token", out.getValue("status").jsonPrimitive.content)
        assertEquals("unknown-token", out.getValue("reason").jsonPrimitive.content)
    }

    @Test
    fun clickUnknownTabIsAFailClosedFailure() {
        bridge.clickResult = ActionOutcome(ActionStatus.NO_TAB, -1, "", "", "")
        val f =
            failed(
                run(
                    BrowserClickTool.NAME,
                    BrowserClickTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("nope"))
                        put("token", JsonPrimitive("tok"))
                    },
                ),
            )
        assertTrue(f.detail.contains("unknown tab"))
        assertTrue(f.sideEffectFree)
    }

    @Test
    fun clickErrorIsATerminalFailure() {
        bridge.clickResult = ActionOutcome(ActionStatus.ERROR, 1, "input", "field", "bad result")
        val f =
            failed(
                run(
                    BrowserClickTool.NAME,
                    BrowserClickTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("t1"))
                        put("token", JsonPrimitive("tok"))
                    },
                ),
            )
        assertEquals("bad result", f.detail)
    }

    @Test
    fun textModesShareOnePublishedToolAndKeepActionBoundaries() {
        val origin =
            com.hilex.tools.framework.ToolOrigin
                .PluginOrigin("browser", "1", "browser")
        val bindings = BrowserTools.bindings(bridge, origin)
        assertEquals(18, bindings.size)
        assertEquals(1, bindings.count { it.descriptor.name.value == BrowserTypeTool.NAME })
        val descriptor = bindings.single { it.descriptor.name.value == BrowserTypeTool.NAME }.descriptor
        assertEquals(com.hilex.tools.framework.Idempotency.NON_IDEMPOTENT, descriptor.idempotency)
        assertEquals(com.hilex.core.model.ToolOperationClass.EXTERNAL_ACTION, descriptor.operationClass)
        val args =
            buildJsonObject {
                put("tabId", "t1")
                put("token", "tok")
                put("text", "literal")
                put("mode", "append")
            }
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, args))
        run(BrowserTypeTool.NAME, BrowserTypeTool.executor(bridge), args)
        assertEquals(BrowserNodeAction.APPEND, bridge.lastNodeAction)
        assertEquals("literal", bridge.lastNodeValue)
        bridge.lastNodeAction = null
        run(BrowserTypeTool.NAME, BrowserTypeTool.executor(bridge), JsonObject(args - "mode"))
        assertEquals(null, bridge.lastNodeAction)
        val invalid = JsonObject(args + ("mode" to JsonPrimitive("submit")))
        assertTrue(ToolSchemaValidator.validate(descriptor.inputSchema, invalid) != ToolSchemaValidation.Valid)
        assertTrue(failed(run(BrowserTypeTool.NAME, BrowserTypeTool.executor(bridge), invalid)).sideEffectFree)
        assertEquals(null, bridge.lastNodeAction)
    }

    @Test
    fun appendRefusalAndUnknownKeepExistingOutcomeSemantics() {
        val args =
            buildJsonObject {
                put("tabId", "t1")
                put("token", "tok")
                put("text", "x")
                put("mode", "append")
            }
        bridge.clickResult = ActionOutcome(ActionStatus.REFUSED, 1, "input", "field", "sensitive")
        val result = json(run(BrowserTypeTool.NAME, BrowserTypeTool.executor(bridge), args))
        assertEquals("refused", result.getValue("status").jsonPrimitive.content)
        bridge.clickResult = ActionOutcome(ActionStatus.UNKNOWN, 1, "input", "field", "")
        assertTrue(failed(run(BrowserTypeTool.NAME, BrowserTypeTool.executor(bridge), args)).requiresReview)
    }

    @Test
    fun typeTimeoutIsATimedOutResult() {
        bridge.typeResult = ActionOutcome(ActionStatus.TIMED_OUT, 1, "", "", "")
        val r =
            run(
                BrowserTypeTool.NAME,
                BrowserTypeTool.executor(bridge),
                buildJsonObject {
                    put("tabId", JsonPrimitive("t1"))
                    put("token", JsonPrimitive("tok"))
                    put("text", JsonPrimitive("x"))
                },
            )
        assertEquals(ToolExecutorResult.TimedOut, r)
    }

    // ── snapshot / find ────────────────────────────────────────────────────────────────

    @Test
    fun snapshotFailureIsAFailClosedFailure() {
        bridge.snapshotResult = SnapshotOutcome(false, "t1", "", "", "", 0, "", false, 0, emptyList(), "no page")
        val f =
            failed(
                run(
                    BrowserSnapshotTool.NAME,
                    BrowserSnapshotTool.executor(bridge),
                    buildJsonObject { put("tabId", JsonPrimitive("t1")) },
                ),
            )
        assertTrue(f.detail.contains("no page"))
        assertTrue(f.sideEffectFree)
    }

    @Test
    fun findWithoutASnapshotIsAFailClosedFailure() {
        bridge.findResult = FindOutcome(false, "t1", "x", 0, emptyList(), "no snapshot yet")
        val f =
            failed(
                run(
                    BrowserFindTool.NAME,
                    BrowserFindTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("t1"))
                        put("query", JsonPrimitive("x"))
                    },
                ),
            )
        assertTrue(f.detail.contains("no snapshot yet"))
        assertTrue(f.sideEffectFree)
    }

    // ── scroll / screenshot ────────────────────────────────────────────────────────────

    @Test
    fun scrollNoPageIsAFailClosedFailure() {
        bridge.scrollResult = ScrollOutcome(ScrollStatus.NO_PAGE, 0, 100, "")
        val f =
            failed(
                run(
                    BrowserScrollTool.NAME,
                    BrowserScrollTool.executor(bridge),
                    buildJsonObject {
                        put("tabId", JsonPrimitive("t1"))
                        put("dx", JsonPrimitive(0))
                        put("dy", JsonPrimitive(100))
                    },
                ),
            )
        assertEquals("no scrollable page in that tab", f.detail)
        assertTrue(f.sideEffectFree)
    }

    @Test
    fun screenshotSharesTheTypedImagePreparationChannel() {
        bridge.screenshotResult =
            ScreenshotOutcome(ScreenshotStatus.SAVED, "scope:app:output/s.png", 128, "a".repeat(64), "")
        val image =
            com.hilex.core.model
                .VisualArtifact("art", "b".repeat(64), "image/png", 128, 16, 16)
        val preparation =
            com.hilex.tools.framework.ToolVisualPreparation { _, reference, sha ->
                assertEquals("scope:app:output/s.png", reference)
                assertEquals("a".repeat(64), sha)
                image
            }
        val result =
            run(
                BrowserScreenshotTool.NAME,
                BrowserScreenshotTool.executor(bridge, preparation),
                buildJsonObject { put("tabId", JsonPrimitive("t1")) },
            ) as ToolExecutorResult.Completed
        assertEquals(image, result.visualArtifact)
        assertEquals(
            "true",
            result.output.jsonObject
                .getValue("pixelsAttached")
                .jsonPrimitive.content,
        )
    }

    @Test
    fun screenshotSavedDoesNotClaimPixelsWhenVisionIsUnavailable() {
        bridge.screenshotResult =
            ScreenshotOutcome(ScreenshotStatus.SAVED, "scope:app:output/s.png", 128, "a".repeat(64), "")
        val preparation =
            com.hilex.tools.framework.ToolVisualPreparation { _, _, _ ->
                throw com.hilex.tools.framework
                    .VisualPreparationException("VISION_UNAVAILABLE")
            }
        val result =
            run(
                BrowserScreenshotTool.NAME,
                BrowserScreenshotTool.executor(bridge, preparation),
                buildJsonObject { put("tabId", JsonPrimitive("t1")) },
            ) as ToolExecutorResult.Completed
        org.junit.Assert.assertNull(result.visualArtifact)
        assertTrue(
            result.output.jsonObject
                .getValue("reason")
                .jsonPrimitive.content
                .contains("pixels not delivered"),
        )
    }

    @Test
    fun screenshotSavedEmitsTheModelSafeReferenceAndAudit() {
        bridge.screenshotResult =
            ScreenshotOutcome(ScreenshotStatus.SAVED, "scope:app:output/browser-1.png", 2048L, "ab12", "")
        val r =
            run(
                BrowserScreenshotTool.NAME,
                BrowserScreenshotTool.executor(bridge),
                buildJsonObject { put("tabId", JsonPrimitive("t1")) },
            )
        val out = json(r)
        assertEquals("saved", out.getValue("status").jsonPrimitive.content)
        assertEquals("scope:app:output/browser-1.png", out.getValue("reference").jsonPrimitive.content)
        assertEquals("2048", out.getValue("sizeBytes").jsonPrimitive.content)
        assertEquals("ab12", out.getValue("sha256").jsonPrimitive.content)
        // The audit detail mirrors the reference; the model output never carries a raw path.
        val c = r as ToolExecutorResult.Completed
        assertEquals(
            "scope:app:output/browser-1.png",
            c.auditDetail
                ?.getValue("reference")
                ?.jsonPrimitive
                ?.content,
        )
    }

    @Test
    fun screenshotNoPageIsAFailClosedFailure() {
        bridge.screenshotResult = ScreenshotOutcome(ScreenshotStatus.NO_PAGE, "", 0L, "", "")
        val f =
            failed(
                run(
                    BrowserScreenshotTool.NAME,
                    BrowserScreenshotTool.executor(bridge),
                    buildJsonObject { put("tabId", JsonPrimitive("t1")) },
                ),
            )
        assertEquals("no captured page in that tab", f.detail)
        assertTrue(f.sideEffectFree)
    }

    // ── download ─────────────────────────────────────────────────────────────────────────

    @Test
    fun downloadSavedEmitsAllFieldsWithAnAuditReference() {
        bridge.downloadResult =
            DownloadOutcome(
                DownloadToolStatus.SAVED,
                "report.bin",
                "https://a.example/files/report.bin",
                "scope:app:output/report.bin",
                4096L,
                "ab12",
                "application/octet-stream",
                "",
            )
        val r =
            run(
                BrowserDownloadTool.NAME,
                BrowserDownloadTool.executor(bridge),
                buildJsonObject {
                    put("url", JsonPrimitive("https://a.example/files/report.bin"))
                    put("suggestedName", JsonPrimitive("hint.bin"))
                },
            )
        val out = json(r)
        assertEquals("saved", out.getValue("status").jsonPrimitive.content)
        assertEquals("report.bin", out.getValue("fileName").jsonPrimitive.content)
        assertEquals("https://a.example/files/report.bin", out.getValue("finalUrl").jsonPrimitive.content)
        assertEquals("scope:app:output/report.bin", out.getValue("reference").jsonPrimitive.content)
        assertEquals("4096", out.getValue("sizeBytes").jsonPrimitive.content)
        assertEquals("ab12", out.getValue("sha256").jsonPrimitive.content)
        assertEquals("application/octet-stream", out.getValue("contentType").jsonPrimitive.content)
        assertEquals("", out.getValue("reason").jsonPrimitive.content)
        val c = r as ToolExecutorResult.Completed
        assertEquals(
            "scope:app:output/report.bin",
            c.auditDetail
                ?.getValue("reference")
                ?.jsonPrimitive
                ?.content,
        )
    }

    @Test
    fun downloadRefusedEmitsTheReasonWithAnEmptyPayload() {
        bridge.downloadResult =
            DownloadOutcome(
                DownloadToolStatus.REFUSED,
                "",
                "https://a.example/files/x.apk",
                "",
                0L,
                "",
                "",
                "type",
            )
        val out =
            json(
                run(
                    BrowserDownloadTool.NAME,
                    BrowserDownloadTool.executor(bridge),
                    buildJsonObject { put("url", JsonPrimitive("https://a.example/files/x.apk")) },
                ),
            )
        assertEquals("refused", out.getValue("status").jsonPrimitive.content)
        assertEquals("type", out.getValue("reason").jsonPrimitive.content)
        assertEquals("", out.getValue("fileName").jsonPrimitive.content)
        assertEquals("", out.getValue("reference").jsonPrimitive.content)
        assertEquals("0", out.getValue("sizeBytes").jsonPrimitive.content)
    }

    @Test
    fun downloadTimeoutIsATimedOutResult() {
        bridge.downloadResult =
            DownloadOutcome(DownloadToolStatus.TIMED_OUT, "", "", "", 0L, "", "", "timed-out")
        val r =
            run(
                BrowserDownloadTool.NAME,
                BrowserDownloadTool.executor(bridge),
                buildJsonObject { put("url", JsonPrimitive("https://a.example/slow")) },
            )
        assertEquals(ToolExecutorResult.TimedOut, r)
    }

    @Test
    fun downloadErrorIsAFailureCarryingTheReason() {
        bridge.downloadResult = DownloadOutcome(DownloadToolStatus.ERROR, "", "", "", 0L, "", "", "boom")
        val f =
            failed(
                run(
                    BrowserDownloadTool.NAME,
                    BrowserDownloadTool.executor(bridge),
                    buildJsonObject { put("url", JsonPrimitive("https://a.example/x")) },
                ),
            )
        assertEquals("boom", f.detail)
    }

    @Test
    fun downloadErrorWithAnEmptyReasonFallsBackToAStableMessage() {
        bridge.downloadResult = DownloadOutcome(DownloadToolStatus.ERROR, "", "", "", 0L, "", "", "")
        val f =
            failed(
                run(
                    BrowserDownloadTool.NAME,
                    BrowserDownloadTool.executor(bridge),
                    buildJsonObject { put("url", JsonPrimitive("https://a.example/x")) },
                ),
            )
        assertEquals("download failed", f.detail)
    }

    @Test
    fun downloadRequiresAStringUrl() {
        val f =
            failed(
                run(
                    BrowserDownloadTool.NAME,
                    BrowserDownloadTool.executor(bridge),
                    buildJsonObject { put("url", JsonPrimitive(42)) },
                ),
            )
        assertTrue(f.detail.contains("'url' must be a string"))
    }

    @Test
    fun downloadSuggestedNameIsOptional() {
        bridge.downloadResult =
            DownloadOutcome(
                DownloadToolStatus.SAVED,
                "report.bin",
                "https://a.example/files/report.bin",
                "scope:app:output/report.bin",
                12L,
                "ab12",
                "",
                "",
            )
        val out =
            json(
                run(
                    BrowserDownloadTool.NAME,
                    BrowserDownloadTool.executor(bridge),
                    buildJsonObject { put("url", JsonPrimitive("https://a.example/files/report.bin")) },
                ),
            )
        assertEquals("saved", out.getValue("status").jsonPrimitive.content)
        assertEquals("report.bin", out.getValue("fileName").jsonPrimitive.content)
    }

    /** Returns one canned outcome per port method; each test sets the field it exercises. */
    private class FakeBridge : BrowserToolBridge {
        var savedEngine: SearchEngine? = SearchEngines.GOOGLE

        override fun persistedSearchEngine() = savedEngine

        var uploadResult = BrowserUploadOutcome(ActionOutcome(ActionStatus.REFUSED, -1, "", "", "fixture"))

        override fun upload(
            request: BrowserUploadRequest,
            isActive: () -> Boolean,
        ) = uploadResult

        var tabsContext: BrowserObservationContext? = null
        var tabsResult: BrowserTabsOutcome = BrowserTabsOutcome(emptyList(), false, false)
        var waitRequest: BrowserWaitRequest? = null
        var waitResult: BrowserWaitOutcome = BrowserWaitOutcome(BrowserWaitStatus.TIMED_OUT)
        var openResult: OpenOutcome = OpenOutcome("t1", "https://example.com/", "example.com")
        var navResult: NavigateOutcome =
            NavigateOutcome(NavStatus.STARTED, "https://example.com/", "example.com", "")
        var backResult: HistoryOutcome =
            HistoryOutcome(HistStatus.MOVED, "https://example.com/", "example.com", true, false, "")
        var reloadResult: ReloadOutcome =
            ReloadOutcome(ReloadStatus.RELOADED, "https://example.com/", "example.com", "")
        var snapshotResult: SnapshotOutcome =
            SnapshotOutcome(
                true,
                "t1",
                "https://example.com/",
                "Example",
                "example.com",
                1,
                "fp",
                false,
                0,
                emptyList(),
                "",
            )
        var findResult: FindOutcome = FindOutcome(true, "t1", "x", 0, emptyList(), "")
        var clickResult: ActionOutcome = ActionOutcome(ActionStatus.PERFORMED, 0, "button", "button", "")
        var lastNodeAction: BrowserNodeAction? = null
        var lastNodeValue: String? = null
        var typeResult: ActionOutcome = ActionOutcome(ActionStatus.PERFORMED, 0, "input", "field", "")
        var scrollResult: ScrollOutcome = ScrollOutcome(ScrollStatus.SCROLLED, 0, 100, "")
        var screenshotResult: ScreenshotOutcome =
            ScreenshotOutcome(ScreenshotStatus.SAVED, "scope:app:output/browser-x.png", 1L, "sha", "")
        var downloadResult: DownloadOutcome =
            DownloadOutcome(
                DownloadToolStatus.SAVED,
                "x.bin",
                "https://a.example/file.bin",
                "scope:app:output/x.bin",
                1L,
                "sha",
                "application/octet-stream",
                "",
            )

        var echoOpenUrl = false
        var navigateUrl: String? = null
        var openUrl: String? = null
        var openSession: String? = null

        override fun open(
            url: String,
            sessionId: String?,
            isActive: () -> Boolean,
        ): OpenOutcome {
            openUrl = url
            openSession = sessionId
            return if (echoOpenUrl) openResult.copy(url = url) else openResult
        }

        override fun tabs(context: BrowserObservationContext): BrowserTabsOutcome {
            tabsContext = context
            return tabsResult
        }

        override fun waitFor(request: BrowserWaitRequest): BrowserWaitOutcome {
            waitRequest = request
            return waitResult
        }

        override fun navigate(
            tabId: String,
            url: String,
        ): NavigateOutcome {
            navigateUrl = url
            return navResult
        }

        val historyCalls = mutableListOf<String>()

        override fun back(tabId: String): HistoryOutcome {
            historyCalls += "back:$tabId"
            return backResult
        }

        var forwardResult = HistoryOutcome(HistStatus.NO_TAB, "", "", false, false, "")

        override fun forward(tabId: String): HistoryOutcome {
            historyCalls += "forward:$tabId"
            return forwardResult
        }

        override fun reload(tabId: String): ReloadOutcome = reloadResult

        var snapshotCalls = 0

        override fun snapshot(tabId: String): SnapshotOutcome {
            snapshotCalls++
            return snapshotResult
        }

        override fun find(
            tabId: String,
            query: String,
        ): FindOutcome = findResult

        override fun click(
            tabId: String,
            token: String,
        ): ActionOutcome = clickResult

        override fun nodeAction(
            tabId: String,
            token: String,
            action: BrowserNodeAction,
            value: String,
            isActive: () -> Boolean,
        ): ActionOutcome {
            lastNodeAction = action
            lastNodeValue = value
            return click(tabId, token)
        }

        override fun type(
            tabId: String,
            token: String,
            text: String,
        ): ActionOutcome = typeResult

        override fun scroll(
            tabId: String,
            dx: Int,
            dy: Int,
        ): ScrollOutcome = scrollResult

        override fun screenshot(tabId: String): ScreenshotOutcome = screenshotResult

        override fun download(
            url: String,
            suggestedName: String,
        ): DownloadOutcome = downloadResult
    }
}
