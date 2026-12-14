package com.hilex.app.eval

import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import com.hilex.app.HelixApplication
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.AutomationSessionScope
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

class VisualInstallEvalService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (!debuggable || intent?.getBooleanExtra(ARG_ENABLED, false) != true) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        Thread({ runEvaluation(startId) }, "visual-install-eval").start()
        return START_NOT_STICKY
    }

    private fun runEvaluation(startId: Int) {
        val evidenceFile = File(filesDir, EVIDENCE_FILE)
        runCatching {
            runBlocking {
                val app = application as HelixApplication
                val container = app.appContainer
                val provider = BuiltInModel.PROVIDER_ID
                check(!isInstalled()) { "fixture requires WeChat to be uninstalled" }
                app.account.restore()
                check(app.account.signedIn.value)
                val catalog = container.providerService.refreshModelCatalog(provider)
                check(catalog is com.hilex.provider.api.ModelCatalogResult.Listed && MODEL in catalog.models)
                val capability = container.providerService.runCapabilityTest(provider, MODEL)
                check(capability is ProbeOutcome.Ok && capability.capabilities.vision) {
                    "vision capability was not proved: $capability"
                }
                evaluateSession(app, provider, evidenceFile)
            }
        }.onFailure { failure ->
            evidenceFile.writeText(
                buildJsonObject {
                    put("status", "FAIL")
                    put("error", failure.javaClass.simpleName + ": " + failure.message.orEmpty())
                    put("installed", isInstalled())
                }.toString(),
            )
        }
        stopSelf(startId)
    }

    private suspend fun evaluateSession(
        app: HelixApplication,
        provider: String,
        evidenceFile: File,
    ) {
        val container = app.appContainer
        val previousSession = container.chatService.screen.value.openSessionId
        val session = container.chatService.createSession("Visual install eval", provider, MODEL)
        val permissions = container.storage.sessionPermissionConfigs
        val original = requireNotNull(permissions.forSession(session))
        MobileUseEvaluationSelection(app).use { selection ->
            try {
                container.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                selection.useMainDisplay()
                selection.select(session, emptySet(), wholePhone = true)
                container.chatService.openSession(session)
                container.chatService.setMode(AgentMode.ACT)
                waitUntil(10_000) {
                    val scope =
                        com.hilex.app.automation.AutomationModule
                            .scopeFor("mobile_screen", session)
                    container.chatService.screen.value.openSessionId == session &&
                        (scope as? AutomationSessionScope)?.allApplications == true
                }
                check(permissions.forSession(session)?.mode == SessionPermissionMode.FULL_ACCESS)
                submitAndAwait(app, session)
                writeEvidence(app, session, evidenceFile)
            } finally {
                try {
                    restoreChat(app, session, previousSession)
                } finally {
                    container.sessionPermissionEdit.saveSessionConfig(
                        session,
                        original,
                        System.currentTimeMillis(),
                    )
                }
            }
        }
    }

    private suspend fun restoreChat(
        app: HelixApplication,
        session: String,
        previousSession: String?,
    ) {
        val container = app.appContainer
        if (container.chatService.screen.value.openSessionId == session) {
            container.chatService.stop()
            if (previousSession == null) {
                container.chatService.closeSession()
            } else {
                container.chatService.openSession(previousSession)
            }
        }
    }

    private suspend fun submitAndAwait(
        app: HelixApplication,
        session: String,
    ) {
        val chat = app.appContainer.chatService
        val receipt =
            chat
                .sendSubmission(
                    ChatSubmission(
                        session,
                        0,
                        "visual-install-eval-${System.nanoTime()}",
                        "The current foreground screen is the Android installer for WeChat. " +
                            "Visually inspect the installer, install WeChat, and report the observed outcome.",
                    ),
                ).await()
        check(receipt.outcome is ChatSubmissionOutcome.Accepted || receipt.outcome is ChatSubmissionOutcome.Enqueued) {
            "visual install submission rejected: ${receipt.outcome}"
        }
        waitUntil(120_000) {
            app.appContainer.storage.turns
                .listBySession(session)
                .lastOrNull()
                ?.let { TurnState.valueOf(it.state).isTerminal } == true
        }
    }

    private fun writeEvidence(
        app: HelixApplication,
        session: String,
        evidenceFile: File,
    ) {
        val storage = app.appContainer.storage
        val turn = requireNotNull(storage.turns.listBySession(session).lastOrNull())
        val calls = storage.toolCalls.listByTurn(turn.id)

        fun verifiedOutput(call: ToolCallEntity): JsonObject? =
            storage.toolResults
                .byToolCall(call.id)
                ?.takeIf { it.verified && it.status == "SUCCEEDED" }
                ?.let { storage.toolResults.readContent(it) }
                ?.let { Json.parseToJsonElement(it) as? JsonObject }

        val firstImage =
            calls.firstOrNull { call ->
                call.name in IMAGE_TOOLS &&
                    verifiedOutput(call)?.get("pixelsAttached") == JsonPrimitive(true)
            }
        val dispatched =
            calls.filter { call ->
                if (call.name !in PRESS_TOOLS) return@filter false
                val receipt = verifiedOutput(call) ?: return@filter false
                receipt["dispatch"] == JsonPrimitive("sent") && receipt["effect"] == JsonPrimitive("unverified")
            }
        val completed = turn.state == TurnState.COMPLETED.name
        val installed = observeInstallation(completed)
        evidenceFile.writeText(
            buildJsonObject {
                put("status", if (completed && firstImage != null && installed) "DIAGNOSTIC_ONLY" else "FAIL")
                put("vision", true)
                put("installed", installed)
                put("turnState", turn.state)
                put("calls", JsonArray(calls.map { JsonPrimitive(it.name) }))
                put("gestureCount", dispatched.count { it.name == "mobile_gesture" })
                put("pressDispatchCount", dispatched.count { it.name != "mobile_gesture" })
                put(
                    "pressDispatchedAfterImage",
                    firstImage != null && dispatched.any { it.ordinal > firstImage.ordinal },
                )
                put("pixelsAttached", firstImage != null)
            }.toString(),
        )
    }

    private fun observeInstallation(completed: Boolean): Boolean {
        if (completed) {
            val deadline = SystemClock.elapsedRealtime() + 60_000
            while (!isInstalled() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        }
        return isInstalled()
    }

    private fun isInstalled(): Boolean =
        try {
            packageManager.getPackageInfo(WECHAT_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    private fun waitUntil(
        timeoutMillis: Long,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!condition() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        check(condition()) { "condition was not met within ${timeoutMillis}ms" }
    }

    private companion object {
        val IMAGE_TOOLS = setOf("mobile_screen", "mobile_capture_series")
        val PRESS_TOOLS = setOf("mobile_gesture", "mobile_click", "mobile_long_press")
        const val EVIDENCE_FILE = "visual-install-eval.json"
        const val ARG_ENABLED = "helixPackageInstallerVisualFallback"
        const val MODEL = BuiltInModel.MODEL_ID
        const val WECHAT_PACKAGE = "com.tencent.mm"
    }
}
