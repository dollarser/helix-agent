package com.hilex.app.chat

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.vision.ToolVisionConsent
import com.hilex.core.model.ArtifactRef
import com.hilex.core.model.AssistantToolCall
import com.hilex.core.model.AttachmentPurpose
import com.hilex.core.model.Clock
import com.hilex.core.model.ImageBinding
import com.hilex.core.model.ImageReference
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderAuth
import com.hilex.core.model.ProviderConnection
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ProviderProvisioningKind
import com.hilex.core.model.ProviderTransport
import com.hilex.core.model.SecretAlias
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolImageOmission
import com.hilex.core.model.ToolName
import com.hilex.core.model.VisionLimits
import com.hilex.core.storage.dao.InteractionReceiptDao
import com.hilex.core.storage.entity.ArtifactEntity
import com.hilex.core.storage.entity.InteractionReceiptEntity
import com.hilex.core.storage.entity.MessageAttachmentEntity
import com.hilex.core.storage.repository.InteractionReceiptRepository
import com.hilex.provider.api.ProviderConfig
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.time.Instant

/** Exercises the actual history projector with trusted-store fixtures, not a separate reimplementation. */
class ToolVisualFeedbackTest {
    @Test fun actualProjectorAddsPixelsOnlyAfterExplicitConsent() =
        runBlocking {
            val fixture = Fixture()
            val pending = async(start = CoroutineStart.UNDISPATCHED) { fixture.restore() }
            assertFalse(pending.isCompleted)
            fixture.consent.respond(
                fixture.consent.pending.value
                    .single()
                    .id,
                true,
            )
            val projected = pending.await()
            assertEquals(ModelRole.TOOL, projected.single().role)
            assertEquals(1, projected.single().images.size)
            assertTrue(
                projected
                    .single()
                    .images
                    .single()
                    .binding!!
                    .consentId != null,
            )
            assertTrue(
                fixture.messages
                    .single()
                    .images
                    .isEmpty(),
            )
            assertEquals(projected, fixture.restore())
            assertTrue(
                fixture.consent.pending.value
                    .isEmpty(),
            )
        }

    @Test fun responseReviewKeepsUserImagesAndToolEvidenceWithoutReloadingToolPixels() =
        runBlocking {
            val fixture = Fixture()
            val userImage = ImageReference(ArtifactRef("user"), "image/png")
            val user = ModelMessage(ModelRole.USER, "inspect", images = listOf(userImage))
            val receipt = fixture.messages.single().copy(text = "verified action; source=image")
            fixture.messages = listOf(user, receipt)
            val projected = fixture.restore(responseReview = true)
            assertEquals(user, projected.first())
            assertEquals(receipt, projected.last().withoutVisualProjection())
            assertEquals(com.hilex.core.model.ToolImageOmission.RESPONSE_REVIEW, projected.last().imageOmission)
            assertTrue(projected.last().images.isEmpty())
            assertEquals(0, fixture.imageReads)
            assertTrue(
                fixture.consent.pending.value
                    .isEmpty(),
            )
            fixture.relationPresent = false
            assertEquals(fixture.messages, fixture.restore(responseReview = true))
        }

    @Test fun rejectedDisclosurePreservesReceiptButExplicitlyOmitsPixels() =
        runBlocking {
            val fixture = Fixture()
            val pending = async(start = CoroutineStart.UNDISPATCHED) { fixture.restore() }
            fixture.consent.respond(
                fixture.consent.pending.value
                    .single()
                    .id,
                false,
            )
            val message = pending.await().single()
            assertTrue(message.images.isEmpty())
            assertTrue(message.modelText.contains("PIXELS_NOT_SENT"))
            assertEquals(fixture.messages.single().text, message.text)
            assertEquals(fixture.messages.single(), message.withoutVisualProjection())
            assertEquals("call", message.toolCallId!!.value)
            assertTrue(
                fixture
                    .restore()
                    .single()
                    .images
                    .isEmpty(),
            )
        }

    @Test fun unsupportedModelAndOldTurnNeverLoadOrDiscloseImageBytes() =
        runBlocking {
            val fixture = Fixture()
            fixture.vision = false
            assertTrue(
                fixture
                    .restore()
                    .single()
                    .modelText
                    .contains("VISION_UNAVAILABLE"),
            )
            fixture.vision = true
            assertTrue(
                fixture
                    .restore("successor")
                    .single()
                    .modelText
                    .contains("OUTSIDE_RECENT_WINDOW"),
            )
            assertEquals(0, fixture.imageReads)
            assertTrue(
                fixture.consent.pending.value
                    .isEmpty(),
            )
        }

    @Test fun arbitraryToolJsonCannotCreateAnImageWithoutTrustedAttachmentRelation() =
        runBlocking {
            val fixture = Fixture()
            fixture.relationPresent = false
            assertEquals(fixture.messages, fixture.restore())
            assertEquals(0, fixture.imageReads)
            assertTrue(
                fixture.consent.pending.value
                    .isEmpty(),
            )
        }

    @Test fun destinationChangeWhilePromptIsOpenPreventsVisualProjection() =
        runBlocking {
            val fixture = Fixture()
            val pending =
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { fixture.restore() }
                }
            fixture.destination = fixture.config("https://changed.example/v1")
            fixture.consent.respond(
                fixture.consent.pending.value
                    .single()
                    .id,
                true,
            )
            assertTrue(pending.await().exceptionOrNull() is IllegalStateException)
        }

    @Test fun corruptVisualFactsFailBeforeAnyPrompt() =
        runBlocking {
            val fixture = Fixture()
            fixture.artifact = fixture.artifact.copy(sha256 = "b".repeat(64))
            assertTrue(runCatching { fixture.restore() }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(
                fixture.consent.pending.value
                    .isEmpty(),
            )
        }

    @Test fun onDeviceVisionReceivesBoundPixelsWithoutNetworkDisclosure() =
        runBlocking {
            val fixture = Fixture()
            val local = fixture.localConfig()
            fixture.destination = local
            val message = fixture.restore(config = local).single()
            assertEquals(1, message.images.size)
            assertEquals(
                null,
                message.images
                    .single()
                    .binding!!
                    .consentId,
            )
            assertTrue(
                fixture.consent.pending.value
                    .isEmpty(),
            )
            assertEquals(1, fixture.imageReads)
        }

    @Test fun loopbackHttpIsNotTreatedAsDirectOnDeviceInference() =
        runBlocking {
            val fixture = Fixture()
            val network = fixture.config("http://127.0.0.1:11434/v1")
            fixture.destination = network
            val pending = async(start = CoroutineStart.UNDISPATCHED) { fixture.restore(config = network) }
            assertFalse(pending.isCompleted)
            fixture.consent.respond(
                fixture.consent.pending.value
                    .single()
                    .id,
                false,
            )
            assertTrue(
                pending
                    .await()
                    .single()
                    .images
                    .isEmpty(),
            )
        }

    @Test fun localDestinationDriftStillFailsBeforeImageProjection() =
        runBlocking {
            val fixture = Fixture()
            val local = fixture.localConfig()
            assertTrue(runCatching { fixture.restore(config = local) }.exceptionOrNull() is IllegalStateException)
            assertTrue(
                fixture.consent.pending.value
                    .isEmpty(),
            )
        }

    @Test fun viewImageWithTrustedScreenProvenanceUsesGrantForNetworkAndLocal() =
        runBlocking {
            for (local in listOf(false, true)) {
                val fixture = Fixture()
                if (local) fixture.destination = fixture.localConfig()
                fixture.registerNativeScreen()
                val first =
                    kotlinx.coroutines.withTimeout(
                        1000,
                    ) { fixture.restore(config = fixture.destination).single() }
                assertEquals("view_image", first.toolName!!.value)
                assertEquals(1, first.images.size)
                assertTrue(
                    fixture.consent.pending.value
                        .isEmpty(),
                )
                assertTrue(
                    first.images
                        .single()
                        .binding!!
                        .consentId!!
                        .startsWith("mobile-screen-consent-"),
                )
                fixture.phoneScope = null
                val denied =
                    kotlinx.coroutines.withTimeout(
                        1000,
                    ) { fixture.restore(config = fixture.destination).single() }
                assertTrue(denied.images.isEmpty())
                assertTrue(
                    fixture.consent.pending.value
                        .isEmpty(),
                )
            }
        }

    @Test fun nativeScreenCaptureProjectsWithoutSourceRegistrationOrGrantForBothTransports() =
        runBlocking {
            for (local in listOf(false, true)) {
                val fixture = Fixture(toolName = "mobile_capture_series", purpose = AttachmentPurpose.SCREEN_CAPTURE)
                if (local) fixture.destination = fixture.localConfig()
                fixture.phoneScope = null
                val message = fixture.restoreCurrentDestination()
                val image = message.images.single()
                assertEquals(ArtifactRef("image"), image.ref)
                assertEquals(
                    ImageBinding(
                        "s",
                        "message",
                        "a".repeat(64),
                        "turn",
                        "vision",
                        destinationIdentity = ToolVisionConsent.identity(image, fixture.destination),
                    ),
                    image.binding,
                )
                assertTrue(
                    fixture.consent.pending.value
                        .isEmpty(),
                )
            }
        }

    @Test fun screenshotWithoutScreenCaptureBindingWithholdsPixelsEvenWithLiveGrant() =
        runBlocking {
            for (local in listOf(false, true)) {
                val fixture = Fixture(toolName = "mobile_capture_series")
                if (local) fixture.destination = fixture.localConfig()
                fixture.registerNativeScreen()
                for (relationPresent in listOf(true, false)) {
                    fixture.relationPresent = relationPresent
                    val message = fixture.restoreCurrentDestination()
                    assertEquals(fixture.messages.single(), message.withoutVisualProjection())
                    assertTrue(message.images.isEmpty())
                    assertTrue(
                        fixture.consent.pending.value
                            .isEmpty(),
                    )
                }
            }
        }

    @Test fun newestCurrentTurnToolImageGetsTheLastAvailableImageBudget() =
        runBlocking {
            val fixture = Fixture()
            fixture.prepareCompetingImages(referenceCount = 3)
            val (user, older, newer) = fixture.restore(config = fixture.destination)

            assertEquals(fixture.messages[0], user)
            assertEquals(fixture.messages[1], older.withoutVisualProjection())
            assertTrue(older.images.isEmpty())
            assertEquals(ToolImageOmission.IMAGE_BUDGET_EXCEEDED, older.imageOmission)
            assertEquals(fixture.messages[2], newer.withoutVisualProjection())
            assertEquals(ArtifactRef("newer"), newer.images.single().ref)
            assertEquals(null, newer.imageOmission)
        }

    @Test fun bothCurrentTurnToolImagesStayInTranscriptOrderWhenTheyFit() =
        runBlocking {
            val fixture = Fixture()
            fixture.prepareCompetingImages(referenceCount = 2)
            val projected = fixture.restore(config = fixture.destination)

            assertEquals(fixture.messages.first(), projected.first())
            val observations = projected.drop(1)
            assertEquals(fixture.messages.drop(1), observations.map { it.withoutVisualProjection() })
            assertEquals(
                listOf(ArtifactRef("older"), ArtifactRef("newer")),
                observations.map { it.images.single().ref },
            )
            assertTrue(observations.all { it.imageOmission == null })
        }

    @Test fun serialImageReadsKeepEarlierFramesInTheirOriginalResults() =
        runBlocking {
            val frames = listOf("first", "middle", "last", "middle-again", "another-middle")
            val fixture = Fixture()
            fixture.prepareCompetingImages(0, frames, imageSize = 70)
            fixture.messages = listOf(fixture.messages.first()) +
                fixture.messages.drop(1).flatMap { result ->
                    val call = AssistantToolCall(result.toolCallId!!, result.toolName!!, "{}")
                    listOf(ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(call)), result)
                }
            val projected = fixture.restore(config = fixture.destination)
            assertEquals(fixture.messages, projected.map { it.withoutVisualProjection() })
            assertEquals(frames, projected.flatMap { message -> message.images.map { it.ref.value } })
        }

    @Test fun olderViewImageWithScreenProvenanceKeepsItsShortWindow() =
        runBlocking {
            val fixture = Fixture()
            fixture.registerNativeScreen()
            fixture.prepareCompetingImages(0, listOf("image", "file-1", "file-2"), imageSize = 70)
            val projected = fixture.restore(config = fixture.destination)
            assertEquals(ToolImageOmission.OUTSIDE_RECENT_WINDOW, projected[1].imageOmission)
            assertEquals(
                listOf("file-1", "file-2"),
                projected.flatMap { message ->
                    message.images.map { it.ref.value }
                },
            )
            assertEquals(2, fixture.imageReads)
        }

    @Test fun latestScreenBatchShowsAllFittingFramesAcrossTextResultsThenReturnsToRecentWindow() =
        runBlocking {
            val frames = List(8) { "frame-$it" }
            val fixture = Fixture(toolName = "mobile_capture_series", purpose = AttachmentPurpose.SCREEN_CAPTURE)
            fixture.prepareCompetingImages(0, frames, imageSize = 70)
            fixture.insertBatchWithTextResult()
            val projected = fixture.restore(config = fixture.destination)
            assertEquals(fixture.messages, projected.map { it.withoutVisualProjection() })
            assertEquals(frames, projected.flatMap { message -> message.images.map { it.ref.value } })
            fixture.messages += ModelMessage(ModelRole.ASSISTANT, "Reviewed the batch")
            val next = fixture.restore(config = fixture.destination)
            assertEquals(frames.takeLast(2), next.flatMap { message -> message.images.map { it.ref.value } })
            assertEquals(6, next.count { it.imageOmission == ToolImageOmission.OUTSIDE_RECENT_WINDOW })
        }

    @Test fun latestBatchReservesUserBytesAndOmitsOverflowAtItsOriginalPosition() =
        runBlocking {
            val fixture = Fixture()
            fixture.prepareCompetingImages(1, listOf("first", "second", "third", "fourth"))
            fixture.insertBatchWithTextResult()
            val projected = fixture.restore(config = fixture.destination)
            assertEquals(fixture.messages.first(), projected.first())
            assertEquals(fixture.messages.drop(1), projected.drop(1).map { it.withoutVisualProjection() })
            assertEquals(ToolImageOmission.IMAGE_BUDGET_EXCEEDED, projected[2].imageOmission)
            val ids = projected.flatMap { message -> message.images.map { it.ref.value } }
            assertEquals(listOf("reference-0", "second", "third", "fourth"), ids)
        }

    @Test fun multipleToolImagesRespectOriginalOrderAndRequestLimit() =
        runBlocking {
            val fixture = Fixture()
            val ids = List(6) { "saved-$it" }
            fixture.prepareImageBlocks(ids)
            val message = fixture.restore(config = fixture.destination).single()
            assertEquals(ids.take(4), message.images.map { it.ref.value })
            assertEquals(4, fixture.imageReads)
            assertEquals(listOf(1, 2, 3, 4), message.toolImageSelection?.included)
            assertTrue(message.modelText.contains("IMAGE_BUDGET_EXCEEDED"))
            assertEquals(fixture.messages.single(), message.withoutVisualProjection())
        }

    @Test fun forkedBindingNeverReadsOriginalImage() =
        runBlocking {
            val fixture = Fixture()
            fixture.prepareImageBlocks(listOf("forked"), listOf("source"))
            val message = fixture.restore(config = fixture.destination).single()
            assertEquals(ToolImageOmission.ARTIFACT_UNAVAILABLE, message.imageOmission)
            assertTrue(message.images.isEmpty())
            assertEquals(0, fixture.imageReads)
        }

    private class Fixture(
        private val toolName: String = "view_image",
        private val purpose: String = AttachmentPurpose.TOOL_OBSERVATION,
    ) {
        private val hash = "a".repeat(64)
        var artifact = ArtifactEntity("image", "s", "scope:app:output/image.png", "image/png", 70, hash, "turn")
        var relationPresent = true
        var vision = true
        var imageReads = 0
        var phoneScope: com.hilex.core.policy.AutomationSessionScope? =
            com.hilex.core.policy
                .AutomationSessionScope(emptySet(), emptySet(), 0, Instant.MAX, true, "grant")
        private val clock =
            object : Clock {
                override fun now(): Instant = Instant.ofEpochMilli(1000)
            }
        val consent =
            ToolVisionConsent(
                InteractionReceiptRepository(receiptDao()),
                clock,
                com.hilex.app.vision
                    .MobileUseScreenConsent(clock) { phoneScope },
            )

        fun config(endpoint: String = "https://fixture.example/v1") =
            ProviderConfig(
                "p",
                "Fixture",
                ProviderProtocol.OPENAI_RESPONSES,
                NormalizedEndpoint.parse(endpoint),
                "vision",
                emptyMap(),
                SecretAlias("fixture"),
                "{}",
            )

        fun localConfig() =
            ProviderConfig(
                "p",
                "On-device",
                ProviderConnection(
                    ProviderProvisioningKind.ON_DEVICE_ASSET,
                    ProviderTransport.OnDeviceLocal,
                    ProviderAuth.None,
                ),
                "vision",
                emptyMap(),
                "{}",
            )

        var destination = config()

        private fun toolRow(
            call: String,
            message: String,
            image: ArtifactEntity,
        ): ChatHistoryBuilder.PersistedRow {
            val json = """{"id":"$call","tool":"$toolName","status":"SUCCEEDED","summary":"prepared",
              "visualArtifacts":[{"artifactId":"${image.id}","sha256":"${image.sha256}","mediaType":"image/png",
              "sizeBytes":${image.size},"width":1,"height":1}]}"""
            return ChatHistoryBuilder.PersistedRow("turn", "TOOL", "TOOL_RESULT", json, message)
        }

        private var rows = listOf(toolRow("call", "message", artifact))
        private var imageByMessage = mapOf("message" to artifact.id)
        private var blockIds: List<String>? = null
        private var additionalArtifacts = emptyMap<String, ArtifactEntity>()
        var messages =
            listOf(
                ModelMessage(
                    ModelRole.TOOL,
                    "prepared",
                    toolCallId = ToolCallId("call"),
                    toolName = ToolName(toolName),
                ),
            )
        private val projector =
            ToolVisualFeedback(
                attachmentsFor = { id ->
                    if (relationPresent) {
                        (blockIds ?: listOf(imageByMessage.getValue(id))).mapIndexed { index, ref ->
                            MessageAttachmentEntity(1, id, ref, index, purpose, hash)
                        }
                    } else {
                        emptyList()
                    }
                },
                artifactFor = { id -> if (id == artifact.id) artifact else additionalArtifacts.getValue(id) },
                visionAvailable = {
                    _,
                    _,
                    ->
                    vision
                },
                configFor = { destination },
                consent = consent,
            )

        suspend fun restore(
            turn: String = "turn",
            config: ProviderConfig = config(),
            responseReview: Boolean = false,
        ) = projector.restore(
            ToolVisualFeedback.Target("s", turn, config, "vision"),
            messages,
            rows,
            responseReview,
        ) { relation ->
            imageReads++
            ImageReference(ArtifactRef(relation.artifactId), "image/png", ImageBinding("s", relation.messageId, hash))
        }

        suspend fun restoreCurrentDestination() =
            kotlinx.coroutines.withTimeout(2000) {
                restore(config = destination).single()
            }

        fun prepareImageBlocks(
            ids: List<String>,
            recorded: List<String> = ids,
        ) {
            destination = localConfig()
            blockIds = ids
            additionalArtifacts = ids.associateWith { artifact.copy(id = it) }
            val blocks =
                recorded.joinToString { id ->
                    """{"artifactId":"$id","sha256":"$hash","mediaType":"image/png",""" +
                        """"sizeBytes":70,"width":1,"height":1}"""
                }
            rows =
                listOf(
                    ChatHistoryBuilder.PersistedRow(
                        "turn",
                        "TOOL",
                        "TOOL_RESULT",
                        """{"visualArtifacts":[$blocks]}""",
                        "message",
                    ),
                )
        }

        fun prepareCompetingImages(
            referenceCount: Int,
            observations: List<String> = listOf("older", "newer"),
            imageSize: Long = VisionLimits.MAX_NORMALIZED_RAW_BYTES.toLong(),
        ) {
            destination = localConfig()
            val references = List(referenceCount) { "reference-$it" }
            additionalArtifacts =
                (references + observations).associateWith { id ->
                    artifact.copy(
                        id = id,
                        relativePath = "scope:app:output/$id.png",
                        size = imageSize,
                    )
                }
            imageByMessage = observations.associateBy { "message-$it" }
            rows = observations.map { toolRow("call-$it", "message-$it", additionalArtifacts.getValue(it)) }
            val user =
                ModelMessage(
                    ModelRole.USER,
                    "inspect",
                    images = references.map { ImageReference(ArtifactRef(it), "image/png") },
                )
            val receipt = messages.single()
            messages = listOf(user) + observations.map { receipt.copy(toolCallId = ToolCallId("call-$it")) }
        }

        fun insertBatchWithTextResult() {
            val text =
                ModelMessage(ModelRole.TOOL, "metadata", toolCallId = ToolCallId("text"), toolName = ToolName("read"))
            val results = messages.drop(1).toMutableList().apply { add(1, text) }
            val calls = results.map { AssistantToolCall(it.toolCallId!!, it.toolName!!, "{}") }
            messages = listOf(messages.first(), ModelMessage(ModelRole.ASSISTANT, "", toolCalls = calls)) + results
            val row = ChatHistoryBuilder.PersistedRow("turn", "TOOL", "TOOL_RESULT", "metadata")
            rows = rows.toMutableList().apply { add(1, row) }
        }

        fun registerNativeScreen() {
            val call =
                com.hilex.tools.framework.ExecutableToolCall(
                    "call",
                    "mobile_capture_series",
                    "1",
                    kotlinx.serialization.json.JsonObject(emptyMap()),
                    com.hilex.core.model.ExecutionTargetType.LOCAL_ANDROID,
                    Instant.MAX,
                    com.hilex.core.model.NoCancellation,
                    "s",
                    "turn",
                )
            consent.mobileScreens.register(
                call,
                com.hilex.core.model
                    .VisualArtifact("image", hash, "image/png", 70, 1, 1),
                phoneScope!!.toScopeRef(),
            )
        }

        private fun receiptDao(): InteractionReceiptDao {
            val rows = mutableMapOf<String, InteractionReceiptEntity>()
            return Proxy.newProxyInstance(
                InteractionReceiptDao::class.java.classLoader,
                arrayOf(InteractionReceiptDao::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "byId" -> {
                        rows[args[0]]
                    }

                    "insert" -> {
                        val row = args[0] as InteractionReceiptEntity
                        rows[row.id] = row
                        Unit
                    }

                    "supersedeOlder" -> {
                        0
                    }

                    "answer" -> {
                        val row = rows[args[0]]!!
                        check(row.state == "PENDING" && row.expiresAt > args[3] as Long)
                        rows[row.id] =
                            row.copy(
                                state = "ANSWERED",
                                answerHash = args[1] as String,
                                answeredAt = args[2] as Long,
                            )
                        1
                    }

                    "cancel" -> {
                        val row = rows[args[0]]!!
                        if (row.state == "PENDING") {
                            rows[row.id] = row.copy(state = "CANCELLED")
                            1
                        } else {
                            0
                        }
                    }

                    else -> {
                        error("Unexpected receipt operation ${method.name}")
                    }
                }
            } as InteractionReceiptDao
        }
    }
}
