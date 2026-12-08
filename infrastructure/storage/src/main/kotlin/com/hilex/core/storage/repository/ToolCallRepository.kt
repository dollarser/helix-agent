package com.hilex.core.storage.repository

import com.hilex.core.model.ToolCallState
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.dao.ToolCallDao
import com.hilex.core.storage.dao.WindowToolCall
import com.hilex.core.storage.entity.ToolCallEntity

data class ToolCallOrigin(
    val modelCallId: String,
    val callIndex: Int,
) {
    init {
        require(modelCallId.isNotBlank() && callIndex >= 0)
    }
}

class ToolCallRepository(
    private val dao: ToolCallDao,
    private val transaction: (() -> Unit) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val timeline = ToolCallTimeline(dao)

    fun commandHistoryPage(
        beforeTime: Long = Long.MAX_VALUE,
        beforeId: String = "\uffff",
        limit: Int = 50,
    ): List<ToolCallEntity> {
        require(limit in 1..100)
        return dao.commandHistoryPage(beforeTime, beforeId, limit)
    }

    /**
     * Registers a tool call. `argsJson` must already be canonical (doc 9.2); [argsHash] is
     * computed here so the hash and the stored body cannot drift.
     */
    @Suppress("LongParameterList") // Mirrors the durable tool_calls row; callers use named fields for new metadata.
    fun append(
        id: String,
        turnId: String,
        callId: String,
        name: String,
        version: String,
        argsJson: String,
        state: String,
        modelIntent: String? = null,
        origin: ToolCallOrigin? = null,
    ): ToolCallEntity {
        require(callId.isNotBlank()) { "callId must not be blank" }
        require(name.isNotBlank()) { "tool name must not be blank" }
        require(version.isNotBlank()) { "tool version must not be blank" }
        require(state.isNotBlank()) { "state must not be blank" }
        lateinit var entity: ToolCallEntity
        transaction {
            entity =
                ToolCallEntity(
                    id = id,
                    turnId = turnId,
                    callId = callId,
                    name = name,
                    version = version,
                    argsJson = argsJson,
                    argsHash = FileContentStore.sha256Hex(argsJson.toByteArray(Charsets.UTF_8)),
                    modelIntent = modelIntent,
                    state = state,
                    modelCallId = origin?.modelCallId,
                    callIndex = origin?.callIndex,
                    ordinal = dao.maxOrdinal(turnId) + 1,
                    createdAt = clock(),
                )
            dao.insert(entity)
        }
        return entity
    }

    fun resolve(id: String): ToolCallEntity {
        val entity = dao.byId(id)

        return entity ?: throw IllegalArgumentException("tool call not found: $id")
    }

    fun listByTurn(turnId: String): List<ToolCallEntity> = dao.listByTurn(turnId)

    fun recentByTurn(
        turnId: String,
        limit: Int,
    ): List<ToolCallEntity> {
        require(limit in 1..100)
        return dao.recentByTurn(turnId, limit).reversed()
    }

    fun unsettledUnderTerminalTurns(): List<ToolCallEntity> = dao.unsettledUnderTerminalTurns()

    fun detachedJobCandidates(recentLimit: Int = 100): List<ToolCallEntity> {
        require(recentLimit in 1..200)
        return dao.detachedJobCandidates(recentLimit)
    }

    @Suppress("LongParameterList") // Bind dispatcher facts to the exact local call.
    fun recordDispatch(
        sessionId: String,
        turnId: String,
        callId: String,
        name: String,
        version: String,
        started: Boolean,
        observation: String?,
        correctable: Boolean,
    ) = dao.recordDispatch(sessionId, turnId, callId, name, version, started, observation, correctable)

    fun byTurnAndCallId(
        turnId: String,
        callId: String,
    ): ToolCallEntity? = dao.byTurnAndCallId(turnId, callId)

    /**
     * Updates a tool call to [state]. The [ToolCallState] is validated before it hits the column
     * (HXA-015 recovery parks in-flight calls in [ToolCallState.INTERRUPTED]; a parked state must
     * never silently degrade to an arbitrary string).
     */
    fun updateState(
        call: ToolCallEntity,
        state: ToolCallState,
    ) {
        dao.updateState(call.id, state.name)
    }
}

class ToolCallTimeline internal constructor(
    private val dao: ToolCallDao,
) {
    fun inMessageWindow(
        sessionId: String,
        fromSequence: Long,
        throughSequence: Long,
    ): List<WindowToolCall> = dao.inMessageWindow(sessionId, fromSequence, throughSequence)

    fun messagePosition(
        turnId: String,
        callId: String,
    ) = dao.messagePosition(turnId, callId)
}
