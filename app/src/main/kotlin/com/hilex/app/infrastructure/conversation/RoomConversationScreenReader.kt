package com.hilex.app.infrastructure.conversation

import com.hilex.app.agent.ChatContextProjection
import com.hilex.app.chat.SessionForkPlan
import com.hilex.app.chat.loadTurnRecoverySources
import com.hilex.app.provider.ProviderService
import com.hilex.app.todo.TaskLedgerProjection
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.application.ConversationScreenReader
import com.hilex.feature.conversation.application.ConversationScreenRequest
import com.hilex.feature.conversation.application.ConversationScreenSnapshot
import com.hilex.feature.conversation.application.ConversationSessionSnapshot
import com.hilex.feature.conversation.application.ConversationWorkspace
import com.hilex.feature.conversation.application.recovery.RecoveryObservationStore
import com.hilex.feature.conversation.presentation.SessionModelSelectionSnapshot

/** All durable display facts are copied out before the feature's StateFlow CAS can retry. */
internal class RoomConversationScreenReader(
    private val storage: HelixStorage,
    private val history: RoomConversationHistoryReader,
    private val providers: ProviderService,
    private val defaultRunControl: () -> RunControlConfig,
    private val workspace: ConversationWorkspace,
    private val recovery: RecoveryObservationStore,
) : ConversationScreenReader {
    override fun read(request: ConversationScreenRequest): ConversationScreenSnapshot {
        lateinit var snapshot: ConversationScreenSnapshot
        storage.withTransaction {
            val historySnapshot = history.readWithinSnapshot(request.history)
            val session = historySnapshot.sessionId?.let(storage.sessions::find)
            if (session == null) {
                snapshot = ConversationScreenSnapshot(request, historySnapshot, null)
                return@withTransaction
            }
            val lastTurn = storage.turns.latestVisible(session.id)
            val retryTarget = history.retryTargetWithinSnapshot(session.id)
            val turnIds = historySnapshot.turnStates.keys + listOfNotNull(lastTurn?.id)
            val turns = storage.turns.byIds(turnIds.toList()).map(history::turnWithinSnapshot)
            val control = storage.sessionRunControls.forSession(session.id)
            snapshot =
                ConversationScreenSnapshot(
                    request = request,
                    history = historySnapshot,
                    session =
                        ConversationSessionSnapshot(
                            id = session.id,
                            title = session.title,
                            directoryRef = session.directoryRef,
                            projectId = storage.projects.forSession(session.id)?.id,
                            isNewConversation = storage.projects.hasNoConversationHistory(session.id),
                            workspaceRecovered = workspace.hasNotice(session.id),
                            selectedModel = history.selectedModel(session.providerId, session.modelId),
                            modelBindingIssue = providers.bindings.project(session.providerId, session.modelId),
                            modelSelection =
                                SessionModelSelectionSnapshot(
                                    session.providerId,
                                    session.modelId,
                                    control?.reasoning ?: defaultRunControl().reasoning,
                                ),
                            contextUsage = ChatContextProjection.read(storage, session.id, providers),
                            taskLedger = TaskLedgerProjection.forSession(storage, session.id),
                            hasGoals = storage.goalControls.bySession(session.id).isNotEmpty(),
                            isFork =
                                storage.messages.latestOfKind(
                                    session.id,
                                    SessionForkPlan.KIND,
                                    includeSuperseded = true,
                                ) !=
                                    null,
                        ),
                    activeTurn = lastTurn?.let { last -> turns.single { it.id == last.id } },
                    turns = turns,
                    retryTargetTurnId = retryTarget,
                    subscriptionRecoveries = recovery.interruptedSubscriptions(session.id),
                    recoverySources = loadTurnRecoverySources(storage, session.id, includeTurnId = retryTarget),
                )
        }
        // Deliberately no catch: a failed read cannot become a missing-session/navigation fact.
        return snapshot
    }
}
