package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.plugin.PluginReviewCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// A null entry is a successful action whose package cannot be established.
internal fun actionPackages(
    calls: List<PluginReviewCall>,
    documentOnly: Boolean = false,
): List<String?> =
    buildList {
        val bindings = ActionBindings()
        for (call in calls) {
            when (call.name) {
                AutomationDeviceTools.SCREEN -> {
                    bindings.screen(call)
                }

                AutomationTools.FIND, AutomationTools.WAIT -> {
                    bindings.nodes = observedNodes(call.successBody())
                }

                AutomationTools.CLICK, AutomationTools.LONG_PRESS -> {
                    val result = call.result()?.let(::parseReviewObject)
                    if (call.succeeded) add(bindings.pressPackage(call, result))
                    bindings.afterAction(result)
                }

                in TOKEN_ACTIONS -> {
                    if (call.succeeded) add(bindings.nodes[call.argsString("token")])
                    bindings.afterAction(call.result()?.let(::parseReviewObject))
                }

                AutomationDeviceTools.CAPTURE_SERIES -> {
                    bindings.frames = emptyMap()
                }

                in DISPLAY_ACTIONS -> {
                    if (call.succeeded && !documentOnly) add(bindings.displayPackage(call))
                    bindings.afterAction(null)
                }
            }
        }
    }

private class ActionBindings {
    var nodes = emptyMap<String, String>()
    var frames = emptyMap<String, String>()

    fun screen(call: PluginReviewCall) {
        val view = call.argsObject()?.string("view") ?: "tree"
        val body = call.successBody()?.takeIf { it.string("view") == view }
        when (view) {
            "tree" -> nodes = observedNodes(body)
            "summary", "image" -> frames = frameBinding(body, body?.observedPackage())
        }
    }

    fun pressPackage(
        call: PluginReviewCall,
        result: JsonObject?,
    ): String? {
        val target = call.argsObject()?.get("target") as? JsonObject
        val bound = nodes[target?.string("ref")]
        val requested = (target?.get("selector") as? JsonObject)?.string("package")
        val actual = result?.string("actionPackage") ?: bound
        return actual?.takeIf { pkg -> listOfNotNull(bound, requested).all { it == pkg } }
    }

    fun displayPackage(call: PluginReviewCall): String? =
        when (call.name) {
            AutomationDeviceTools.LAUNCH -> call.argsString("packageName")
            AutomationDeviceTools.GESTURE -> frames[call.argsString("frame")]
            else -> null
        }

    fun afterAction(body: JsonObject?) {
        nodes = postActionNodes(body).orEmpty()
        frames = emptyMap()
    }
}

private fun PluginReviewCall.successBody() = if (succeeded) result()?.let(::parseReviewObject) else null

private val DISPLAY_ACTIONS =
    setOf(
        AutomationDeviceTools.LAUNCH,
        AutomationDeviceTools.GESTURE,
        AutomationTools.BACK,
        AutomationTools.HOME,
        AutomationDeviceTools.SYSTEM,
    )

private fun frameBinding(
    result: JsonObject?,
    pkg: String?,
): Map<String, String> {
    val frame = result?.string("frame")
    return if (frame != null && pkg != null) mapOf(frame to pkg) else emptyMap()
}

private fun JsonObject.observedPackage() = string("package") ?: string("packageName") ?: string("targetPackage")

private fun observedNodes(result: JsonObject?): Map<String, String> {
    val observation = result?.get("observation") as? JsonObject ?: result ?: return emptyMap()
    return observation.observedPackage()?.let { nodeBindings(observation, it) }.orEmpty()
}

private fun nodeBindings(
    observation: JsonObject,
    pkg: String,
): Map<String, String> =
    buildMap {
        (observation["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { node ->
            listOfNotNull(
                node.string("ref"),
                node.string("token"),
                node.string("clickTargetToken"),
                (node["longClick"] as? JsonObject)?.string("token"),
            ).filter(String::isNotEmpty).forEach { put(it, pkg) }
        }
    }

private fun postActionNodes(result: JsonObject?): Map<String, String>? {
    val observation = result?.get("observation") as? JsonObject ?: return null
    return observation.string("packageName")?.let { nodeBindings(observation, it) }.orEmpty()
}

private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private val TOKEN_ACTIONS =
    setOf(
        AutomationTools.SET_TEXT,
        AutomationTools.SCROLL,
        AutomationTools.SET_PROGRESS,
        AutomationTools.IME_ENTER,
    )
