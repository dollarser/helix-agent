package com.hilex.app.chat

import com.hilex.app.proot.BackgroundJobAction
import com.hilex.app.proot.BackgroundJobActions
import com.hilex.app.proot.BackgroundJobUi
import com.hilex.app.proot.ProotToolModule
import com.hilex.core.model.Clock
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.application.DashboardRefreshPort
import com.hilex.feature.conversation.presentation.GoalSummaryUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One owner for dashboard read models. Reads do not admit, resume or settle executions. */
class TaskDashboardProjection internal constructor(
    private val storage: HelixStorage,
    private val scope: CoroutineScope,
    private val turnGate: Any,
    private val clock: Clock,
    private val hasHandoff: () -> Boolean,
) : DashboardRefreshPort {
    private val taskRows = MutableStateFlow<List<BackgroundTaskUi>>(emptyList())
    val tasks = taskRows.asStateFlow()
    private val jobRows = MutableStateFlow<List<BackgroundJobUi>>(emptyList())
    val jobs = jobRows.asStateFlow()
    private val transport = MutableStateFlow<TurnState?>(null)
    override val foregroundTransport = transport.asStateFlow()
    private val goalRows = MutableStateFlow<List<GoalSummaryUi>>(emptyList())
    val goals = goalRows.asStateFlow()
    private val planRows = MutableStateFlow<List<PlanRowUi>>(emptyList())
    internal val plans = planRows.asStateFlow()
    private val artifactRows = MutableStateFlow<List<ArtifactRowUi>>(emptyList())
    internal val artifacts = artifactRows.asStateFlow()
    internal val jobActions =
        BackgroundJobActions(scope, ProotToolModule::performBackgroundJobAction) {
            refreshBackground()
            refreshTasks()
        }

    override fun refreshBackground() =
        synchronized(turnGate) {
            val rows = BackgroundTaskQuery(storage).read()
            taskRows.value = rows
            jobRows.value = ProotToolModule.backgroundJobs(storage)
            transport.value = rows
                .firstOrNull { it.usesDataSync }
                ?.state ?: if (hasHandoff()) TurnState.BUILDING_CONTEXT else null
        }

    override suspend fun refreshTasks() =
        withContext(Dispatchers.IO) {
            goalRows.value = GoalSummaryQuery(storage).forAll()
            planRows.value = PlanRowQuery(storage).read()
            artifactRows.value = ArtifactQuery(storage).recent(50)
        }

    val jobActionState get() = jobActions.state

    fun performBackgroundJobAction(
        job: BackgroundJobUi,
        action: BackgroundJobAction,
    ) = jobActions.submit(job, action)

    /** Persist the explicit acknowledgement before refreshing the task feed. */
    fun collectResult(turnId: String) =
        scope.launch {
            storage.turns.collectResult(turnId, clock.now().toEpochMilli())
            refreshBackground()
        }

    /** Pin the affected identities before dispatching the system callback off the Android main thread. */
    internal fun stopOrdinaryDataSyncTurns(stop: (String) -> Unit) {
        val affected =
            tasks.value
                .filter { it.goalId == null && it.usesDataSync }
                .map { it.id }
                .toSet()
        if (affected.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            BackgroundTaskQuery(storage)
                .read(affected)
                .filter { it.goalId == null && it.usesDataSync }
                .forEach { stop(it.id) }
        }
    }

    fun runningTurnIdsForSession(sessionId: String): List<String> =
        BackgroundTaskQuery(storage)
            .read()
            .filter { it.sessionId == sessionId && it.running }
            .map { it.id }

    fun refreshBackgroundNow() = scope.launch { refreshBackground() }

    fun refreshTasksNow() = scope.launch { refreshTasks() }

    override fun onTurnChanged(
        turnId: String,
        state: TurnState,
    ) {
        if (taskRows.value.none { it.id == turnId && it.state == state }) {
            refreshBackground()
            refreshTasksNow()
        }
    }
}
