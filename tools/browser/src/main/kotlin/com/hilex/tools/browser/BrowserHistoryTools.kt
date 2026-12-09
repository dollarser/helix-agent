package com.hilex.tools.browser

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.time.Duration.Companion.seconds

object BrowserHistoryTool {
    const val NAME: String = "browser_history"
    const val VERSION: Int = 1

    fun descriptor(origin: ToolOrigin.PluginOrigin): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Move one step back or forward in a browser tab's history. Returns the resulting URL and the " +
                    "tab's canGoBack / canGoForward flags.",
            inputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put("tabId", stringSchema(MAX_TAB_ID, "The browser tab whose history to traverse."))
                            put("direction", enumSchema(listOf("back", "forward"), "Direction to move in tab history."))
                        },
                    required = listOf("tabId", "direction"),
                ),
            outputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put("status", enumSchema(listOf(ST_HIST_MOVED, ST_HIST_NO_CHANGE), "moved, or no-change."))
                            put("url", stringSchema(MAX_URL, "Resulting page URL or its prefix."))
                            put("urlTruncated", booleanSchema("URL is only a prefix when true."))
                            put("origin", stringSchema(MAX_ORIGIN, "Resulting origin or its prefix."))
                            put("originTruncated", booleanSchema("Origin is only a prefix when true."))
                            put("canGoBack", booleanSchema("Whether the tab can go back further."))
                            put("canGoForward", booleanSchema("Whether the tab can go forward."))
                            put("reason", stringSchema(MAX_DETAIL_CHARS, "An explanatory note; empty on success."))
                        },
                    required =
                        listOf(
                            "status",
                            "url",
                            "urlTruncated",
                            "origin",
                            "originTruncated",
                            "canGoBack",
                            "canGoForward",
                            "reason",
                        ),
                ),
            operationClass = ToolOperationClass.LOCAL_MUTATION,
            timeout = 15.seconds,
            maxOutputBytes = NAVIGATION_RECEIPT_BYTES,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = origin,
            discovery = ToolDiscoveryHints(category = "browser"),
        ).withModelInputShape("direction.enum", "additionalProperties", fieldDescriptions = true)

    fun executor(bridge: BrowserToolBridge): ToolExecutor =
        object : ToolExecutor {
            @Suppress("ReturnCount")
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                val tabId =
                    strArg(call.args, "tabId", MAX_TAB_ID)
                        ?: return ToolExecutorResult.Failed(
                            "invalid 'browser_history' arguments: 'tabId' must be a string",
                            sideEffectFree = true,
                        )
                return when (strArg(call.args, "direction", "forward".length)) {
                    "back" -> historyResult(bridge.back(tabId))
                    "forward" -> historyResult(bridge.forward(tabId))
                    else -> ToolExecutorResult.Failed("direction must be back or forward", sideEffectFree = true)
                }
            }
        }
}

private fun historyResult(out: HistoryOutcome): ToolExecutorResult =
    when (out.status) {
        HistStatus.MOVED,
        HistStatus.NO_CHANGE,
        -> {
            ToolExecutorResult.Completed(
                buildJsonObject {
                    put(
                        "status",
                        JsonPrimitive(
                            if (out.status ==
                                HistStatus.MOVED
                            ) {
                                ST_HIST_MOVED
                            } else {
                                ST_HIST_NO_CHANGE
                            },
                        ),
                    )
                    putLocation(out.url, out.origin)
                    put("canGoBack", JsonPrimitive(out.canGoBack))
                    put("canGoForward", JsonPrimitive(out.canGoForward))
                    put("reason", JsonPrimitive(metadataPrefix(out.reason, MAX_DETAIL_CHARS)))
                },
            )
        }

        HistStatus.NO_TAB -> {
            ToolExecutorResult.Failed("unknown tab: no such browser tab", sideEffectFree = true)
        }

        HistStatus.TIMED_OUT -> {
            ToolExecutorResult.TimedOut
        }
    }

// ===========================================================================
// browser_reload
// ===========================================================================
object BrowserReloadTool {
    const val NAME: String = "browser_reload"
    const val VERSION: Int = 1

    fun descriptor(origin: ToolOrigin.PluginOrigin): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description = "Reload a browser tab's current (committed) page. Returns the resulting URL.",
            inputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put("tabId", stringSchema(MAX_TAB_ID, "The tab to reload."))
                        },
                    required = listOf("tabId"),
                ),
            outputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put(
                                "status",
                                enumSchema(listOf(ST_RELOAD_RELOADED, ST_RELOAD_NO_CHANGE), "reloaded, or no-change."),
                            )
                            put("url", stringSchema(MAX_URL, "Resulting page URL or its prefix."))
                            put("urlTruncated", booleanSchema("URL is only a prefix when true."))
                            put("origin", stringSchema(MAX_ORIGIN, "Resulting origin or its prefix."))
                            put("originTruncated", booleanSchema("Origin is only a prefix when true."))
                            put("reason", stringSchema(MAX_DETAIL_CHARS, "An explanatory note; empty on success."))
                        },
                    required = listOf("status", "url", "urlTruncated", "origin", "originTruncated", "reason"),
                ),
            operationClass = ToolOperationClass.NETWORK,
            timeout = 30.seconds,
            maxOutputBytes = NAVIGATION_RECEIPT_BYTES,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = origin,
            discovery = ToolDiscoveryHints(category = "browser"),
        ).withModelInputShape("additionalProperties", fieldDescriptions = true)

    fun executor(bridge: BrowserToolBridge): ToolExecutor =
        object : ToolExecutor {
            @Suppress("ReturnCount")
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                val tabId =
                    strArg(call.args, "tabId", MAX_TAB_ID)
                        ?: return ToolExecutorResult.Failed(
                            "invalid 'browser_reload' arguments: 'tabId' must be a string",
                        )
                val out = bridge.reload(tabId)
                val status = if (out.status == ReloadStatus.RELOADED) ST_RELOAD_RELOADED else ST_RELOAD_NO_CHANGE
                return when (out.status) {
                    ReloadStatus.RELOADED,
                    ReloadStatus.NO_CHANGE,
                    -> {
                        ToolExecutorResult.Completed(
                            buildJsonObject {
                                put("status", JsonPrimitive(status))
                                putLocation(out.url, out.origin)
                                put("reason", JsonPrimitive(metadataPrefix(out.reason, MAX_DETAIL_CHARS)))
                            },
                        )
                    }

                    ReloadStatus.NO_TAB -> {
                        ToolExecutorResult.Failed("unknown tab: no such browser tab", sideEffectFree = true)
                    }

                    ReloadStatus.TIMED_OUT -> {
                        ToolExecutorResult.TimedOut
                    }
                }
            }
        }
}
