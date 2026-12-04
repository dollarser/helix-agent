package com.hilex.feature.conversation.application.recovery

import com.hilex.core.policy.ForbiddenContentGuard
import com.hilex.feature.conversation.presentation.ChatScreenState
import com.hilex.feature.conversation.presentation.ProotRecoveryReport
import com.hilex.feature.conversation.presentation.ProotRecoveryStatus
import com.hilex.feature.conversation.presentation.SubscriptionRecoveryUi
import com.hilex.provider.api.SubscriptionRecoveredOutput
import com.hilex.provider.api.SubscriptionRecoveryStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Serializes explicit recovery actions without restarting a Turn or replaying a job. */
@Suppress("LongParameterList") // Closed persistence/runtime ports and the shared visible state.
class ChatRecoveryActions(
    private val store: RecoveryObservationStore,
    private val proot: ProotRecoveryPort,
    private val workScope: CoroutineScope,
    private val screenState: MutableStateFlow<ChatScreenState>,
    private val subscriptionRecovery: (String, String, Boolean) -> SubscriptionRecoveryStatus,
    private val subscriptionResultRecovery: (
        String,
        String,
        Boolean,
    ) -> SubscriptionRecoveredOutput?,
    onObservationPaused: (String) -> Unit = {},
) {
    private val subscriptionRecoveryMutex = kotlinx.coroutines.sync.Mutex()
    private val prootCollectionLock = Any()

    private val automaticCollection =
        AutomaticRecoveryCollection(
            workScope,
            screenState,
            subscriptionRecoveryMutex,
            subscriptionRecovery,
            subscriptionResultRecovery,
            ::collectProot,
            ::updateSubscriptionRecovery,
            {
                turn,
                call,
                ->
                proot.inspect(turn, call, false).status
            },
            onObservationPaused,
        )

    fun collectAutomatically() = automaticCollection.collect()

    /** Original identities only; callable while the conversation is not on screen. */
    @Suppress("TooGenericExceptionCaught") // Executor failure is UNKNOWN, not a success.
    suspend fun inspectOriginal(turnId: String): OriginalRecoveryEvidence {
        val original = store.originalTurn(turnId)
        val observations = RecoveryEvidence { ForbiddenContentGuard.reasonFor(it) != null }
        subscriptionRecoveryMutex.lock()
        try {
            original.subscriptionModelCallIds.forEach { modelCallId ->
                try {
                    val status = subscriptionRecovery(original.turnId, modelCallId, false)
                    val localOnly = status != SubscriptionRecoveryStatus.SUCCEEDED_UNVERIFIED
                    val output = subscriptionResultRecovery(original.turnId, modelCallId, localOnly)
                    observations.add(
                        "subscription",
                        modelCallId,
                        status.name,
                        output?.pages?.firstOrNull(),
                        output?.acknowledged,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    observations.add("subscription", modelCallId, "UNKNOWN:${error.javaClass.simpleName}", null)
                }
            }
        } finally {
            subscriptionRecoveryMutex.unlock()
        }
        original.unknownProotCallIds.forEach { callId ->
            try {
                val status =
                    proot.inspect(
                        original.turnId,
                        callId,
                        false,
                    )
                val output =
                    if (status.status == ProotRecoveryStatus.SUCCEEDED) {
                        collectProot(original.turnId, callId, false)
                    } else {
                        collectProot(original.turnId, callId, true)
                    }
                observations.add(
                    "proot.stdout",
                    callId,
                    status.status.name,
                    output?.stdout,
                    output?.acknowledged,
                )
                if (!output?.stderr.isNullOrBlank()) {
                    observations.add("proot.stderr", callId, status.status.name, output.stderr)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                observations.add("proot", callId, "UNKNOWN:${error.javaClass.simpleName}", null)
            }
        }
        return observations.finish(store.inspectionTargets(original.turnId, original.sessionId))
    }

    fun inspectInterruptedSubscription(
        turnId: String,
        modelCallId: String,
        stop: Boolean,
    ) {
        workScope.launch {
            subscriptionRecoveryMutex.lock()
            try {
                val row =
                    screenState.value.subscriptionRecoveries
                        .singleOrNull { it.turnId == turnId && it.modelCallId == modelCallId } ?: return@launch
                if (row.busy) return@launch
                updateSubscriptionRecovery(row.copy(busy = true))
                val status =
                    try {
                        subscriptionRecovery(turnId, modelCallId, stop)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        updateSubscriptionRecovery(row.copy(busy = false))
                        throw cancelled
                    } catch (_: Exception) {
                        SubscriptionRecoveryStatus.UNKNOWN
                    }
                updateSubscriptionRecovery(row.copy(status = status))
            } finally {
                subscriptionRecoveryMutex.unlock()
            }
        }
    }

    fun recoverInterruptedSubscriptionResult(
        turnId: String,
        modelCallId: String,
    ) {
        workScope.launch {
            subscriptionRecoveryMutex.lock()
            try {
                val row =
                    screenState.value.subscriptionRecoveries
                        .singleOrNull { it.turnId == turnId && it.modelCallId == modelCallId } ?: return@launch
                if (row.busy) return@launch
                updateSubscriptionRecovery(row.copy(busy = true, outputUnavailable = false))
                val output =
                    try {
                        subscriptionResultRecovery(
                            turnId,
                            modelCallId,
                            row.localResultAvailable &&
                                row.status != SubscriptionRecoveryStatus.SUCCEEDED_UNVERIFIED,
                        )
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        updateSubscriptionRecovery(row.copy(busy = false))
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                updateSubscriptionRecovery(
                    row.copy(
                        output = output,
                        outputUnavailable = output == null,
                        localResultAvailable =
                            output != null,
                    ),
                )
            } finally {
                subscriptionRecoveryMutex.unlock()
            }
        }
    }

    private fun updateSubscriptionRecovery(row: SubscriptionRecoveryUi) {
        screenState.update { current ->
            current.copy(
                subscriptionRecoveries =
                    current.subscriptionRecoveries.map {
                        if (it.modelCallId == row.modelCallId && it.turnId == row.turnId) {
                            row.copy(
                                output = row.output ?: it.output,
                                localResultAvailable = row.localResultAvailable || it.localResultAvailable,
                                outputUnavailable = row.outputUnavailable && it.output == null,
                            )
                        } else {
                            it
                        }
                    },
            )
        }
    }

    fun inspectInterruptedProot(
        turnId: String,
        callId: String,
        stop: Boolean,
    ) {
        workScope.launch {
            if (!proot.available) return@launch
            val row =
                screenState.value.toolTimeline.singleOrNull { it.turnId == turnId && it.callId == callId }
                    ?: return@launch
            if (!row.prootRecoveryAvailable || row.prootRecoveryBusy) return@launch
            updateProotRecovery(screenState, turnId, callId, true, row.prootRecoveryReport)
            val report =
                try {
                    proot.inspect(turnId, callId, stop)
                } catch (cancelled: CancellationException) {
                    updateProotRecovery(screenState, turnId, callId, false, row.prootRecoveryReport)
                    throw cancelled
                } catch (_: Exception) {
                    ProotRecoveryReport.Unknown
                }
            updateProotRecovery(screenState, turnId, callId, false, report)
        }
    }

    fun recoverInterruptedProot(
        turnId: String,
        callId: String,
    ) = recoverProotResult(turnId, callId, false)

    fun retryProotAcknowledgement(
        turnId: String,
        callId: String,
    ) = recoverProotResult(turnId, callId, true)

    private fun recoverProotResult(
        turnId: String,
        callId: String,
        retryAcknowledgement: Boolean,
    ) {
        workScope.launch {
            if (!proot.available) return@launch
            val row =
                screenState.value.toolTimeline.singleOrNull { it.turnId == turnId && it.callId == callId }
                    ?: return@launch
            if (!row.prootRecoveryAvailable || row.prootRecoveryBusy) return@launch
            updateProotRecovery(screenState, turnId, callId, true, row.prootRecoveryReport)
            val output =
                try {
                    if (retryAcknowledgement) {
                        collectProot(turnId, callId, false)
                    } else {
                        collectProot(turnId, callId, true)
                            ?: collectProot(turnId, callId, false)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    updateProotRecovery(screenState, turnId, callId, false, row.prootRecoveryReport)
                    throw cancelled
                } catch (_: Exception) {
                    row.prootRecoveredOutput?.copy(acknowledged = false)
                }
            screenState.update { current ->
                current.copy(
                    toolTimeline =
                        current.toolTimeline.map {
                            if (it.callId == callId && it.turnId == turnId) {
                                it.copy(
                                    prootRecoveryBusy = false,
                                    prootRecoveredOutput = output,
                                    prootResultUnavailable = output == null,
                                )
                            } else {
                                it
                            }
                        },
                )
            }
        }
    }

    private fun collectProot(
        turnId: String,
        callId: String,
        localOnly: Boolean,
    ) = synchronized(prootCollectionLock) {
        proot.collect(turnId, callId, localOnly)
    }
}

private fun updateProotRecovery(
    screenState: MutableStateFlow<ChatScreenState>,
    turnId: String,
    callId: String,
    busy: Boolean,
    report: ProotRecoveryReport?,
) {
    screenState.update { current ->
        current.copy(
            toolTimeline =
                current.toolTimeline.map {
                    if (it.turnId == turnId && it.callId == callId) {
                        it.copy(prootRecoveryBusy = busy, prootRecoveryReport = report)
                    } else {
                        it
                    }
                },
        )
    }
}
