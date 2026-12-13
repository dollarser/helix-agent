package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.PublishedNodeTokens
import com.hilex.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.security.SecureRandom

/** A short name never authorizes execution. Its target remains the original backend-issued token. */
internal object AutomationNodeRefs {
    private data class Owner(
        val session: String?,
        val turn: String?,
        val scope: String?,
    )

    data class Binding(
        val token: String,
        val click: String,
        val longPress: String,
        val offscreen: Boolean,
    ) {
        fun target(action: AutomationNodeAction): String =
            if (action ==
                AutomationNodeAction.CLICK
            ) {
                click
            } else {
                longPress
            }
    }

    private val latest = LinkedHashMap<Owner, Map<String, Binding>>()
    private var next = SecureRandom().nextLong().ushr(16)

    private fun owner(call: ExecutableToolCall) = Owner(call.sessionId, call.turnId, call.authorizationScopeRef)

    @Synchronized
    fun resolve(
        call: ExecutableToolCall,
        ref: String,
    ): Binding = requireNotNull(latest[owner(call)]?.get(ref)) { "STALE_REF: observe the selected screen again." }

    @Synchronized
    fun publish(
        call: ExecutableToolCall,
        snapshot: AutomationSnapshot,
        nodes: List<AutomationSnapshotNode>,
        maxBytes: Int = 128 * 1024,
    ): List<JsonObject> {
        val index = snapshot.nodes.associateBy { it.token }
        val bindings = mutableMapOf<String, Binding>()
        val output = mutableListOf<JsonObject>()
        var bytes = 2
        for (node in nodes) {
            val ref = "n${(++next).toString(36)}"
            val binding =
                Binding(
                    node.token,
                    automationClickTargetToken(node, index),
                    automationLongClickTargetToken(node, index),
                    automationNodeOffscreen(node),
                )
            val item = project(node, index, ref, binding)
            bytes += item.toString().toByteArray().size + 1
            if (bytes > maxBytes) break
            bindings[ref] = binding
            output += item
        }
        latest.keys.removeAll { it.session == call.sessionId }
        latest[owner(call)] = bindings
        if (latest.size > 32) latest.remove(latest.keys.first())
        PublishedNodeTokens.replace(
            latest.values
                .flatMap { batch ->
                    batch.values.flatMap { listOf(it.token, it.click, it.longPress) }
                }.filter(String::isNotEmpty)
                .toSet(),
        )
        return output
    }

    private fun project(
        node: AutomationSnapshotNode,
        index: Map<String, AutomationSnapshotNode>,
        ref: String,
        binding: Binding,
    ) = buildJsonObject {
        AutomationNodeJson.compact(node, index).filterKeys { it !in removed }.forEach { (key, value) ->
            put(key, value)
        }
        put("ref", ref)
        node.contentDescription?.let { put("description", it) }
        node.viewId?.let { put("resourceId", it) }
        put(
            "state",
            buildJsonObject {
                put("enabled", node.enabled)
                put("selected", node.selected)
                put("editable", node.editable)
                put("scrollable", node.scrollable)
                if (node.checkable) put("checked", node.checked)
            },
        )
        val actions =
            buildList {
                if (binding.click.isNotEmpty()) add(AutomationTools.CLICK)
                if (binding.longPress.isNotEmpty()) add(AutomationTools.LONG_PRESS)
            }
        put("actions", JsonArray(actions.map(::JsonPrimitive)))
        val parent = node.parentToken
        if (parent != null) {
            val labels =
                index.values
                    .asSequence()
                    .filter {
                        it.parentToken == parent && it.token != node.token &&
                            !it.redacted &&
                            !automationNodeOffscreen(it)
                    }.mapNotNull { it.text ?: it.contentDescription }
                    .distinct()
                    .take(
                        4,
                    ).map { JsonPrimitive(it.take(96)) }
                    .toList()
            if (labels.isNotEmpty()) put("context", JsonArray(labels))
        }
    }

    private val removed = setOf("clickTargetToken", "longClick", "contentDescription", "viewId")

    fun schema(): JsonObject =
        with(AutomationToolSchemas) {
            val base = nodeSchema(compact = true)
            val fields =
                base.getValue("properties").jsonObject.filterKeys { it !in removed } +
                    mapOf(
                        "ref" to str(32),
                        "description" to str(2_000),
                        "resourceId" to str(512),
                        "actions" to array(str(32), 2),
                        "context" to array(str(96), 4),
                        "state" to AutomationSelectors.stateSchema(),
                    )
            JsonObject(base + ("properties" to JsonObject(fields)))
        }
}
