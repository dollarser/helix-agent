package com.hilex.extensions.mobileuse.tools

import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
import com.hilex.core.model.AgentMode
import com.hilex.extensions.mobileuse.AutomationTermination
import com.hilex.extensions.mobileuse.automation.AutomationDeviceObservation
import com.hilex.extensions.mobileuse.automation.AutomationDevicePort
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.array
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.bool
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.integer
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.obj
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.str
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonNumbers
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// Decode the platform callback status. The numeric constant is inlined on every supported API.
@android.annotation.SuppressLint("InlinedApi")
internal const val SECURE_WINDOW_STATUS = "PLATFORM_SCREENSHOT_ERROR_$ERROR_TAKE_SCREENSHOT_SECURE_WINDOW"

/** One call-bound observation: only image explicitly requests publication of pixels. */
internal class AutomationScreen(
    private val device: AutomationDevicePort,
    private val semantic: AutomationToolPort,
    origin: ToolOrigin,
    private val summary: (AutomationDeviceObservation) -> JsonObject,
    private val capture: (ExecutableToolCall, String, Int) -> ToolExecutorResult,
) {
    private val trees = AutomationTools(semantic, origin)
    private val viewSchema =
        buildJsonObject {
            put("type", "string")
            put("enum", JsonArray(listOf("tree", "image", "summary").map(::JsonPrimitive)))
            put("default", "tree")
        }

    fun input() =
        obj(mapOf("view" to viewSchema, "limit" to integer(1, AutomationSnapshotProjection.MAX_NODES)), emptyList())

    fun output(
        deviceOutput: JsonObject,
        imageOutput: JsonObject,
    ): JsonObject {
        val fields =
            trees.snapshotOutput().getValue("properties").jsonObject + imageOutput.getValue("properties").jsonObject +
                deviceOutput.getValue("properties").jsonObject
        return obj(
            fields.mapValues { it.value.jsonObject } +
                mapOf(
                    "view" to viewSchema,
                    "error" to obj(mapOf("code" to str(128), "reason" to str(128)), listOf("code", "reason")),
                    "package" to str(255),
                    "display" to integer(0),
                    "capabilities" to obj(mapOf("tree" to bool(), "image" to bool(), "gesture" to bool()), emptyList()),
                    "captureComplete" to bool(),
                    "hasMoreResults" to bool(),
                    "nodes" to array(AutomationNodeRefs.schema(), AutomationSnapshotProjection.MAX_NODES),
                ),
            listOf("view", "status", "capabilities"),
        )
    }

    @Suppress("ReturnCount")
    fun execute(call: ExecutableToolCall): ToolExecutorResult {
        val view = call.args["view"]?.jsonPrimitive?.content ?: "tree"
        val limit =
            treeLimit(call.args, view)
                ?: return ToolExecutorResult.Failed("AUTOMATION_ARGUMENT_INVALID", sideEffectFree = true)
        if (view == "image" && call.agentMode in setOf(AgentMode.PLAN, AgentMode.CHAT)) {
            return ToolExecutorResult.Failed("READ_ONLY_MODE: image view publishes an artifact.", sideEffectFree = true)
        }
        val observation = device.forCall(call).observe()
        AutomationTermination.beforeDispatch(call)?.let { return it }
        val result =
            when (view) {
                "summary" -> {
                    ToolExecutorResult.Completed(summary(observation))
                }

                "tree" -> {
                    tree(call, limit)
                }

                else -> {
                    observation.frame?.let { capture(call, it.token, 1) }
                        ?: ToolExecutorResult.Completed(summary(observation))
                }
            }
        if (result !is ToolExecutorResult.Completed) return result
        val output = withScreenContext(result.output.jsonObject, view, observation)
        return result.copy(output = output, modelContent = output)
    }

    private fun treeLimit(
        args: JsonObject,
        view: String,
    ): Int? =
        when {
            view !in setOf("tree", "image", "summary") -> null
            args.keys.any { it !in setOf("view", "limit") } -> null
            "limit" !in args -> AutomationSnapshotProjection.MAX_NODES
            view != "tree" -> null
            else -> ToolJsonNumbers.intOrNull(args["limit"])?.takeIf { it in 1..AutomationSnapshotProjection.MAX_NODES }
        }

    private fun withScreenContext(
        body: JsonObject,
        view: String,
        observation: AutomationDeviceObservation,
    ) = buildJsonObject {
        body.forEach { (key, value) -> put(key, value) }
        put("view", view)
        put(
            "capabilities",
            buildJsonObject {
                put("tree", observation.semanticSupported)
                put("image", observation.screenshotSupported)
                put("gesture", observation.gestureSupported)
            },
        )
        val status = body.getValue("status").jsonPrimitive.content
        errorCode(view, status)?.let { code ->
            put(
                "error",
                buildJsonObject {
                    put("code", code)
                    put("reason", status)
                },
            )
        }
        val target = observation.frame?.target
        if (view == "tree") {
            body["packageName"]?.let { put("package", it) }
            // The semantic and device backends can read different windows. Never combine uncorrelated identities.
            target
                ?.takeIf {
                    it.windowId >= 0 && body["packageName"] == JsonPrimitive(it.packageName) &&
                        body["windowId"] == JsonPrimitive(it.windowId)
                }?.let { put("display", it.displayId) }
        } else if (target != null) {
            put("package", target.packageName)
            put("display", target.displayId)
        }
    }

    private fun errorCode(
        view: String,
        status: String,
    ): String? =
        when (status) {
            "SUCCESS", "SAVED", "READY" -> {
                null
            }

            "TARGET_UNAVAILABLE" -> {
                "NO_WINDOW"
            }

            SECURE_WINDOW_STATUS -> {
                "PROTECTED_CONTENT"
            }

            "TARGET_NOT_ALLOWLISTED", "SENSITIVE_UI", "SCREEN_SHARING_NOT_AUTHORIZED" -> {
                "SCOPE_DENIED"
            }

            "NO_ACTIVE_SESSION", "TARGET_CHANGED", "TARGET_OR_AUTHORIZATION_CHANGED" -> {
                status
            }

            "STALE_TOKEN", "FRAME_STALE", "STALE_FRAME" -> {
                "STALE_FRAME"
            }

            else -> {
                when {
                    status in backgroundPreflightStatuses -> "DISPLAY_UNAVAILABLE"
                    view == "image" -> "IMAGE_UNAVAILABLE"
                    view == "tree" -> "TREE_UNAVAILABLE"
                    else -> "BACKEND_UNAVAILABLE"
                }
            }
        }

    @Suppress("ReturnCount") // A terminated or unavailable read must not issue new node references.
    private fun tree(
        call: ExecutableToolCall,
        limit: Int,
    ): ToolExecutorResult {
        val result = semantic.forCall(call).snapshot()
        AutomationTermination.beforeDispatch(call)?.let { return it }
        val body = trees.snapshotJson(result, limit)
        val snapshot = result.snapshot ?: return ToolExecutorResult.Completed(body)
        val index = snapshot.nodes.associateBy { it.token }
        val selected =
            body.getValue("nodes").jsonArray.map {
                index.getValue(
                    it.jsonObject
                        .getValue("token")
                        .jsonPrimitive.content,
                )
            }
        val nodes = AutomationNodeRefs.publish(call, snapshot, selected)
        val reasons =
            body
                .getValue("truncationReasons")
                .jsonArray
                .map { it.jsonPrimitive.content }
                .toMutableSet()
        if (nodes.size < selected.size) reasons += "OUTPUT_LIMIT"
        val output =
            buildJsonObject {
                body.forEach { (key, value) -> put(key, value) }
                put("nodes", JsonArray(nodes))
                put("returnedNodeCount", nodes.size)
                put("truncated", reasons.isNotEmpty() || snapshot.truncated)
                put("truncationReasons", JsonArray(reasons.map(::JsonPrimitive)))
                put("captureComplete", !snapshot.truncated)
                put("hasMoreResults", "OUTPUT_LIMIT" in reasons)
            }
        return ToolExecutorResult.Completed(output)
    }
}
