package com.hilex.app.chat

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.provider.ProviderService
import com.hilex.app.vision.ToolImageWindow
import com.hilex.app.vision.ToolVisionConsent
import com.hilex.core.model.AttachmentPurpose
import com.hilex.core.model.ImageBinding
import com.hilex.core.model.ImageReference
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ProviderTransport
import com.hilex.core.model.ToolImageOmission
import com.hilex.core.model.ToolImageSelection
import com.hilex.core.model.VisualArtifact
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.MessageAttachmentEntity
import com.hilex.feature.conversation.application.EgressDisclosure
import com.hilex.provider.api.ProviderConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Rebuilds TOOL pixels from committed attachment relations, never from arbitrary tool JSON alone. */
internal class ToolVisualFeedback(
    private val attachmentsFor: (String) -> List<MessageAttachmentEntity>,
    private val artifactFor: (String) -> com.hilex.core.storage.entity.ArtifactEntity,
    private val visionAvailable: suspend (String, String) -> Boolean,
    private val configFor: suspend (String) -> ProviderConfig,
    private val consent: ToolVisionConsent,
) {
    constructor(storage: HelixStorage, providers: ProviderService, consent: ToolVisionConsent) : this(
        storage.messageAttachments::listByMessage,
        storage.artifacts::resolve,
        { provider, model -> providers.capabilitiesFor(provider, model)?.vision == true },
        providers::storedConfig,
        consent,
    )

    suspend fun restore(
        target: Target,
        messages: List<ModelMessage>,
        rows: List<ChatHistoryBuilder.PersistedRow>,
        responseReview: Boolean = false,
        imageFor: suspend (MessageAttachmentEntity) -> ImageReference?,
    ): List<ModelMessage> {
        val toolRows = rows.filter { it.role == ModelRole.TOOL.name && it.kind == ChatHistoryBuilder.KIND_TOOL_RESULT }
        val toolIndices = messages.indices.filter { messages[it].role == ModelRole.TOOL }
        require(toolRows.size == toolIndices.size) { "Tool observation rows do not match model results" }
        val bound =
            toolRows.map { row ->
                row.messageId
                    ?.let(attachmentsFor)
                    .orEmpty()
                    .filter { AttachmentPurpose.isToolObservation(it.purpose) }
            }
        if (responseReview || bound.all { it.isEmpty() }) {
            val observed = toolIndices.filterIndexed { index, _ -> bound[index].isNotEmpty() }.toSet()
            return messages.mapIndexed { index, message ->
                if (index in observed) note(message, ToolImageOmission.RESPONSE_REVIEW) else message
            }
        }
        var remaining =
            ToolImageWindow.remaining(
                messages.flatMap { it.images }.map { artifactFor(it.ref.value).size },
            )
        val selected =
            ToolImageWindow.select(
                target.turnId,
                toolRows.indices.map { if (bound[it].isNotEmpty()) toolRows[it].turnId else null },
                ToolImageWindow.latestBatchSize(messages),
            )
        val output = messages.toMutableList()
        val vision = visionAvailable(target.config.id, target.model)
        // Spend the remaining image budget on the freshest observations first, preserving transcript order.
        for (index in toolRows.indices.reversed().filter { bound[it].isNotEmpty() }) {
            val messageIndex = toolIndices[index]
            val message = messages[messageIndex]
            val projected =
                when {
                    index !in selected && !retainFileImages(target, toolRows[index], message, bound[index]) -> {
                        Projection(note(message, ToolImageOmission.OUTSIDE_RECENT_WINDOW))
                    }

                    !vision -> {
                        Projection(note(message, ToolImageOmission.VISION_UNAVAILABLE))
                    }

                    else -> {
                        observe(target, toolRows[index], message, bound[index], remaining, imageFor)
                    }
                }
            output[messageIndex] = projected.message
            remaining -= projected.bytes
        }
        return output
    }

    private fun retainFileImages(
        target: Target,
        row: ChatHistoryBuilder.PersistedRow,
        message: ModelMessage,
        attachments: List<MessageAttachmentEntity>,
    ): Boolean =
        target.turnId != null && row.turnId == target.turnId && message.toolName?.value == "view_image" &&
            attachments.all {
                it.purpose == AttachmentPurpose.TOOL_OBSERVATION &&
                    !consent.mobileScreens.isScreenArtifact(it.artifactId)
            }

    data class Target(
        val sessionId: String,
        val turnId: String?,
        val config: ProviderConfig,
        val model: String,
    )

    private data class Projection(
        val message: ModelMessage,
        val bytes: Long = 0,
    )

    private suspend fun observe(
        target: Target,
        row: ChatHistoryBuilder.PersistedRow,
        message: ModelMessage,
        attachments: List<MessageAttachmentEntity>,
        remaining: Long,
        imageFor: suspend (MessageAttachmentEntity) -> ImageReference?,
    ): Projection {
        val facts = visualFacts(requireNotNull(row.content))
        // Forks copy the attachment, not the original receipt. Never follow a stale source-session ID.
        if (facts.map { it.artifactId } != attachments.map { it.artifactId }) {
            return Projection(note(message, ToolImageOmission.ARTIFACT_UNAVAILABLE))
        }
        val bound = mutableListOf<ImageReference>()
        val included = mutableListOf<Int>()
        val omitted = mutableSetOf<ToolImageOmission>()
        var bytes = 0L
        attachments.forEachIndexed { index, attachment ->
            val size = ToolImageWindow.base64Bytes(facts[index].sizeBytes)
            if (bound.size == ModelMessage.MAX_IMAGES_PER_MESSAGE || bytes + size > remaining) {
                omitted += ToolImageOmission.IMAGE_BUDGET_EXCEEDED
            } else {
                val image =
                    try {
                        imageFor(attachment)
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                if (image == null) {
                    omitted += ToolImageOmission.ARTIFACT_UNAVAILABLE
                } else {
                    val authorized = bindObservation(target, message, attachment, facts[index], image)
                    if (authorized == null) {
                        omitted += ToolImageOmission.DISCLOSURE_UNAVAILABLE
                    } else {
                        bound += authorized
                        included += index + 1
                        bytes += size
                    }
                }
            }
        }
        return if (bound.isEmpty() && omitted.size == 1) {
            Projection(note(message, omitted.single()))
        } else {
            bound.firstOrNull()?.let { verifyTarget(target, it) }
            val selection = if (omitted.isEmpty()) null else ToolImageSelection(included, attachments.size, omitted)
            Projection(message.copy(images = bound, toolImageSelection = selection), bytes)
        }
    }

    private suspend fun bindObservation(
        target: Target,
        message: ModelMessage,
        attachment: MessageAttachmentEntity,
        facts: VisualArtifact,
        image: ImageReference,
    ): ImageReference? {
        require(attachment.artifactId == image.ref.value && attachment.boundSha256 == image.binding?.sha256) {
            "Tool image attachment changed"
        }
        val artifact = artifactFor(image.ref.value)
        require(
            facts.artifactId == artifact.id && facts.sha256 == artifact.sha256 &&
                facts.sizeBytes == artifact.size && facts.mediaType == artifact.mediaType &&
                artifact.sessionId == target.sessionId && artifact.turnId == target.turnId,
        ) { "Tool image provenance changed" }
        val requested =
            image.copy(
                binding = requireNotNull(image.binding).copy(turnId = target.turnId, modelId = target.model),
            )
        return requestBinding(
            target,
            message,
            requested,
            attachment.purpose,
            facts,
        )?.let { requested.copy(binding = it) }
    }

    private suspend fun requestBinding(
        target: Target,
        message: ModelMessage,
        image: ImageReference,
        purpose: String,
        facts: VisualArtifact,
    ): ImageBinding? {
        val binding = requireNotNull(image.binding)
        return when {
            purpose == AttachmentPurpose.SCREEN_CAPTURE -> {
                binding.copy(destinationIdentity = ToolVisionConsent.identity(image, target.config))
            }

            message.toolName?.value in setOf("mobile_capture_series", "mobile_screen") -> {
                null
            }

            consent.mobileScreens.isScreenImage(image) -> {
                consent.requestMobileScreen(image, target.config)?.let { binding.copy(consentId = it) }
            }

            target.config.transport == ProviderTransport.OnDeviceLocal -> {
                binding
            }

            else -> {
                disclose(target, message, image, facts)?.let { binding.copy(consentId = it) }
            }
        }
    }

    private suspend fun disclose(
        target: Target,
        message: ModelMessage,
        image: ImageReference,
        facts: VisualArtifact,
    ): String? {
        val config = target.config
        val destination =
            EgressDisclosure.EgressTarget(
                config.id,
                "${config.displayName} / ${target.model}",
                (config.transport as? ProviderTransport.Network)?.protocol,
                (config.transport as? ProviderTransport.Network)?.endpoint?.origin.orEmpty(),
                config.residence(),
            )
        val source = "${message.toolName!!.value}: ${facts.artifactId} (${facts.sha256.take(12)})"
        val decision =
            EgressDisclosure.decide(
                listOf(
                    EgressDisclosure.OutgoingContent.Image(
                        source,
                        facts.sizeBytes,
                        facts.sha256,
                        facts.mediaType,
                        facts.width,
                        facts.height,
                    ),
                ),
                "",
                destination,
            )
        return if (decision is EgressDisclosure.Decision.Confirm) {
            consent.request(
                image,
                config,
                decision.summary,
            )
        } else {
            null
        }
    }

    private suspend fun verifyTarget(
        target: Target,
        image: ImageReference,
    ) {
        val latest = configFor(target.config.id)
        check(ToolVisionConsent.identity(image, latest) == ToolVisionConsent.identity(image, target.config)) {
            "Image destination changed; request fresh consent"
        }
        check(visionAvailable(target.config.id, target.model)) { "Vision capability changed" }
    }

    private fun visualFacts(content: String): List<VisualArtifact> =
        Json.parseToJsonElement(content).jsonObject.getValue("visualArtifacts").jsonArray.map { element ->
            val value = element.jsonObject
            VisualArtifact(
                value.getValue("artifactId").jsonPrimitive.content,
                value.getValue("sha256").jsonPrimitive.content,
                value.getValue("mediaType").jsonPrimitive.content,
                value.getValue("sizeBytes").jsonPrimitive.long,
                value.getValue("width").jsonPrimitive.int,
                value.getValue("height").jsonPrimitive.int,
            )
        }

    private fun note(
        message: ModelMessage,
        reason: ToolImageOmission,
    ) = message.copy(images = emptyList(), imageOmission = reason)
}
