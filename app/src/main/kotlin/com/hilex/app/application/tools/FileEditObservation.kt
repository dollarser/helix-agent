package com.hilex.app.application.tools

import com.helix.core.model.Hex
import com.helix.core.model.JsonInputLimits
import com.helix.core.model.ModelMessage
import com.helix.core.model.ModelRole
import com.helix.core.model.Sha256
import com.helix.core.workspace.FileScopePath
import com.helix.tools.framework.CanonicalArgs
import com.helix.tools.framework.ToolJsonBudget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/** Bind only evidence delivered to this request, before committing arguments, approval or execution. */
internal object FileEditObservation {
    private const val DELIVERY = "\nDelivery facts: "
    private const val SUCCESS = "[SUCCEEDED] "
    private const val SMALL_FILE_BYTES = 32 * 1024

    fun bind(
        toolName: String,
        arguments: String,
        messages: List<ModelMessage>,
        fileIdentity: BoundFileIdentity = BoundFileIdentity(),
        verifiedPayloadHash: (turnId: String, callId: String) -> String?,
    ): Sha256? {
        val target = objectOrNull(arguments)?.let { mutationTarget(toolName, it) } ?: return null
        return latestVersion(messages, target, fileIdentity, verifiedPayloadHash)?.let(::Sha256)
    }

    fun mutationTarget(
        toolName: String,
        args: JsonObject,
    ): FileScopePath? {
        val guarded =
            when (toolName) {
                "edit" -> args["replaceAll"] == JsonPrimitive(true)
                "write" -> args["overwrite"] == JsonPrimitive(true) || args["append"] == JsonPrimitive(true)
                else -> false
            }
        return if (guarded && "expectedSha256" !in args) args.observedFilePath() else null
    }

    private fun latestVersion(
        messages: List<ModelMessage>,
        target: FileScopePath,
        fileIdentity: BoundFileIdentity,
        verifiedPayloadHash: (String, String) -> String?,
    ): String? {
        // Wire ids are local to their assistant batch. A newer read of this target supersedes
        // older evidence even when its replies are incomplete or disagree about the version.
        for (index in messages.indices.reversed()) {
            val step = messages[index]
            val reads =
                step.toolCalls.mapNotNull { call ->
                    if (call.name.value != "read") return@mapNotNull null
                    val path = objectOrNull(call.argumentsJson)?.observedFilePath() ?: return@mapNotNull null
                    if (fileIdentity.sameFile(path, target)) call to path else null
                }
            if (reads.isNotEmpty()) {
                val replies = messages.subList(index + 1, messages.size).takeWhile { it.role == ModelRole.TOOL }
                return reads
                    .map { (read, readPath) ->
                        val reply = replies.singleOrNull { it.toolCallId == read.id && it.toolName == read.name }
                        reply?.let { version(it, readPath.toModelReference(), verifiedPayloadHash) }
                    }.distinct()
                    .singleOrNull()
            }
        }
        return null
    }

    private fun version(
        reply: ModelMessage,
        target: String,
        verifiedPayloadHash: (String, String) -> String?,
    ): String? {
        val identity = verifiedIdentity(reply, verifiedPayloadHash) ?: return null
        return verifiedVersion(reply.text.removePrefix(SUCCESS).substringBeforeLast(DELIVERY), target, identity)
    }

    fun verifiedVersion(
        text: String,
        target: String,
        identity: String,
    ): String? {
        val payload = objectOrNull(text)
        return when {
            payload == null || payload.string("type") != "file" -> null
            payload.string("path") != target || "truncated" in payload -> null
            sha256(CanonicalArgs.canonicalize(payload).toByteArray()) != identity -> null
            "sha256" in payload -> payload.string("sha256")?.takeIf(FULL_HASH::matches)
            else -> completeBytes(payload)?.let(::sha256)
        }
    }

    private fun verifiedIdentity(
        reply: ModelMessage,
        lookup: (String, String) -> String?,
    ): String? {
        if (reply.isToolError || !reply.text.startsWith(SUCCESS)) return null
        val delivery = objectOrNull(reply.text.substringAfterLast(DELIVERY, ""))?.string("callRef")
        return delivery?.split('/')?.takeIf { it.size == 2 && it.none(String::isBlank) }?.let { lookup(it[0], it[1]) }
    }

    private fun completeBytes(output: JsonObject): ByteArray? {
        val complete =
            output["offset"] == JsonPrimitive(0) && output["eof"] == JsonPrimitive(true)
        if (!complete || output.string("encoding") !in setOf("UTF8", "EMPTY")) return null
        return output.string("text")?.toByteArray(Charsets.UTF_8)?.takeIf { bytes ->
            val expected = JsonPrimitive(bytes.size)
            bytes.size <= SMALL_FILE_BYTES && LENGTH_FIELDS.all { output[it] == expected }
        }
    }

    private val FULL_HASH = Regex("[0-9a-f]{64}")
    private val LENGTH_FIELDS = listOf("consumedBytes", "nextOffset", "windowLength", "sizeBytes")

    private fun sha256(bytes: ByteArray) = Hex.encode(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun objectOrNull(text: String): JsonObject? =
        try {
            JsonInputLimits.requireSafeNesting(text)
            (Json.parseToJsonElement(text) as? JsonObject)?.takeIf {
                ToolJsonBudget.violation(it, checkNumbers = false) == null
            }
        } catch (_: IllegalArgumentException) {
            null
        }
}

internal fun JsonObject.observedFilePath(): FileScopePath? =
    string("path")?.let { reference ->
        try {
            FileScopePath.fromModelReference(reference).takeIf { it.toModelReference() == reference }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
