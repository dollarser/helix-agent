package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationFindQuery
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.AutomationTextMatch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

internal fun automationClickTargetToken(
    node: AutomationSnapshotNode,
    nodeIndex: Map<String, AutomationSnapshotNode>,
): String = automationActionTargetToken(node, nodeIndex) { it.clickable }

internal fun automationLongClickTargetToken(
    node: AutomationSnapshotNode,
    nodeIndex: Map<String, AutomationSnapshotNode>,
): String = automationActionTargetToken(node, nodeIndex) { it.longClickable }

private fun automationActionTargetToken(
    node: AutomationSnapshotNode,
    nodeIndex: Map<String, AutomationSnapshotNode>,
    supports: (AutomationSnapshotNode) -> Boolean,
): String {
    var target = ""
    if (!node.redacted && !automationNodeOffscreen(node)) {
        var current: AutomationSnapshotNode? = node
        val visited = mutableSetOf<String>()
        while (current != null && target.isEmpty() && visited.add(current.token)) {
            val actionable =
                current.enabled && !current.redacted && supports(current) && !automationNodeOffscreen(current)
            if (actionable && current.token.isNotEmpty()) {
                target = current.token
            } else {
                current = current.parentToken?.let(nodeIndex::get)
            }
        }
    }
    return target
}

/** Clipped empty/inverted bounds are not actionable, even if the platform advertises clickable. */
internal fun automationNodeOffscreen(node: AutomationSnapshotNode): Boolean =
    !node.visibleToUser ||
        with(node.bounds) {
            right <= left || bottom <= top || right <= 0 || bottom <= 0
        }

internal fun clickSuggestion(
    query: AutomationFindQuery,
    matchCount: Int,
    truncated: Boolean,
    nodes: List<AutomationSnapshotNode>,
    nodeIndex: Map<String, AutomationSnapshotNode>,
): JsonObject? =
    when {
        matchCount > 1 && query.match == AutomationTextMatch.CONTAINS -> {
            buildJsonObject {
                put(
                    "actionHint",
                    JsonPrimitive(
                        "Substring matches are candidates. For a named item, use its exact label " +
                            "in the requested folder; do not select the first partial match.",
                    ),
                )
            }
        }

        truncated -> {
            null
        }

        else -> {
            uniqueClickSuggestion(nodes, nodeIndex)
        }
    }

private fun uniqueClickSuggestion(
    nodes: List<AutomationSnapshotNode>,
    nodeIndex: Map<String, AutomationSnapshotNode>,
): JsonObject? {
    if (nodes.isNotEmpty() && nodes.all(::automationNodeOffscreen)) {
        return buildJsonObject {
            put(
                "actionHint",
                JsonPrimitive(
                    "Offscreen matches. Call ui_snapshot or ui_find(scrollable=true); scroll a fresh container " +
                        "token with ui_scroll, then observe. Check scrollDirections: forward/backward may switch " +
                        "tabs. Do not click offscreen tokens or guess coordinates.",
                ),
            )
        }
    }
    val token =
        nodes
            .map { automationClickTargetToken(it, nodeIndex) }
            .filter(String::isNotEmpty)
            .distinct()
            .singleOrNull()
    return token?.let {
        buildJsonObject {
            put("suggestedAction", JsonPrimitive(AutomationTools.CLICK))
            put("suggestedClickToken", JsonPrimitive(token))
            put(
                "actionHint",
                JsonPrimitive(
                    "If this is the intended control, call ui_click(suggestedClickToken) next. " +
                        "ui_find/ui_snapshot/ui_wait replace tokens: after another query use its fresh result. " +
                        "Never reuse the earlier token.",
                ),
            )
        }
    }
}
