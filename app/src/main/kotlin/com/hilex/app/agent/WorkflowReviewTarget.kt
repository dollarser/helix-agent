package com.hilex.app.agent

import com.hilex.core.agent.isReviewDocument
import com.hilex.core.agent.isReviewPackageDirectory
import com.hilex.core.agent.reviewMutationPath
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.bindingOwner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Durable restriction, never an authorization. Only these already-exposed built-ins may be projected. */
internal class WorkflowReviewTarget private constructor(
    val path: String,
    val tools: Set<String>,
) {
    fun matches(
        name: String,
        arguments: String,
    ): Boolean = concretePath(name, arguments) != null

    fun concretePath(
        name: String,
        arguments: String,
    ): String? = if (name in tools) reviewMutationPath(name, arguments, path) else null

    fun kind(): String =
        prefix +
            buildJsonObject {
                put("path", path)
                put("tools", JsonArray(tools.sorted().map(::JsonPrimitive)))
            }

    companion object {
        val owner = bindingOwner("plugin", "mobile-use")
        val builtIn = bindingOwner(ToolOrigin.BuiltInOrigin)
        private val mutations = setOf("write", "edit", "files_delete")
        val evidenceTools = mutations + setOf("read", "glob")
        private val prefix = ChatHistoryBuilder.REVIEW_PREFIX + owner + "|"

        fun create(
            path: String,
            tools: Set<String>,
        ): WorkflowReviewTarget? {
            val validTools = tools.isNotEmpty() && mutations.containsAll(tools)
            val validPath = isReviewDocument(path) || (tools == setOf("write") && isReviewPackageDirectory(path))
            return if (validTools && validPath) {
                WorkflowReviewTarget(path, tools)
            } else {
                null
            }
        }

        private fun parseObject(text: String): JsonObject? =
            try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }

        fun parse(kind: String): WorkflowReviewTarget? {
            if (!kind.startsWith(prefix)) return null
            val obj = parseObject(kind.removePrefix(prefix))
            val path = (obj?.get("path") as? JsonPrimitive)?.takeIf { it.isString }?.content
            val tools = (obj?.get("tools") as? JsonArray).orEmpty()
            val names = tools.mapNotNull { (it as? JsonPrimitive)?.takeIf { tool -> tool.isString }?.content }
            return if (path != null && names.size == tools.size) create(path, names.toSet()) else null
        }
    }
}
