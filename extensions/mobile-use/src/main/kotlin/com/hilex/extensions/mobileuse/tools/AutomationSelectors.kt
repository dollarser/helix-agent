package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

internal object AutomationSelectors {
    private val states = setOf("enabled", "selected", "checked", "scrollable", "editable", "clickable", "checkable")
    private val attributes = setOf("package", "text", "description", "resourceId", "className")

    fun stateSchema() = with(AutomationToolSchemas) { nonempty(obj(states.associateWith { bool() }, emptyList())) }

    fun selectorSchema(allowWithin: Boolean = true): JsonObject =
        with(AutomationToolSchemas) {
            val fields =
                mutableMapOf(
                    "text" to str(2_000),
                    "description" to str(2_000),
                    "package" to str(255),
                    "resourceId" to str(512),
                    "className" to str(512),
                    "match" to textMatch,
                    "state" to stateSchema(),
                )
            if (allowWithin) fields["within"] = choice(mapOf("ref" to str(32), "selector" to selectorSchema(false)))
            nonempty(obj(fields, emptyList()))
        }

    fun nodeTargetSchema() = choice(mapOf("ref" to AutomationToolSchemas.str(32), "selector" to selectorSchema()))

    fun nodeInput(value: JsonObject? = null): JsonObject =
        with(AutomationToolSchemas) {
            val after = JsonObject(str(8) + ("enum" to JsonArray(listOf("none", "snapshot").map(::JsonPrimitive))))
            val fields = mutableMapOf("target" to nodeTargetSchema(), "after" to after)
            if (value != null) fields["value"] = value
            obj(fields, if (value == null) listOf("target") else listOf("target", "value"))
        }

    fun clickInput() =
        with(AutomationToolSchemas) {
            val point = obj(mapOf("x" to integer(0), "y" to integer(0)), listOf("x", "y"))
            val target = choice(mapOf("ref" to str(32), "point" to point, "selector" to selectorSchema()))
            val after = JsonObject(str(8) + ("enum" to JsonArray(listOf("none", "snapshot").map(::JsonPrimitive))))
            obj(mapOf("target" to target, "timeoutMs" to integer(0, 60_000), "after" to after), listOf("target"))
        }

    fun findInput() =
        with(AutomationToolSchemas) {
            obj(mapOf("selector" to selectorSchema(), "limit" to integer(1, 50)), listOf("selector"))
        }

    data class Selector(
        val attributes: Map<String, String>,
        val state: Map<String, Boolean>,
        val contains: Boolean,
        val container: Selector?,
        val containerToken: String?,
    ) {
        fun matches(snapshot: AutomationSnapshot): List<AutomationSnapshotNode> {
            require(attributes["package"]?.let { it == snapshot.packageName } != false) { "PACKAGE_MISMATCH" }
            val token =
                containerToken?.let { snapshot.refAliases[it] ?: it } ?: container?.let {
                    val candidates = it.matches(snapshot)
                    require(candidates.size <= 1) { "AMBIGUOUS_TARGET: container" }
                    require(!snapshot.truncated) { "INCOMPLETE_OBSERVATION: container" }
                    candidates.singleOrNull()?.token ?: return emptyList()
                }
            val nodes = snapshot.nodes.associateBy { it.token }
            require(containerToken == null || token in nodes) { "STALE_REF: container changed" }
            return snapshot.nodes.filter { node ->
                !node.redacted && (token == null || isDescendant(node, token, nodes)) &&
                    attributeMatches(node) && state.all { (key, expected) -> nodeState(node, key) == expected }
            }
        }

        private fun attributeMatches(node: AutomationSnapshotNode) =
            attributes.all { (key, expected) ->
                val actual =
                    when (key) {
                        "text" -> node.text.takeUnless { node.editable && node.isShowingHintText == true }
                        "description" -> node.contentDescription
                        "resourceId" -> node.viewId
                        "className" -> node.className
                        else -> expected // package was checked against the authorized window above
                    }
                if (contains &&
                    key in setOf("text", "description")
                ) {
                    actual?.contains(expected) == true
                } else {
                    actual == expected
                }
            }
    }

    fun parse(
        input: JsonObject,
        call: ExecutableToolCall,
        allowWithin: Boolean = true,
    ): Selector {
        require(
            input.keys.all {
                it in attributes || it in setOf("match", "state") || (it == "within" && allowWithin)
            },
        ) { "INVALID_SELECTOR" }
        val fields =
            input.filterKeys { it in attributes }.mapValues { (_, value) ->
                requireNotNull(
                    (value as? JsonPrimitive)
                        ?.takeIf {
                            it.isString
                        }?.contentOrNull
                        ?.takeIf { it.isNotBlank() },
                ) { "INVALID_SELECTOR" }
            }
        val state = parseState(input)
        val within =
            input["within"]?.let {
                require(
                    it is JsonObject && it.size == 1 && it.keys.single() in setOf("ref", "selector"),
                ) { "INVALID_SELECTOR: within" }
                ; it
            }
        require(fields.isNotEmpty() || state.isNotEmpty()) { "INVALID_SELECTOR: provide at least one filter" }
        val mode = (input["match"] as? JsonPrimitive)?.content ?: "exact"
        require(mode == "exact" || mode == "contains") { "INVALID_SELECTOR: match" }
        val nested =
            within?.get("selector")?.let {
                require(it is JsonObject) { "INVALID_SELECTOR" }
                parse(it, call, false)
            }
        val token =
            within?.get("ref")?.let {
                AutomationNodeRefs.resolve(call, (it as? JsonPrimitive)?.content.orEmpty()).token
            }
        return Selector(fields, state, mode == "contains", nested, token)
    }

    private fun parseState(input: JsonObject) =
        input["state"]
            ?.let { raw ->
                require(
                    raw is JsonObject && raw.isNotEmpty() && raw.keys.all { it in states },
                ) { "INVALID_SELECTOR: state" }
                raw.mapValues { (_, value) ->
                    requireNotNull(
                        (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
                    ) { "INVALID_SELECTOR: state" }
                }
            }.orEmpty()

    private fun nodeState(
        node: AutomationSnapshotNode,
        key: String,
    ) = when (key) {
        "enabled" -> node.enabled
        "selected" -> node.selected
        "checked" -> node.checked.takeIf { node.checkable }
        "scrollable" -> node.scrollable
        "editable" -> node.editable
        "clickable" -> node.clickable
        else -> node.checkable
    }

    private fun isDescendant(
        node: AutomationSnapshotNode,
        token: String,
        index: Map<String, AutomationSnapshotNode>,
    ): Boolean {
        var parent = node.parentToken
        val visited = mutableSetOf<String>()
        while (parent != null && visited.add(parent)) {
            if (parent == token) return true
            parent = index[parent]?.parentToken
        }
        return false
    }
}

private fun nonempty(schema: JsonObject) = JsonObject(schema + ("minProperties" to JsonPrimitive(1)))

private fun choice(fields: Map<String, JsonObject>) =
    JsonObject(nonempty(AutomationToolSchemas.obj(fields, emptyList())) + ("maxProperties" to JsonPrimitive(1)))
