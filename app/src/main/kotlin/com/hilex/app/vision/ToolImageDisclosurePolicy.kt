package com.hilex.app.vision

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.application.tools.BoundFileIdentity
import com.hilex.core.model.AttachmentPurpose
import com.hilex.core.model.ImageReference
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.core.storage.entity.ToolResultEntity
import com.hilex.core.workspace.FileScopePath
import com.hilex.provider.api.ProviderConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.CancellationException

/** Ordinary observations only. The caller checks native/inherited screen provenance separately. */
@Suppress("TooGenericExceptionCaught", "SwallowedException") // Unavailable/corrupt facts never grant disclosure.
internal fun allowsToolImageDisclosure(
    storage: HelixStorage,
    reference: ImageReference,
    recipient: ProviderConfig,
    fileIdentity: BoundFileIdentity = BoundFileIdentity(),
): Boolean =
    try {
        var allowed = false
        storage.withTransaction { allowed = storage.allowsBoundObservation(reference, fileIdentity, recipient) }
        allowed
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

@Suppress("ReturnCount") // Every missing link, including under Full Access, fails closed.
private fun HelixStorage.allowsBoundObservation(
    image: ImageReference,
    identity: BoundFileIdentity,
    recipient: ProviderConfig,
): Boolean {
    val binding = image.binding ?: return false
    val turn = binding.turnId?.let(turns::find) ?: return false
    val state = TurnState.valueOf(turn.state)
    if (turn.sessionId != binding.sessionId || state.isTerminal ||
        state in setOf(TurnState.CANCELLING, TurnState.NEEDS_REVIEW)
    ) {
        return false
    }
    val session = sessions.find(turn.sessionId) ?: return false
    val message = messages.find(binding.messageId) ?: return false
    if (!message.isCurrentToolResult(session.id, turn.id)) return false
    val call = verifiedProducerFor(message, image, turn.id) ?: return false
    val config = sessionPermissionConfigs.forSession(session.id) ?: sessionPermissionConfigs.appDefault()
    if (allowsApprovedSnapshot(config, call, image, recipient)) return true
    return sourcePermitted(config, call.name, call.argsJson, identity, workspace = {
        val current = workspaces.binding(session.id) ?: return@sourcePermitted null
        FileScopePath(current.workspaceId, current.relativePath).takeIf {
            it.toModelReference() == session.directoryRef && workspaces.find(it.scopeId)?.availability == "READY"
        }
    }, documentPath = { documentSnapshots.find(session.id, it)?.sourcePath })
}

@Suppress("ReturnCount") // No inference from a partial or unavailable result envelope.
private fun HelixStorage.verifiedProducerFor(
    message: MessageEntity,
    image: ImageReference,
    turnId: String,
): ToolCallEntity? {
    val ordinal = boundObservationOrdinal(image, message) ?: return null
    val body =
        messages.readContentBounded(message, com.hilex.core.agent.ContextSourceSnapshot.MAX_BODY_BYTES) ?: return null
    val content = Json.parseToJsonElement(body) as? JsonObject ?: return null
    val callId = observationCallId(content, image, ordinal) ?: return null
    return toolCalls.byTurnAndCallId(turnId, callId)?.takeIf {
        verifiedImageProducer(it, toolResults.byToolCall(it.id), content.string("tool"))
    }
}

private fun MessageEntity.isCurrentToolResult(
    session: String,
    turn: String,
): Boolean =
    sessionId == session && turnId == turn && role == "TOOL" && kind == ChatHistoryBuilder.KIND_TOOL_RESULT &&
        supersededBy == null

private fun HelixStorage.boundObservationOrdinal(
    image: ImageReference,
    message: MessageEntity,
): Int? {
    val binding = requireNotNull(image.binding)
    val attachment = messageAttachments.listByMessage(message.id).singleOrNull { it.artifactId == image.ref.value }
    if (attachment?.purpose != AttachmentPurpose.TOOL_OBSERVATION ||
        attachment.boundSha256 != binding.sha256
    ) {
        return null
    }
    val artifact = artifacts.resolve(attachment.artifactId)
    return attachment.ordinal.takeIf {
        artifact.sha256 == binding.sha256 && artifact.mediaType == image.mediaType &&
            artifact.sessionId == message.sessionId && artifact.turnId == message.turnId
    }
}

internal fun verifiedImageProducer(
    call: ToolCallEntity,
    result: ToolResultEntity?,
    name: String?,
): Boolean =
    result?.toolCallId == call.id && result.verified && result.status == "SUCCEEDED" &&
        call.name == name && call.state == "COMPLETED" &&
        call.argsHash == FileContentStore.sha256Hex(call.argsJson.toByteArray(Charsets.UTF_8))

/** callRef is host-written turn/local-call identity; `id` is the provider's wire ID, not local authority. */
@Suppress("ReturnCount") // Missing ordered host facts cannot identify a call.
internal fun observationCallId(
    content: JsonObject,
    image: ImageReference,
    ordinal: Int,
): String? {
    val binding = image.binding ?: return null
    val fact = (content["visualArtifacts"] as? JsonArray)?.getOrNull(ordinal) as? JsonObject ?: return null
    val sameArtifact = fact.string("artifactId") == image.ref.value && fact.string("sha256") == binding.sha256
    if (!sameArtifact || fact.string("mediaType") != image.mediaType || content.string("status") != "SUCCEEDED") {
        return null
    }
    val ref = content.string("callRef") ?: return null
    return ref.substringAfter('/').takeIf { it.isNotBlank() && '/' !in it && ref == "${binding.turnId}/$it" }
}

@Suppress("ReturnCount") // Check the preset before looking up any workspace-only evidence.
internal fun sourcePermitted(
    config: SessionPermissionConfig,
    tool: String,
    argsJson: String,
    identity: BoundFileIdentity,
    workspace: () -> FileScopePath?,
    documentPath: (String) -> String?,
): Boolean {
    if (tool in setOf("mobile_capture_series", "mobile_screen") ||
        config.mode !in setOf(SessionPermissionMode.FULL_ACCESS, SessionPermissionMode.WORKSPACE_TRUSTED)
    ) {
        return false
    }
    if (config.rules != SessionPermissionConfig.presetRules(config.mode)) return false
    if (config.mode == SessionPermissionMode.FULL_ACCESS) return true
    val root = workspace() ?: return false
    val args = Json.parseToJsonElement(argsJson) as? JsonObject ?: return false
    val source =
        when (tool) {
            "view_image" -> args.string("path")
            "documents_view" -> args.string("documentRef")?.let(documentPath)
            else -> null // A browser/MCP capture written inside a workspace did not originate there.
        } ?: return false
    val path = FileScopePath.fromModelReference(source)
    return !path.isRoot && source == path.toModelReference() && identity.contains(root, path)
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
