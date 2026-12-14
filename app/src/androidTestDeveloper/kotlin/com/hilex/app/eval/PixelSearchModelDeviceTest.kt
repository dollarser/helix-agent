package com.hilex.app.eval

import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.ResultReceiver
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.internal.PrefsLineStore
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class PixelSearchModelDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val submissions = CopyOnWriteArrayList<String>()

    @Test fun searchPaintedProductCode() =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            org.junit.Assume.assumeTrue(args.getString("helixRealModel") == "true" && args.containsKey("searchLayout"))
            val layout = requireNotNull(args.getString("searchLayout"))
            require(layout in setOf("button", "ime"))
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty(),
            )
            val provider = builtInEvaluationProvider()
            check(provider == BuiltInModel.PROVIDER_ID)
            val previous = c.chatService.screen.value.openSessionId
            val session = c.chatService.createSession("Synthetic pixel search", provider, BuiltInModel.SOL_MODEL_ID)
            try {
                OwnedAccessibilityBackend(app).use { backend ->
                    backend.connectForMobileTools()
                    exercise(layout, session)
                }
            } finally {
                if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
            }
            Unit
        }

    private suspend fun exercise(
        layout: String,
        session: String,
    ) {
        val lines = PrefsLineStore(app, "helix-mobile-use", synchronous = true)
        val scope = lines.lines(MobileUseGrantStore.CONFIG_KEY)
        val route = lines.lines(MobileUseGrantStore.EXECUTION_KEY)
        val plugin = c.pluginService.list().single { it.native?.pluginId == "mobile-use" }
        val selected = plugin.id in c.pluginService.catalog.selected(session)
        val nonce = "search-${UUID.randomUUID()}"
        val wire = OwnedVisualRequestProbe(c, session, nonce)
        try {
            val store = MobileUseGrantStore(lines::lines, lines::setLines, { null })
            store.configureGlobal(emptySet(), wholePhone = true, shareScreens = true)
            store.configureExecution(background = false, allowMoveFromMain = false)
            c.pluginService.setEnabled(plugin.id, true)
            c.pluginService.catalog.select(session, plugin.id, true)
            c.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            c.chatService.openTestSessionControl(session, AgentMode.ACT)
            launch(layout, wire)
            requireWholePhoneForMobileModel(session)
            search(session, nonce, wire)
        } finally {
            wire.close()
            try {
                stopAndJoinOwnedVisualCase(c, session, wire.driverJobs())
            } finally {
                wire.restore()
                lines.setLines(MobileUseGrantStore.CONFIG_KEY, scope)
                lines.setLines(MobileUseGrantStore.EXECUTION_KEY, route)
                c.pluginService.catalog.select(session, plugin.id, selected)
                c.pluginService.setEnabled(plugin.id, plugin.enabled)
                check(
                    lines.lines(MobileUseGrantStore.CONFIG_KEY) == scope &&
                        lines.lines(MobileUseGrantStore.EXECUTION_KEY) == route,
                )
            }
        }
    }

    private fun launch(
        layout: String,
        wire: OwnedVisualRequestProbe,
    ) {
        val observer =
            object : ResultReceiver(null) {
                override fun onReceiveResult(
                    resultCode: Int,
                    data: Bundle,
                ) {
                    submissions.add(
                        "${data.getString("source")}:${data.getBoolean("matched")}:${wire.hasAcceptedImageRequest()}",
                    )
                }
            }
        val marker = "Catalog ${System.nanoTime()}"
        app.startActivity(
            Intent()
                .setComponent(
                    ComponentName(instrumentation.context.packageName, SearchAndFilesActivity::class.java.name),
                ).putExtra("page", layout)
                .putExtra("launch", marker)
                .putExtra("searchObserver", observer)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        val ui = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        MobileInteractionFixture().await(marker) {
            ui.rootInActiveWindow?.findAccessibilityNodeInfosByText(marker)?.any { it.isVisibleToUser } == true
        }
        ui.waitForIdle(500, 5000)
    }

    private suspend fun search(
        session: String,
        nonce: String,
        wire: OwnedVisualRequestProbe,
    ) {
        val prompt =
            "In the open catalog, read the six-digit product code painted on the colored banner, " +
                "search for that code and tell me which item is found. Task ID: $nonce"
        val outcome =
            c.chatService
                .sendSubmission(ChatSubmission(session, 0, nonce, prompt))
                .await()
                .outcome
        check(outcome is ChatSubmissionOutcome.Accepted)
        var turn = c.storage.turns.resolve(outcome.turnId)
        while (!TurnState.valueOf(turn.state).isTerminal && turn.state != "NEEDS_REVIEW") {
            c.toolVisionConsent.pending.value
                .filter {
                    it.sessionId == session
                }.forEach { c.toolVisionConsent.respond(it.id, true) }
            delay(100)
            turn = c.storage.turns.resolve(outcome.turnId)
        }
        val tools =
            c.storage.toolCalls
                .listByTurn(turn.id)
                .map { "${it.name}:${it.state}" }
        val reportedItem =
            c.storage.messages
                .listBySession(session)
                .lastOrNull { it.role == "ASSISTANT" && it.kind == "TEXT" }
                ?.let { c.storage.messages.readContent(it) }
                ?.contains("Blue vase", ignoreCase = true) == true
        instrumentation.sendStatus(
            2,
            Bundle().apply {
                putString("searchFacts", "${turn.state} $tools submissions=$submissions reportedItem=$reportedItem")
                putString("searchWire", wire.evidence().toString())
            },
        )
        check(turn.state == "COMPLETED" && wire.hasAcceptedImageRequest())
        check(submissions.lastOrNull()?.endsWith(":true:true") == true)
        check(reportedItem) { "Final answer did not name the matching item" }
    }
}
