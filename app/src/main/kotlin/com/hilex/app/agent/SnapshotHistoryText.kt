package com.hilex.app.agent

import com.hilex.core.model.Hex
import com.hilex.core.model.SnapshotObservation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest

/** Compare returned observations, including every state field and the destination of each action. */
internal object SnapshotHistoryText {
    fun observation(
        summary: String,
        delivery: JsonObject,
    ): SnapshotObservation? {
        val page =
            try {
                Json.parseToJsonElement(summary) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
        return page?.let { parsePage(it, delivery) }
    }

    private fun parsePage(
        page: JsonObject,
        delivery: JsonObject,
    ): SnapshotObservation? {
        val nodes = page["nodes"] as? JsonArray ?: return null
        val observed = (page["observedAtMillis"] as? JsonPrimitive)?.longOrNull
        val scope = listOf("backend", "packageName", "windowId", "generation").all { page[it] is JsonPrimitive }
        val usable = observed != null && nodes.isNotEmpty() && page["status"] == JsonPrimitive("SUCCESS")
        return if (usable && scope && completeTree(page, nodes.size)) {
            normalizedNodes(nodes)?.let { normalized ->
                val state = JsonObject((page - "observedAtMillis") + ("nodes" to normalized))
                val hash = Hex.encode(MessageDigest.getInstance("SHA-256").digest(state.toString().toByteArray()))
                val metadata = JsonObject(page - "nodes")
                val facts = if (delivery.isEmpty()) "" else "\nDelivery facts: $delivery"
                val text = "[SUCCEEDED] $metadata\nHistorical nodes repeated in the next mobile_screen.$facts"
                SnapshotObservation(hash, requireNotNull(observed), text)
            }
        } else {
            null
        }
    }

    private fun completeTree(
        page: JsonObject,
        size: Int,
    ): Boolean =
        page["view"] == JsonPrimitive("tree") && page["captureComplete"] == JsonPrimitive(true) &&
            page["hasMoreResults"] == JsonPrimitive(false) &&
            (page["truncated"] as? JsonPrimitive)?.booleanOrNull == false &&
            (page["returnedNodeCount"] as? JsonPrimitive)?.intOrNull == size &&
            ((page["capturedNodeCount"] as? JsonPrimitive)?.intOrNull ?: -1) >= size

    private fun normalizedNodes(nodes: JsonArray): JsonArray? {
        val objects = nodes.filterIsInstance<JsonObject>()

        fun positions(field: String) = objects.mapIndexed { i, node -> node[field] to JsonPrimitive(i) }.toMap()
        val tokens = positions("token")
        val refs = positions("ref")
        val valid =
            listOf(tokens, refs).all { index ->
                index.size == nodes.size &&
                    index.keys.all { it is JsonPrimitive && it.isString && it.content.isNotEmpty() }
            }
        return if (valid) JsonArray(objects.map { normalize(it, tokens + refs) }) else null
    }

    private fun normalize(
        node: JsonObject,
        positions: Map<JsonElement?, JsonPrimitive>,
    ): JsonObject =
        JsonObject(
            node.mapValues { (key, value) ->
                when (key) {
                    "ref", "token", "clickTargetToken", "parentToken" -> {
                        positions[value] ?: value
                    }

                    "longClick" -> {
                        if (value is JsonObject && value["token"] in positions) {
                            JsonObject(value + ("token" to positions.getValue(value["token"])))
                        } else {
                            value
                        }
                    }

                    else -> {
                        value
                    }
                }
            },
        )
}
