package com.hilex.app.provider

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ProviderProvisioningKind
import com.hilex.core.model.ProviderTransport
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.SizeRetryAuthorization
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach

internal class BoundSubscriptionAccount(
    val revision: String,
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<BoundSubscriptionAccount>
}

/** A Turn uses one exact target for ordinary requests, compaction and tool backfill. */
internal class BoundModelProvider(
    private val delegate: ModelProvider,
    private val model: String,
    private val conversationAllowed: suspend () -> Boolean = { true },
    private val onFailure: (ModelEvent.Error) -> Unit = {},
    private val configurationCurrent: suspend () -> Boolean = { true },
    private val subscriptionAccount: BoundSubscriptionAccount? = null,
    private val accountRejection: suspend () -> ModelEvent.Error?,
) : ModelProvider by delegate {
    init {
        require(delegate.descriptor.model == model)
    }

    override fun stream(request: ModelRequest): Flow<ModelEvent> =
        flow {
            val denied = rejection(request)
            if (denied != null) {
                emit(denied)
            } else {
                emitAll(
                    delegate
                        .stream(request)
                        .flowOn(
                            SizeRetryAuthorization { rejection(request) } +
                                (subscriptionAccount ?: kotlin.coroutines.EmptyCoroutineContext),
                        ).onEach { if (it is ModelEvent.Error) onFailure(it) },
                )
            }
        }

    private suspend fun rejection(request: ModelRequest): ModelEvent.Error? {
        if (request.model != model) return ModelEvent.Error(ModelErrorCode.PROTOCOL, false)
        return accountRejection() ?: when {
            !configurationCurrent() -> {
                ModelEvent.Error(
                    ModelErrorCode.PROTOCOL,
                    false,
                    ModelFailureDiagnostic(
                        ModelFailureDiagnostic.Stage.CONFIGURATION,
                        ModelFailureDiagnostic.Reason.INVALID_CONFIGURATION,
                        adapterRetryable = false,
                    ),
                )
            }

            !conversationAllowed() -> {
                ModelEvent.Error(ModelErrorCode.PROTOCOL, false)
            }

            else -> {
                null
            }
        }
    }
}

/** Only an already-admitted, user-configured network client can retain its original endpoint. */
internal fun ProviderConfig.permitsBoundSend(
    current: ProviderConfig,
    selectable: Boolean,
    admittedEndpoint: Boolean,
): Boolean {
    val sameAuthority = id == current.id && auth == current.auth && headers == current.headers
    if (!sameAuthority || provisioning != current.provisioning) return false
    val customNetwork =
        provisioning == ProviderProvisioningKind.USER_CONFIGURED &&
            transport is ProviderTransport.Network && current.transport is ProviderTransport.Network
    return if (transport ==
        current.transport
    ) {
        selectable
    } else {
        admittedEndpoint && customNetwork && protocol == current.protocol
    }
}
