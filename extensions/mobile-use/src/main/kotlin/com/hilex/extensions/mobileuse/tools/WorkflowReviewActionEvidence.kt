package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.plugin.PluginReviewCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// A null entry is a successful action whose package cannot be established.
internal fun actionPackages(calls: List<PluginReviewCall>): List<String?> =
    buildList {
        var nodePackages = emptyMap<String, String>()
        var frames = emptyMap<String, String>()
        for (call in calls.filter { it.succeeded }) {
            when (call.name) {
                AutomationTools.SNAPSHOT, AutomationTools.FIND, AutomationTools.WAIT -> {
                    nodePackages = observedNodePackages(call)
                }

                AutomationTools.CLICK_MATCH -> {
                    val result = call.result()?.let(::parseReviewObject)
                    add(clickMatchPackage(call, result))
                    nodePackages = postActionNodes(result) ?: nodePackages
                }

                in TOKEN_ACTIONS -> {
                    add(nodePackages[call.argsString("token")])
                    nodePackages = postActionNodes(call.result()?.let(::parseReviewObject)) ?: nodePackages
                }

                AutomationDeviceTools.DEVICE -> {
                    val result = call.result()?.let(::parseReviewObject)
                    frames = frameBinding(result, result?.string("packageName"))
                }

                AutomationDeviceTools.SCREENSHOT -> {
                    frames = frameBinding(call.result()?.let(::parseReviewObject), frames[call.argsString("frame")])
                }

                AutomationDeviceTools.GESTURE -> {
                    add(frames[call.argsString("frame")])
                }

                AutomationDeviceTools.LAUNCH -> {
                    add(call.argsString("packageName"))
                }

                AutomationTools.BACK, AutomationTools.HOME, AutomationDeviceTools.SYSTEM -> {
                    add(null)
                }
            }
        }
    }

private fun frameBinding(
    result: JsonObject?,
    pkg: String?,
): Map<String, String> {
    val frame = result?.string("frame")
    return if (frame != null && pkg != null) mapOf(frame to pkg) else emptyMap()
}

private fun observedNodePackages(call: PluginReviewCall): Map<String, String> {
    val result = call.result()?.let(::parseReviewObject) ?: return emptyMap()
    val nested = result["observation"] as? JsonObject
    val observation = nested ?: result
    val pkg =
        if (nested != null || call.name == AutomationTools.SNAPSHOT) {
            observation.string("packageName")
        } else {
            result.string("targetPackage") ?: call.argsString("packageName")
        }
    return pkg?.let { nodeBindings(observation, it) }.orEmpty()
}

private fun nodeBindings(
    observation: JsonObject,
    pkg: String,
): Map<String, String> =
    buildMap {
        (observation["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { node ->
            listOfNotNull(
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

private fun clickMatchPackage(
    call: PluginReviewCall,
    result: JsonObject?,
): String? {
    val requested = call.argsString("packageName")
    val reported = result?.string("actionPackage")
    return if (requested != null && reported != null && requested != reported) null else requested ?: reported
}

private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private val TOKEN_ACTIONS =
    setOf(
        AutomationTools.CLICK,
        AutomationTools.LONG_CLICK,
        AutomationTools.SET_TEXT,
        AutomationTools.SCROLL,
        AutomationTools.SET_PROGRESS,
        AutomationTools.IME_ENTER,
    )

internal val DOCUMENT_EVIDENCE_TOOLS = TOKEN_ACTIONS + setOf(AutomationTools.CLICK_MATCH, AutomationTools.SNAPSHOT)
