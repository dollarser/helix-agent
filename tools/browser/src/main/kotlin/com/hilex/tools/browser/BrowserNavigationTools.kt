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
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.time.Duration.Companion.seconds

// Navigation arguments are persisted in full. Bound input independently from receipt display.
internal const val MAX_NAVIGATION_URL_POINTS = 64 * 1024

private fun navigationUrl(call: ExecutableToolCall): String? =
    (call.args["url"] as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?.takeIf { it.codePointCount(0, it.length) <= MAX_NAVIGATION_URL_POINTS }

object BrowserOpenTool {
    const val NAME: String = "browser_open"
    const val VERSION: Int = 1

    fun descriptor(origin: ToolOrigin.PluginOrigin): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Open a new Hilex in-app browser tab, select it, and navigate it to an http/https " +
                    "URL. Returns the new tab id; pass it to the other browser tools. An empty " +
                    "url opens a blank tab. Use browser_navigate to reuse an existing tab. " +
                    "Opening a tab does not prove page loading; use browser_snapshot to inspect it.",
            inputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put(
                                "url",
                                stringSchema(
                                    MAX_NAVIGATION_URL_POINTS,
                                    "The destination URL (http/https), or empty for a blank tab.",
                                ),
                            )
                        },
                    required = listOf("url"),
                ),
            outputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put("tabId", stringSchema(MAX_TAB_ID, "The id of the new tab."))
                            put(
                                "url",
                                stringSchema(MAX_URL, "The requested navigation target, not proof the page loaded."),
                            )
                            put(
                                "origin",
                                stringSchema(MAX_ORIGIN, "Target origin (about:blank / data:opaque for non-http)."),
                            )
                            put("urlTruncated", booleanSchema("URL is only a prefix when true."))
                            put("originTruncated", booleanSchema("Origin is only a prefix when true."))
                        },
                    required = listOf("tabId", "url", "origin", "urlTruncated", "originTruncated"),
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
                val url =
                    navigationUrl(call)
                        ?: return ToolExecutorResult.Failed(
                            "Expected a URL string of at most $MAX_NAVIGATION_URL_POINTS code points",
                            sideEffectFree = true,
                        )
                val out = bridge.open(url, call.sessionId)
                out.failureReason?.let { return ToolExecutorResult.Failed(it) }
                return ToolExecutorResult.Completed(
                    buildJsonObject {
                        put("tabId", JsonPrimitive(out.tabId))
                        putLocation(out.url, out.origin)
                    },
                )
            }
        }
}

// ===========================================================================
// browser_navigate
// ===========================================================================
object BrowserNavigateTool {
    const val NAME: String = "browser_navigate"
    const val VERSION: Int = 1

    fun descriptor(origin: ToolOrigin.PluginOrigin): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Navigate an existing browser tab to an http/https URL through the URL policy. " +
                    "Reports whether the navigation started, was denied by policy (with the reason), " +
                    "or the tab is unknown. Use browser_snapshot after navigation to inspect actual page content.",
            inputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put(
                                "tabId",
                                stringSchema(
                                    MAX_TAB_ID,
                                    "Exact tabId returned by browser_tabs, browser_open or browser_search.",
                                ),
                            )
                            put("url", stringSchema(MAX_NAVIGATION_URL_POINTS, "The destination URL (http/https)."))
                        },
                    required = listOf("tabId", "url"),
                ),
            outputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put(
                                "status",
                                enumSchema(listOf(ST_NAV_STARTED, ST_NAV_DENIED), "started, or denied by policy."),
                            )
                            put(
                                "url",
                                stringSchema(
                                    MAX_URL,
                                    "The requested navigation target; empty on denial, not proof of page loading.",
                                ),
                            )
                            put("origin", stringSchema(MAX_ORIGIN, "The target origin; empty on denial."))
                            put(
                                "reason",
                                stringSchema(MAX_DETAIL_CHARS, "The policy denial reason; empty when started."),
                            )
                            put("urlTruncated", booleanSchema("URL is only a prefix when true."))
                            put("originTruncated", booleanSchema("Origin is only a prefix when true."))
                        },
                    required = listOf("status", "url", "origin", "urlTruncated", "originTruncated", "reason"),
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
                            "invalid 'browser_navigate' arguments: 'tabId' must be a string",
                        )
                val url =
                    navigationUrl(call)
                        ?: return ToolExecutorResult.Failed(
                            "Expected a URL string of at most $MAX_NAVIGATION_URL_POINTS code points",
                        )
                val out = bridge.navigate(tabId, url)
                return when (out.status) {
                    NavStatus.STARTED -> {
                        ToolExecutorResult.Completed(
                            buildJsonObject {
                                put("status", JsonPrimitive(ST_NAV_STARTED))
                                putLocation(out.url, out.origin)
                                put("reason", JsonPrimitive(""))
                            },
                        )
                    }

                    NavStatus.DENIED -> {
                        ToolExecutorResult.Completed(
                            buildJsonObject {
                                put("status", JsonPrimitive(ST_NAV_DENIED))
                                putLocation("", "")
                                put("reason", JsonPrimitive(metadataPrefix(out.reason, MAX_DETAIL_CHARS)))
                            },
                        )
                    }

                    NavStatus.NO_TAB -> {
                        ToolExecutorResult.Failed("unknown tab: no such browser tab", sideEffectFree = true)
                    }

                    NavStatus.TIMED_OUT -> {
                        ToolExecutorResult.TimedOut
                    }
                }
            }
        }
}

// JSON control characters can occupy six bytes per UTF-16 unit, plus keys and flags.
internal const val NAVIGATION_RECEIPT_BYTES = 6L * (MAX_URL + MAX_ORIGIN + MAX_DETAIL_CHARS) + 256

internal fun JsonObjectBuilder.putLocation(
    url: String,
    origin: String,
) {
    val urlPrefix = metadataPrefix(url, MAX_URL)
    val originPrefix = metadataPrefix(origin, MAX_ORIGIN)
    put("url", JsonPrimitive(urlPrefix))
    put("urlTruncated", JsonPrimitive(urlPrefix != url))
    put("origin", JsonPrimitive(originPrefix))
    put("originTruncated", JsonPrimitive(originPrefix != origin))
}
