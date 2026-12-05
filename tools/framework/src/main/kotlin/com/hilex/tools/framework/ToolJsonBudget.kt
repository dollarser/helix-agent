package com.hilex.tools.framework

import com.hilex.core.model.JsonInputLimits
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Iterative preflight bounds recursion and work even for values without a constraining schema. */
object ToolJsonBudget {
    const val MAX_DEPTH = JsonInputLimits.MAX_DEPTH
    const val MAX_NODES = JsonInputLimits.MAX_NODES

    @Suppress("ReturnCount") // Stop immediately at each resource boundary.
    fun violation(
        root: JsonElement,
        checkNumbers: Boolean = true,
    ): String? {
        val pending = ArrayDeque<Pair<JsonElement, Int>>()
        pending.addLast(root to 0)
        var nodes = 0
        while (pending.isNotEmpty()) {
            val (value, depth) = pending.removeLast()
            if (++nodes > MAX_NODES) return "JSON exceeds $MAX_NODES nodes"
            if (depth > MAX_DEPTH) return "JSON exceeds nesting depth $MAX_DEPTH"
            when (value) {
                is JsonObject -> {
                    if (value.size > MAX_NODES - nodes - pending.size) return "JSON exceeds $MAX_NODES nodes"
                    value.values.forEach { pending.addLast(it to depth + 1) }
                }

                is JsonArray -> {
                    if (value.size > MAX_NODES - nodes - pending.size) return "JSON exceeds $MAX_NODES nodes"
                    value.forEach { pending.addLast(it to depth + 1) }
                }

                is JsonPrimitive -> {
                    if (checkNumbers && invalidNumber(value)) {
                        return "invalid JSON number or numeric resource limit exceeded"
                    }
                }
            }
        }
        return null
    }

    /** Bound a separate model value before encoding. Key ordering does not change its canonical byte count. */
    internal fun fitsOutput(
        root: JsonElement,
        maxBytes: Int,
    ): Boolean {
        if (violation(root) != null) return false
        var remaining = maxBytes

        fun consume(size: Int): Boolean {
            remaining -= size
            return remaining >= 0
        }

        fun literal(value: JsonPrimitive): Boolean =
            value.content.length <= remaining && consume(value.toString().toByteArray(Charsets.UTF_8).size)

        fun fits(value: JsonElement): Boolean =
            when (value) {
                is JsonPrimitive -> {
                    literal(value)
                }

                is JsonArray -> {
                    consume(2 + (value.size - 1).coerceAtLeast(0)) && value.all(::fits)
                }

                is JsonObject -> {
                    consume(2 + (value.size - 1).coerceAtLeast(0) + value.size) &&
                        value.all { (key, child) -> literal(JsonPrimitive(key)) && fits(child) }
                }
            }
        return fits(root)
    }

    private fun invalidNumber(value: JsonPrimitive): Boolean {
        if (value == JsonNull || value.isString || ToolJsonPrimitives.isBoolean(value)) return false
        return ToolJsonNumbers.decimalOrNull(value) == null
    }
}
