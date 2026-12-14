package com.hilex.app.infrastructure.chat

import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.core.agent.isReviewDocument
import com.hilex.core.policy.ForbiddenContentGuard
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.conversation.application.recovery.OriginalInspectionTarget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Fold original calls in durable order. Only a subsequent verified observation retires a check. */
internal class OriginalTargetSelection {
    private val outstanding = linkedMapOf<Pair<String, JsonObject>, OriginalInspectionTarget>()
    private val tokens = mutableMapOf<String, Pair<String, String>>()

    fun record(call: OriginalCallFact) {
        updateTokenBindings(call)
        if (call.verified && completedRead(call)) {
            outstanding.remove(call.name to call.args.filterObservationArgs(call.name))
        }
        val observation =
            when (call.owner) {
                WorkflowReviewTarget.builtIn -> {
                    if (call.eligible) fileObservation(call) else null
                }

                WorkflowReviewTarget.owner -> {
                    val target = if (call.eligible) uiObservation(call) else null
                    if (call.name == "mobile_set_text") tokens.clear()
                    target
                }

                else -> {
                    null
                }
            } ?: return
        outstanding[observation] = OriginalInspectionTarget(call.id, call.state, observation.first, observation.second)
    }

    private fun updateTokenBindings(call: OriginalCallFact) {
        if (call.owner == WorkflowReviewTarget.owner) {
            when (call.name) {
                "mobile_screen" -> {
                    if (call.args["view"] in setOf(null, JsonPrimitive("tree"))) {
                        rememberSnapshot(if (call.verified) call.body() else null)
                    }
                }

                "mobile_find", "mobile_wait", "mobile_click", "mobile_long_press", "mobile_gesture", "mobile_scroll",
                "mobile_type", "mobile_swipe", "mobile_system",
                "mobile_launch", "mobile_ime_action", "mobile_set_value",
                -> {
                    tokens.clear()
                }
            }
        }
    }

    private fun completedRead(call: OriginalCallFact): Boolean =
        when (call.owner) {
            WorkflowReviewTarget.builtIn -> {
                call.name in setOf("read", "files_stat")
            }

            WorkflowReviewTarget.owner -> {
                call.name == "mobile_find" && call.body()?.let {
                    it.string("status") == "FOUND" || (
                        it.string("status") == "NOT_FOUND" &&
                            it["captureComplete"] == JsonPrimitive(true) && it["hasMoreResults"] == JsonPrimitive(false)
                    )
                } == true
            }

            else -> {
                false
            }
        }

    fun targets(interruptedFollowUpCallId: String?) =
        outstanding.values
            .filter {
                it.state in parked || it.originalCallId == interruptedFollowUpCallId
            }.asReversed()

    @Suppress("ReturnCount") // Each unsupported argument or authority boundary fails closed.
    private fun fileObservation(call: OriginalCallFact): Pair<String, JsonObject>? {
        val key =
            when (call.name) {
                "files_copy", "files_move", "files_archive" -> "destination"
                "write", "edit", "files_delete", "files_mkdir" -> "path"
                else -> return null
            }
        val raw = call.args.string(key) ?: return null
        val path = boundPath(raw) ?: return null
        val workflow = path.scopeId == "mobile-use"
        val supported =
            if (workflow) {
                call.name in workflowTools && isReviewDocument(raw)
            } else {
                path.scopeId == call.workspace && ".helix" !in path.relativePath.split('/')
            }
        if (!supported) return null
        val observer = if (!workflow && call.name in directoryChecks) "files_stat" else "read"
        return observer to buildJsonObject { put("path", raw) }
    }

    private fun boundPath(raw: String) =
        try {
            FileScopePath.fromModelReference(raw).takeIf { !it.isRoot && it.toModelReference() == raw }
        } catch (_: IllegalArgumentException) {
            null
        }

    @Suppress("ReturnCount") // Require both a readable original field and a non-sensitive operation.
    private fun uiObservation(call: OriginalCallFact): Pair<String, JsonObject>? {
        if (call.state !in parked) return null
        // Looking at a button again cannot establish that a click submitted or navigated.
        if (call.name != "mobile_set_text") return null
        val value = call.args.string("value") ?: return null
        if (ForbiddenContentGuard.reasonFor(value) != null) return null
        val (pkg, viewId) = tokens[(call.args["target"] as? JsonObject)?.string("ref")] ?: return null
        return "mobile_find" to
            buildJsonObject {
                put(
                    "selector",
                    buildJsonObject {
                        put("package", pkg)
                        put("resourceId", viewId)
                    },
                )
            }
    }

    private fun rememberSnapshot(body: JsonObject?) {
        tokens.clear()
        if (body?.string("view") != "tree" || body.string("status") != "SUCCESS") return
        val pkg = body.string("package") ?: return
        val nodes = (body["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val counts = nodes.groupingBy { it.string("resourceId") }.eachCount()
        nodes.forEach { node ->
            val token = node.string("ref")
            val view = node.string("resourceId")
            val readable = node["editable"] == JsonPrimitive(true) && node["redacted"] != JsonPrimitive(true)
            if (!token.isNullOrBlank() && !view.isNullOrBlank()) {
                if (!readable || counts[view] != 1) return@forEach
                tokens[token] = pkg to view
            }
        }
    }

    private fun JsonObject.filterObservationArgs(tool: String) =
        if (tool == "read" || tool == "files_stat") JsonObject(filterKeys { it == "path" }) else this

    private companion object {
        val directoryChecks = setOf("files_delete", "files_mkdir", "files_archive")
        val workflowTools = setOf("write", "edit", "files_delete")
    }
}

internal val parked = setOf("INTERRUPTED", "NEEDS_REVIEW")

internal data class OriginalCallFact(
    val id: String,
    val name: String,
    val owner: String,
    val state: String,
    val args: JsonObject,
    val workspace: String?,
    val verified: Boolean,
    val body: () -> JsonObject? = { null },
) {
    val eligible get() = state in parked || (name == "files_move" && state == "COMPLETED" && verified)
}

internal fun parseEvidenceObject(text: String): JsonObject? =
    try {
        com.hilex.core.model.JsonInputLimits
            .requireSafeNesting(text)
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

internal fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Only a separate, immediately following interrupted model round leaves a settled move's readback outstanding. */
internal fun unfinishedMoveReadback(
    moveModelId: String?,
    previousModelId: String?,
    lastModelState: String?,
) = lastModelState == "INTERRUPTED" && previousModelId != null && previousModelId == moveModelId
