package com.hilex.app.vision

import com.hilex.app.R
import com.hilex.core.model.Clock
import com.hilex.core.model.ImageBinding
import com.hilex.core.model.ImageReference
import com.hilex.core.model.ProviderTransport
import com.hilex.core.model.Sha256
import com.hilex.core.storage.repository.InteractionReceiptRepository
import com.hilex.core.storage.repository.ReceiptResult
import com.hilex.feature.conversation.application.EgressDisclosure
import com.hilex.provider.api.ProviderConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import java.security.MessageDigest

/** Data disclosure only: never creates a Tool Approval or changes a session permission preset. */
class ToolVisionConsent(
    private val receipts: InteractionReceiptRepository,
    private val clock: Clock,
    val mobileScreens: MobileUseScreenConsent = MobileUseScreenConsent(clock),
    private val permitsImageDelivery: (ImageReference, ProviderConfig) -> Boolean = { _, _ -> false },
) {
    data class Pending(
        val id: String,
        val sessionId: String,
        val summary: EgressDisclosure.EgressSummary,
        val turnId: String,
        val expiresAt: Long,
    )

    private class Answer {
        val choice = CompletableDeferred<Boolean>()
        val committed = CompletableDeferred<Boolean>()
    }

    private val lock = Any()
    private val answers = mutableMapOf<String, Answer>()
    private val _pending = MutableStateFlow<List<Pending>>(emptyList())
    val pending: StateFlow<List<Pending>> = _pending

    /** Presentation only; a pending receipt never grants permission or changes the Turn state. */
    fun hasPending(
        sessionId: String,
        turnId: String,
    ): Boolean =
        _pending.value.any { pending ->
            pending.sessionId == sessionId && pending.turnId == turnId &&
                clock.now().toEpochMilli() < pending.expiresAt
        }

    suspend fun request(
        image: ImageReference,
        config: ProviderConfig,
        summary: EgressDisclosure.EgressSummary,
    ): String? {
        val id = identity(image, config)
        val receipt = receipts.find(id)
        if (receipt != null && receipt.state != "PENDING") return id.takeIf { granted(image, config, id) }
        return if (receipt == null && permitsImageDelivery(image, config)) {
            MODE_GRANT_PREFIX + id
        } else {
            val allowed = awaitDisclosure(id, requireNotNull(image.binding), summary, "Tool image data disclosure")
            id.takeIf { allowed && granted(image, config, id) }
        }
    }

    /** A separate file read can inherit the screen-sharing grant from its registered source. */
    suspend fun requestMobileScreen(
        image: ImageReference,
        config: ProviderConfig,
    ): String? = mobileScreens.requestId(image, config)

    /** Ordinary images retain their existing content-bound disclosure workflow. */
    @Suppress("LongMethod") // Keep receipt ownership, pending publication and cancellation under one await lifecycle.
    private suspend fun awaitDisclosure(
        id: String,
        binding: ImageBinding,
        summary: EgressDisclosure.EgressSummary,
        description: String,
    ): Boolean {
        var owner = false
        val answer =
            synchronized(lock) {
                answers[id] ?: Answer().also {
                    val now = clock.now().toEpochMilli()
                    if (receipts.find(id) == null) {
                        receipts.open(
                            InteractionReceiptRepository.ReceiptRequest(
                                id,
                                binding.sessionId,
                                requireNotNull(binding.turnId),
                                id,
                                1,
                                description,
                                now,
                                WAIT_MILLIS,
                            ),
                        )
                        answers[id] = it
                        _pending.value = _pending.value +
                            Pending(
                                id,
                                binding.sessionId,
                                summary,
                                requireNotNull(binding.turnId),
                                now + WAIT_MILLIS,
                            )
                        owner = true
                    } else {
                        val receipt = receipts.find(id)
                        val allowed =
                            receipt?.sessionId == binding.sessionId && receipt.state == "ANSWERED" &&
                                receipt.requestId == id && receipt.createdAt <= now && now < receipt.expiresAt &&
                                receipt.answerHash == decisionHash(id, true)
                        it.committed.complete(allowed)
                    }
                }
            }
        if (!owner) return withTimeoutOrNull(WAIT_MILLIS) { answer.committed.await() } == true
        try {
            val allowed = withTimeoutOrNull(WAIT_MILLIS) { answer.choice.await() } == true
            val outcome = receipts.answer(id, decisionHash(id, allowed), clock.now().toEpochMilli())
            val committed = allowed && outcome is ReceiptResult.Answered
            answer.committed.complete(committed)
            return committed
        } finally {
            withContext(NonCancellable) {
                answer.committed.complete(false)
                try {
                    receipts.cancel(id)
                } finally {
                    synchronized(lock) {
                        answers.remove(id)
                        _pending.value = _pending.value.filterNot { it.id == id }
                    }
                }
            }
        }
    }

    /** Invoked only by the existing disclosure dialog's explicit user action. */
    fun respond(
        id: String,
        allowed: Boolean,
    ) {
        synchronized(lock) { answers[id]?.choice?.complete(allowed) }
    }

    fun granted(
        image: ImageReference,
        config: ProviderConfig,
        id: String,
    ): Boolean =
        when {
            id.startsWith(MobileUseScreenConsent.PREFIX) -> {
                mobileScreens.granted(image, config, id)
            }

            id.startsWith(MODE_GRANT_PREFIX) -> {
                id == MODE_GRANT_PREFIX + identity(image, config) && permitsImageDelivery(image, config)
            }

            else -> {
                imageGranted(image, config, id)
            }
        }

    private fun imageGranted(
        image: ImageReference,
        config: ProviderConfig,
        id: String,
    ): Boolean {
        val binding = image.binding ?: return false
        val receipt = receipts.find(id)
        val now = clock.now().toEpochMilli()
        return receipt != null && id == identity(image, config) &&
            receipt.sessionId == binding.sessionId && receipt.turnId == binding.turnId &&
            receipt.requestId == id && receipt.state == "ANSWERED" &&
            receipt.createdAt <= now && now < receipt.expiresAt && receipt.answerHash == decisionHash(id, true)
    }

    companion object {
        private const val WAIT_MILLIS = 600_000L
        private const val MODE_GRANT_PREFIX = "permission-mode-"

        /** Exact content/destination identity for ordinary images; not a reusable screen permission. */
        fun identity(
            image: ImageReference,
            config: ProviderConfig,
        ): String {
            val binding: ImageBinding = requireNotNull(image.binding)
            val material =
                buildJsonArray {
                    add(binding.sessionId)
                    add(binding.turnId)
                    add(binding.messageId)
                    add(image.ref.value)
                    add(binding.sha256)
                    add(image.mediaType)
                    add(binding.modelId)
                    add(config.id)
                    add(config.connection.toString())
                    config.headers.toSortedMap().forEach { (key, value) ->
                        add(key)
                        add(value)
                    }
                }.toString()
            return "image-consent-" + digest(material)
        }

        internal fun recipientHash(
            model: String,
            config: ProviderConfig,
        ): Sha256 =
            Sha256(
                digest(
                    buildJsonArray {
                        add(model)
                        add(config.id)
                        add(config.transport.cacheKey)
                        add(config.provisioning.name)
                        add(config.auth.toString())
                        config.headers.toSortedMap().forEach { (key, value) ->
                            add(key)
                            add(value)
                        }
                    }.toString(),
                ),
            )

        private fun decisionHash(
            id: String,
            allowed: Boolean,
        ) = digest("$id:${if (allowed) "ALLOW" else "DENY"}")

        private fun digest(value: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
