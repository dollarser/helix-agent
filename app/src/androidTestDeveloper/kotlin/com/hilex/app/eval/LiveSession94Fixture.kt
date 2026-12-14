package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.provider.ProviderSetup
import com.hilex.app.tool.DevicePageTool
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.feature.conversation.presentation.SessionAccessSelection
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.util.UUID

internal fun liveSession94(
    mode: AgentMode = AgentMode.ACT,
    exercise: suspend LiveSession94Fixture.() -> Unit,
): Unit =
    runBlocking {
        val enabled = InstrumentationRegistry.getArguments().getString("helix.liveSession94")
        assumeTrue(enabled != null)
        require(enabled == "true")
        requireLiveEvaluation()
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val chat = app.awaitAppContainer().chatService
        withTimeout(60_000) { app.runtimeRecoveryReady.await() }
        check(
            chat.screen.value.let { it.openSessionId == null && it.pendingAttachments.isEmpty() && !it.preparingDraft },
        ) {
            "Fixture requires an idle, empty composer"
        }
        check(DevicePageTool.pending.value == null) { "Fixture requires no pending navigation" }
        val fixture = LiveSession94Fixture(app, withTimeout(90_000) { builtInEvaluationProvider() })
        try {
            withTimeout(360_000) {
                fixture.delivery.observe()
                fixture.start(mode)
                fixture.exercise()
            }
        } finally {
            try {
                fixture.cleanup()
            } finally {
                fixture.delivery.restore()
            }
        }
    }

internal class LiveSession94Fixture(
    app: HelixApplication,
    private val provider: String,
) {
    val c = app.appContainer
    val delivery = Live94Delivery(c)
    val db = c.storage
    val chat = c.chatService
    val tag = "S94-${UUID.randomUUID().toString().take(8)}"
    private val owned = linkedSetOf<String>()
    val source get() = owned.first()

    suspend fun start(mode: AgentMode) {
        val id = create(tag)
        chat.openTestSessionControl(id, mode)
    }

    private suspend fun create(title: String): String {
        val id = chat.createSession(title, provider, BuiltInModel.MODEL_ID)
        owned.add(id)
        evidence94("session=$id")
        c.sessionPermissionEdit.saveSessionConfig(
            id,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        check(db.sessionPermissionConfigs.forSession(id)?.mode == SessionPermissionMode.FULL_ACCESS)
        return id
    }

    suspend fun target(delegate: Boolean = false): String {
        val id = create("Archive-$tag")
        c.sessionAccessService.save(source, SessionAccessSelection(id, true, !delegate, delegate))
        return id
    }

    suspend fun send(
        text: String,
        session: String = source,
    ): String {
        check(session in owned)
        val row = db.sessions.resolve(session)
        check(row.providerId == provider && row.modelId == BuiltInModel.MODEL_ID)
        check(db.sessionPermissionConfigs.forSession(session)?.mode == SessionPermissionMode.FULL_ACCESS)
        val before =
            db.turns
                .listBySession(session)
                .map { it.id }
                .toSet()
        chat.sendFixedEvalInput(session, text)
        return db.turns
            .listBySession(session)
            .first { it.id !in before }
            .id
    }

    suspend fun request(text: String) = completed(send(text))

    suspend fun completed(turn: String): String {
        check(db.turns.resolve(turn).sessionId in owned)
        while (!TurnState.valueOf(db.turns.resolve(turn).state).isTerminal) delay(150)
        val row = db.turns.resolve(turn)
        check(row.state == "COMPLETED") { "Turn ${row.state} error=${row.errorCode}" }
        check(db.modelCalls.listByTurn(turn).isNotEmpty())
        if (row.sessionId == source) {
            while (chat.screen.value.let { it.openSessionId == source && it.isSending }) delay(100)
        }
        return turn
    }

    fun answer(turn: String): String =
        db.messages
            .listBySession(db.turns.resolve(turn).sessionId)
            .filter { it.turnId == turn && it.role == "ASSISTANT" && it.kind == "TEXT" }
            .mapNotNull(db.messages::readContent)
            .joinToString("\n")

    fun results(
        turn: String,
        name: String,
    ): List<JSONObject> =
        db.toolCalls
            .listByTurn(turn)
            .filter { it.name == name }
            .mapNotNull(::verified)

    fun result(
        turn: String,
        name: String,
    ): JSONObject = results(turn, name).lastOrNull() ?: error("No verified model call for $name")

    fun verified(call: ToolCallEntity): JSONObject? {
        val row =
            db.toolResults.byToolCall(call.id)?.takeIf {
                call.state == "COMPLETED" && it.status == "SUCCEEDED" && it.verified &&
                    delivery.accepted("${call.turnId}/${call.id}")
            } ?: return null
        check(db.modelCalls.resolve(requireNotNull(call.modelCallId)).turnId == call.turnId)
        return JSONObject(requireNotNull(db.toolResults.readContent(row)))
    }

    private fun collectEffects(session: String) {
        for (turn in db.turns.listBySession(session)) {
            val calls = db.toolCalls.listByTurn(turn.id)
            val trace = (
                "LiveSession94 ${turn.state} " +
                    calls.joinToString { call ->
                        val row = db.toolResults.byToolCall(call.id)
                        "${call.name}/${call.state}/${row?.status}/verified=${row?.verified}/sent=${delivery.accepted(
                            "${turn.id}/${call.id}",
                        )}"
                    }
            )
            InstrumentationRegistry.getInstrumentation().sendStatus(
                2,
                android.os.Bundle().apply {
                    putString("live94", trace)
                },
            )
            calls.forEach { collectEffect(session, it) }
        }
    }

    private fun collectEffect(
        session: String,
        call: ToolCallEntity,
    ) {
        if (call.name != "session_create") return
        val key = (Json.parseToJsonElement(call.argsJson) as? JsonObject)?.get("requestKey") as? JsonPrimitive ?: return
        db.sessionCreation.receipt(session, key.content)?.let {
            if (owned.add(it.createdSessionId)) evidence94("session=${it.createdSessionId}")
        }
    }

    private suspend fun stopSession(id: String) {
        withTimeout(30_000) {
            val stopping = mutableSetOf<String>()
            while (true) {
                val active = db.turns.listBySession(id).filterNot { TurnState.valueOf(it.state).isTerminal }
                active.filter { stopping.add(it.id) }.forEach { chat.stopTurn(it.id) }
                if (active.isEmpty() && !chat.screen.value.let { it.openSessionId == id && it.isSending }) break
                delay(100)
            }
        }
    }

    suspend fun cleanup() {
        try {
            for (id in owned.toList()) {
                stopSession(id)
                collectEffects(id)
            }
        } finally {
            val pending = DevicePageTool.pending.value
            if ((pending?.providerSetup as? ProviderSetup.Custom)?.name == tag) {
                DevicePageTool.pending.compareAndSet(pending, null)
            }
            if (chat.screen.value.openSessionId in owned) chat.closeSession()
            chat.refreshSessions()
            withTimeout(10_000) {
                while (chat.screen.value.openSessionId in owned) delay(50)
            }
        }
    }
}
