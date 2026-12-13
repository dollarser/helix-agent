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
import com.hilex.core.policy.SessionPermissionConfig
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
                val selection = MobileUseEvaluationSelection(app)
                val provider = BuiltInModel.PROVIDER_ID
                var session: String? = null
                try {
                    check(!isInstalled()) { "fixture requires WeChat to be uninstalled" }
                    app.account.restore()
                    check(app.account.signedIn.value)
                    val catalog = container.providerService.refreshModelCatalog(provider)
                    check(catalog is com.hilex.provider.api.ModelCatalogResult.Listed && MODEL in catalog.models)
                    val capability = container.providerService.runCapabilityTest(provider, MODEL)
                    check(capability is ProbeOutcome.Ok && capability.capabilities.vision) {
                        "vision capability was not proved: $capability"
                    }

                    session = container.chatService.createSession("Visual install eval", provider, MODEL)
                    container.sessionPermissionEdit.saveSessionConfig(
                        session,
                        SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                        System.currentTimeMillis(),
                    )
                    selection.select(session, emptySet(), wholePhone = true)
                    container.chatService.openSession(session)
                    container.chatService.setMode(AgentMode.ACT)
                    waitUntil(10_000) {
                        com.hilex.app.automation.AutomationModule
                            .scopeFor("mobile_screen", session) != null
                    }
                    submitAndAwait(app, session)
                    writeEvidence(app, session, evidenceFile)
                } finally {
                    container.chatService.stop()
                    container.chatService.closeSession()
                    selection.close()
                }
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
                            "Use mobile_screen with view=image to inspect the current frame visually. " +
                            "Click the visible Install button using ui_gesture on that SAME frame. " +
                            "Do not use mobile_find, ui_wait, mobile_click, or mobile_long_press. " +
                            "After the gesture, observe the result and finish only after installation completes.",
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
        waitUntil(60_000) { isInstalled() }
    }

    private fun writeEvidence(
        app: HelixApplication,
        session: String,
        evidenceFile: File,
    ) {
        val storage = app.appContainer.storage
        val turn = requireNotNull(storage.turns.listBySession(session).lastOrNull())
        val calls = storage.toolCalls.listByTurn(turn.id)

        fun screenView(args: String) = (Json.parseToJsonElement(args) as? JsonObject)?.get("view")
        val visualViews = setOf(JsonPrimitive("image"), JsonPrimitive("summary"))
        val semanticCalls =
            calls.count { call ->
                call.name in SEMANTIC_TOOLS || (
                    call.name == "mobile_screen" &&
                        screenView(call.argsJson) !in visualViews
                )
            }
        val screenshots =
            calls
                .filter { it.name == "mobile_screen" && screenView(it.argsJson) == JsonPrimitive("image") }
                .mapNotNull { call ->
                    storage.toolResults.byToolCall(call.id)?.let(storage.toolResults::readContent)
                }
        check(turn.state == TurnState.COMPLETED.name) { "turn did not complete: ${turn.state}" }
        check(calls.any { it.name == "ui_gesture" }) { "ui_gesture was not used" }
        check(semanticCalls == 0) { "semantic tools participated: $calls" }
        check(screenshots.any { it.contains("\"pixelsAttached\":true") }) { "screenshot pixels were not delivered" }
        evidenceFile.writeText(
            buildJsonObject {
                put("status", "DIAGNOSTIC_ONLY")
                put("vision", true)
                put("installed", isInstalled())
                put("turnState", turn.state)
                put("calls", JsonArray(calls.map { JsonPrimitive(it.name) }))
                put("gestureCount", calls.count { it.name == "ui_gesture" })
                put("semanticActionCount", semanticCalls)
                put("pixelsAttached", true)
            }.toString(),
        )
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
        const val EVIDENCE_FILE = "visual-install-eval.json"
        const val ARG_ENABLED = "helixPackageInstallerVisualFallback"
        const val MODEL = BuiltInModel.MODEL_ID
        const val WECHAT_PACKAGE = "com.tencent.mm"
        val SEMANTIC_TOOLS = setOf("mobile_find", "ui_wait", "mobile_click", "mobile_long_press")
    }
}
