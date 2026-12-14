package com.hilex.tools.browser

import com.hilex.core.model.ToolName
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.buildJsonObject

/** Closed action vocabulary, not page-supplied executable code. */
enum class BrowserNodeAction(
    val parameter: String?,
) {
    APPEND("text"),
    SELECT("value"),
    PRESS("key"),
    SUBMIT(null),
}

object BrowserNodeActionTool {
    val keys: List<String> =
        listOf("Enter", "Escape", "Tab", "ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight", "Space")

    fun descriptor(
        origin: ToolOrigin.PluginOrigin,
        action: BrowserNodeAction,
    ): ToolDescriptor {
        val (name, help) =
            when (action) {
                BrowserNodeAction.APPEND -> {
                    return BrowserTypeTool.descriptor(origin)
                }

                BrowserNodeAction.SELECT -> {
                    "browser_select" to
                        "Select one enabled option by exact value or label. Ambiguous or multi-select input is refused."
                }

                BrowserNodeAction.PRESS -> {
                    "browser_press" to
                        "Dispatch synthetic keydown/keyup to the node. No native default action is implied."
                }

                BrowserNodeAction.SUBMIT -> {
                    "browser_submit" to
                        "Request form submission using the named enabled submit button and native validation."
                }
            }
        return BrowserClickTool
            .descriptor(origin)
            .copy(
                name = ToolName(name),
                description =
                    help +
                        " Requires a fresh snapshot token; sensitive fields are refused. " +
                        "Performed reports DOM dispatch. Observe the page to verify the result before proceeding; " +
                        "never automatically replay an uncertain action. " +
                        "Use browser_submit for form submission. Pressing Enter only dispatches key events.",
                inputSchema =
                    objectSchema(
                        buildJsonObject {
                            put("tabId", stringSchema(MAX_TAB_ID, "The tab the token belongs to."))
                            put("token", stringSchema(MAX_TOKEN, "The node token from the most recent snapshot."))
                            action.parameter?.let { parameter ->
                                put(
                                    parameter,
                                    if (action == BrowserNodeAction.PRESS) {
                                        enumSchema(
                                            keys,
                                            "Synthetic key (${keys.joinToString()}). No native default behavior.",
                                        )
                                    } else {
                                        stringSchema(MAX_TYPE_TEXT, "Exact option value or visible label.")
                                    },
                                )
                            }
                        },
                        listOfNotNull("tabId", "token", action.parameter),
                    ),
            ).let { descriptor ->
                if (action == BrowserNodeAction.SUBMIT) {
                    descriptor.withModelInputShape(fieldDescriptions = true)
                } else {
                    descriptor.withModelInputShape("additionalProperties", fieldDescriptions = true)
                }
            }
    }

    fun executor(
        bridge: BrowserToolBridge,
        action: BrowserNodeAction,
    ): ToolExecutor =
        object : ToolExecutor {
            @Suppress("ReturnCount")
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                val tab =
                    strArg(call.args, "tabId", MAX_TAB_ID)
                        ?: return ToolExecutorResult.Failed("invalid tabId", sideEffectFree = true)
                val token =
                    strArg(call.args, "token", MAX_TOKEN)
                        ?: return ToolExecutorResult.Failed("invalid token", sideEffectFree = true)
                val value = action.parameter?.let { strArg(call.args, it, MAX_TYPE_TEXT) } ?: ""
                if (action.parameter != null && strArg(call.args, action.parameter, MAX_TYPE_TEXT) == null) {
                    return ToolExecutorResult.Failed("missing action value", sideEffectFree = true)
                }
                if (action == BrowserNodeAction.PRESS && value !in keys) {
                    return ToolExecutorResult.Failed("unsupported key", sideEffectFree = true)
                }
                return actionResult(
                    bridge.nodeAction(tab, token, action, value) {
                        !call.cancel.isCancelled() && !Thread.currentThread().isInterrupted &&
                            System.currentTimeMillis() < call.deadline.toEpochMilli()
                    },
                )
            }
        }
}
