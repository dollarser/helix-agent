package com.helix.app.application.tools

import com.helix.core.model.Sha256
import com.helix.core.model.ToolDispatchOutcome
import com.helix.core.workspace.FileScopePath
import com.helix.tools.framework.ToolDispatchRequest
import kotlinx.serialization.json.JsonObject
import java.util.UUID

internal interface ScriptReadOwner {
    val reads: ScriptReadObservations
}

/** One original execution only. A verified dispatch is not a delivered observation until its peer
 * returns the unpredictable receipt at the end of the bounded response. Never consult file contents. */
internal class ScriptReadObservations {
    private data class Read(
        val id: String,
        var version: Sha256? = null,
        var receipt: String? = null,
        var delivered: Boolean = false,
    )

    private val latest = mutableMapOf<FileScopePath, Read>()

    fun prepare(
        request: ToolDispatchRequest,
        identity: BoundFileIdentity,
    ): ToolDispatchRequest {
        if (request.toolName.value == "read") {
            request.args.observedFilePath()?.let { begin(request.toolCallId, it, identity) }
        }
        val version = bind(request.toolName.value, request.args, identity) ?: return request
        return request.copy(observedFileVersion = version)
    }

    @Synchronized
    fun invalidate() = latest.clear()

    fun settled(
        id: String,
        outcome: ToolDispatchOutcome,
        verifiedHash: () -> String?,
    ) {
        val result = (outcome as? ToolDispatchOutcome.Succeeded)?.result?.takeUnless { it.truncated } ?: return
        val path = synchronized(this) { latest.entries.singleOrNull { it.value.id == id }?.key } ?: return
        verifiedHash()?.let { hash ->
            FileEditObservation.verifiedVersion(result.payload, path.toModelReference(), hash)?.let {
                verified(id, path, Sha256(it))
            }
        }
    }

    @Synchronized
    fun begin(
        id: String,
        path: FileScopePath,
        identity: BoundFileIdentity,
    ) {
        latest.keys.removeAll { identity.sameFile(it, path) }
        latest[path] = Read(id)
    }

    @Synchronized
    fun verified(
        id: String,
        path: FileScopePath,
        version: Sha256,
    ) {
        latest[path]?.takeIf { it.id == id }?.apply {
            this.version = version
            receipt = UUID.randomUUID().toString()
        }
    }

    @Synchronized
    fun receipt(id: String): String? = latest.values.singleOrNull { it.id == id }?.receipt

    @Synchronized
    fun acknowledge(receipt: String) {
        latest.values.singleOrNull { it.receipt == receipt }?.apply {
            delivered = true
            this.receipt = null
        }
    }

    @Synchronized
    fun bind(
        tool: String,
        args: JsonObject,
        identity: BoundFileIdentity,
    ): Sha256? {
        val target = FileEditObservation.mutationTarget(tool, args) ?: return null
        return latest.entries
            .singleOrNull {
                identity.sameFile(
                    it.key,
                    target,
                )
            }?.value
            ?.takeIf { it.delivered }
            ?.version
    }
}
