package com.hilex.app.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** Explicit bounded format; no reflective serializers or permissive legacy readers. */
internal object DiagnosticArchiveCodec {
    fun record(value: DiagnosticRecord): String {
        val fields =
            buildJsonObject {
                put("formatVersion", 1)
                put("processInstance", value.processInstance)
                put("processSequence", value.processSequence)
                put("source", value.source)
                put("level", value.level)
                put("kind", value.kind.name)
                put("event", value.event)
                put("createdAt", value.createdAt)
                value.owner?.let { put("owner", it) }
                value.sequence?.let { put("sequence", it) }
                with(value.context) {
                    sessionId?.let { put("sessionId", it) }
                    turnId?.let { put("turnId", it) }
                    modelCallId?.let { put("modelCallId", it) }
                    toolCallId?.let { put("toolCallId", it) }
                    toolName?.let { put("toolName", it) }
                    operationClass?.let { put("operationClass", it) }
                    attempt?.let { put("attempt", it) }
                }
                put("body", value.body)
            }.toString()
        // Cover routing metadata as well as the body; a damaged turn ID must not silently redirect a query.
        return fields.dropLast(1) + ",\"sha256\":\"" + hash(fields) + "\"}"
    }

    fun readRecord(text: String): DiagnosticRecord {
        val obj = Json.parseToJsonElement(text) as? JsonObject ?: error("Expected diagnostic object")

        fun field(key: String) =
            obj[key]?.let {
                require(it is JsonPrimitive && it.isString)
                it.content
            }

        fun number(key: String) =
            obj[key]?.let {
                require(it is JsonPrimitive && !it.isString)
                it.long
            }
        val digest = requireNotNull(field("sha256"))
        val suffix = ",\"sha256\":\"$digest\"}"
        require(text.endsWith(suffix) && hash(text.dropLast(suffix.length) + "}") == digest)
        require(number("formatVersion") == 1L)
        val result =
            DiagnosticRecord(
                requireNotNull(field("processInstance")),
                requireNotNull(number("processSequence")),
                field("owner"),
                DiagnosticKind.valueOf(requireNotNull(field("kind"))),
                requireNotNull(field("event")),
                requireNotNull(number("createdAt")),
                requireNotNull(field("body")),
                number("sequence"),
                DiagnosticContext(
                    field("sessionId"),
                    field("turnId"),
                    field("modelCallId"),
                    field("toolCallId"),
                    number("attempt")
                        ?.also {
                            require(it in 0..Int.MAX_VALUE.toLong())
                        }?.toInt(),
                    field("toolName"),
                    field("operationClass"),
                ),
            )
        require(field("source") == result.source && field("level") == result.level)
        return result
    }

    private fun hash(value: String): String =
        java.util.Base64.getEncoder().encodeToString(
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(value.toByteArray()),
        )

    fun config(value: DiagnosticArchiveConfig): String =
        buildJsonObject {
            put("formatVersion", value.formatVersion)
            put("normalDays", value.policy.normalDays)
            put("failureDays", value.policy.failureDays)
            put("budgetMiB", value.policy.budgetMiB)
            put("pinned", JsonArray(value.pinned.sorted().map(::JsonPrimitive)))
            put("lastSweep", value.lastSweep)
            put("dropped", value.dropped)
        }.toString()

    fun readConfig(text: String): DiagnosticArchiveConfig {
        val obj = Json.parseToJsonElement(text).jsonObject
        require(
            obj.keys ==
                setOf("formatVersion", "normalDays", "failureDays", "budgetMiB", "pinned", "lastSweep", "dropped"),
        )

        fun integer(key: String): Int {
            val number = obj.getValue(key).jsonPrimitive.long
            require(number in 0..Int.MAX_VALUE.toLong())
            return number.toInt()
        }
        return DiagnosticArchiveConfig(
            integer("formatVersion"),
            DiagnosticRetention(integer("normalDays"), integer("failureDays"), integer("budgetMiB")),
            obj
                .getValue("pinned")
                .jsonArray
                .map { it.jsonPrimitive.content }
                .toSet(),
            obj.getValue("lastSweep").jsonPrimitive.long,
            obj.getValue("dropped").jsonPrimitive.long,
        )
    }
}
