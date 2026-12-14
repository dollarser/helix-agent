package com.hilex.app.eval

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.selectBrowserForTest
import com.hilex.app.sendTestMessage
import com.hilex.core.model.AgentMode
import com.hilex.core.model.AttachmentPurpose
import com.hilex.core.model.TurnState
import com.hilex.core.workspace.FileScopePath
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Opt-in synthetic pixels through the actual model, Dispatcher and persisted image feedback. */
class RealToolVisionDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private var ownedSession: String? = null
    private var tabId: String? = null
    private val browserCase get() = InstrumentationRegistry.getArguments().getString("visionBrowser") == "true"

    @Test
    fun realModelReadsToolPixels() =
        runBlocking {
            assumeTrue(InstrumentationRegistry.getArguments().getString("realToolVision") == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val container = app.appContainer
            val service = container.providerService
            val provider = builtInEvaluationProvider()
            try {
                check(service.runConnectionTest(provider, BuiltInModel.MODEL_ID) is ProbeOutcome.Ok)
                val capability = service.runCapabilityTest(provider, BuiltInModel.MODEL_ID)
                check(capability is ProbeOutcome.Ok && capability.capabilities.vision)
                check(service.capabilitiesFor(provider, BuiltInModel.MODEL_ID)?.vision == true)
                exerciseSession(app, provider)
            } finally {
                ownedSession?.let { session ->
                    stopAndJoinOwnedVisualCase(container, session)
                    if (container.chatService.screen.value.openSessionId == session) {
                        container.chatService.closeSession()
                    }
                }
                tabId?.let { id -> activity.scenario.onActivity { container.browser.closeTab(id) } }
            }
        }

    private suspend fun exerciseSession(
        app: HelixApplication,
        provider: String,
    ) {
        val container = app.appContainer
        val session =
            container.chatService.createSession(
                "Synthetic vision acceptance",
                provider,
                BuiltInModel.MODEL_ID,
            )
        ownedSession = session
        container.sessionPermissionEdit.saveSessionConfig(
            session,
            com.hilex.core.policy.SessionPermissionConfig
                .of(com.hilex.core.model.SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        val binding = requireNotNull(container.storage.workspaces.binding(session))
        val relative =
            listOf(
                binding.relativePath,
                "input/sample.png",
            ).filter { it.isNotBlank() }.joinToString("/")
        val file =
            container.storage.workspaces
                .managedDirectory(binding.workspaceId)
                .resolve(relative)
                .toFile()
        createImage(file)
        val reference = FileScopePath(binding.workspaceId, relative).toModelReference()
        container.chatService.openSession(session)
        container.chatService.setMode(AgentMode.ACT)
        if (browserCase) container.selectBrowserForTest(session)
        if (browserCase) prepareBrowser(app)
        container.chatService.sendTestMessage(
            session,
            if (browserCase) {
                "Use browser_screenshot on tab $tabId, inspect the returned pixels, and reply only " +
                    "LEFT=<English color>;RIGHT=<English color>. Do not use DOM or infer colors from text."
            } else {
                "First call read with path \".\" to list this session Workspace. " +
                    "Then use view_image to inspect $reference. Identify the dominant color of each half. " +
                    "Reply only LEFT=<English color>;RIGHT=<English color>. Do not infer colors from the filename."
            },
        )
        awaitPixels(app, session)
        verifyResult(app, session)
        if (browserCase && InstrumentationRegistry.getArguments().getString("visionAction") == "true") {
            exerciseVisualAction(app, session)
        }
    }

    /** Runtime-only colors are absent from the URL, text, node tree and task prompt. */
    private suspend fun awaitPixels(
        app: HelixApplication,
        session: String,
    ) {
        val container = app.appContainer
        while (true) {
            container.toolVisionConsent.pending.value.filter { it.sessionId == session }.forEach {
                container.toolVisionConsent.respond(it.id, true)
            }
            val turn =
                container.storage.turns
                    .listBySession(session)
                    .lastOrNull()
            if (turn != null) {
                approveScreenshot(app, turn.id)
                check(turn.state != "NEEDS_REVIEW") { "Vision turn needs review" }
                if (TurnState.valueOf(turn.state).isTerminal) break
            }
            delay(100)
        }
    }

    private suspend fun exerciseVisualAction(
        app: HelixApplication,
        session: String,
    ) {
        val c = app.appContainer
        val id = requireNotNull(tabId)
        val side = InstrumentationRegistry.getArguments().getString("visionRedSide") ?: "random"
        require(side in setOf("left", "right", "random"))
        val leftRed = if (side == "random") Random.nextBoolean() else side == "left"
        val expected = if (leftRed) "A" else "B"
        val prepared = CompletableFuture<String>()
        activity.scenario.onActivity {
            val html =
                "<body style='margin:0;display:flex;height:100vh'><button id='a' style='width:50%;" +
                    "background:gray;font-size:48px' onclick=\"document.title='A:1'\">A</button>" +
                    "<button id='b' style='width:50%;background:gray;font-size:48px' " +
                    "onclick=\"document.title='B:1'\">B</button></body>"
            c.browser.navigate(id, "data:text/html," + android.net.Uri.encode(html))
        }
        awaitBrowser(app)
        activity.scenario.onActivity {
            c.browser.hostView(id)!!.evaluateJavascript(
                "document.title='Ready:0';document.getElementById('a').style.background=" +
                    "'${if (leftRed) "red" else "lime"}';document.getElementById('b').style.background=" +
                    "'${if (leftRed) "lime" else "red"}';document.title",
                prepared::complete,
            )
        }
        check(prepared.get(5, TimeUnit.SECONDS).contains("Ready:0"))
        delay(500)
        val before =
            c.storage.turns
                .listBySession(session)
                .map { it.id }
                .toSet()
        c.chatService.sendTestMessage(
            session,
            "On synthetic browser tab $id, first take browser_screenshot and inspect its actual pixels. " +
                "Click exactly once the RED button, not the green one. A/B text and DOM do not disclose colors. " +
                "Use a fresh browser_snapshot only to obtain the token for the visually chosen button. " +
                "After clicking take another screenshot of this tab, verify the result, and report the clicked letter.",
        )
        awaitVisualTurn(app, session, before)
        verifyVisualAction(app, session, before, expected)
    }

    private suspend fun awaitVisualTurn(
        app: HelixApplication,
        session: String,
        before: Set<String>,
    ) {
        val c = app.appContainer
        while (true) {
            c.toolVisionConsent.pending.value.filter { it.sessionId == session }.forEach {
                c.toolVisionConsent.respond(it.id, true)
            }
            val turns =
                c.storage.turns
                    .listBySession(session)
                    .filter { it.id !in before }
            check(turns.none { it.state == "NEEDS_REVIEW" }) { "Vision action needs review" }
            turns.forEach { approveScreenshot(app, it.id) }
            if (turns.isNotEmpty() && turns.all { TurnState.valueOf(it.state).isTerminal }) return
            delay(100)
        }
    }

    private fun verifyVisualAction(
        app: HelixApplication,
        session: String,
        before: Set<String>,
        expected: String,
    ) {
        val c = app.appContainer
        val turns =
            c.storage.turns
                .listBySession(session)
                .filter { it.id !in before }
        val calls = turns.flatMap { c.storage.toolCalls.listByTurn(it.id) }
        val messages =
            c.storage.messages
                .listBySession(session)
                .filter { it.turnId in turns.map { t -> t.id } }
        val observations =
            messages.flatMap { message ->
                c.storage.messageAttachments
                    .listByMessage(message.id)
                    .filter { AttachmentPurpose.isToolObservation(it.purpose) }
            }
        val images = observations.size
        val actual = CompletableFuture<String>()
        activity.scenario.onActivity {
            c.browser.hostView(requireNotNull(tabId))!!.evaluateJavascript("document.title", actual::complete)
        }
        val observed = actual.get(5, TimeUnit.SECONDS)
        turns.flatMap { c.storage.modelCalls.listByTurn(it.id) }.forEach {
            println("REAL_VISUAL_REQUEST call=${it.id} usage=${it.usage}")
        }
        val result =
            buildJsonObject {
                put("expected", "$expected:1")
                put("observed", observed)
                put("imageCount", images)
                put("imageSha256", JsonArray(observations.map { JsonPrimitive(it.boundSha256) }))
                put("turnStates", turns.joinToString { it.state })
                put("calls", calls.joinToString { "${it.name}:${it.state}" })
            }
        File(app.filesDir, "real-visual-action.json").writeText(result.toString())
        println("REAL_VISUAL_ACTION=$result")
        assertTrue(result.toString(), turns.isNotEmpty() && turns.all { it.state == "COMPLETED" })
        assertTrue(result.toString(), observed == "\"$expected:1\"" && images >= 2)
        assertTrue(result.toString(), calls.count { it.name == "browser_click" && it.state == "COMPLETED" } == 1)
        assertTrue(result.toString(), calls.count { it.name == "browser_screenshot" && it.state == "COMPLETED" } >= 2)
    }

    private suspend fun approveScreenshot(
        app: HelixApplication,
        turnId: String,
    ) {
        val container = app.appContainer
        container.storage.toolCalls.listByTurn(turnId).filter { it.state == "AWAITING_APPROVAL" }.forEach { call ->
            val approval = container.storage.approvals.byToolCall(call.callId)
            val args =
                kotlinx.serialization.json.Json
                    .parseToJsonElement(call.argsJson)
                    .jsonObject
            val visualAction = InstrumentationRegistry.getArguments().getString("visionAction") == "true"
            val permitted = call.name == "browser_screenshot" || (visualAction && call.name == "browser_click")
            if (approval != null && permitted &&
                args["tabId"]?.jsonPrimitive?.content == tabId
            ) {
                container.chatService.approveApproval(approval.id)
            }
        }
    }

    private fun verifyResult(
        app: HelixApplication,
        session: String,
    ) {
        val container = app.appContainer
        val turn =
            requireNotNull(
                container.storage.turns
                    .listBySession(session)
                    .lastOrNull(),
            )
        val calls = container.storage.toolCalls.listByTurn(turn.id)
        val messages =
            container.storage.messages
                .listBySession(session)
                .filter { it.turnId == turn.id }
        val answer =
            messages
                .filter { it.role == "ASSISTANT" && it.kind == "TEXT" }
                .mapNotNull { container.storage.messages.readContent(it) }
                .joinToString("\n")
        val imageCount =
            messages.sumOf { message ->
                container.storage.messageAttachments.listByMessage(message.id).count {
                    AttachmentPurpose.isToolObservation(it.purpose)
                }
            }
        val visualTool = if (browserCase) "browser_screenshot" else "view_image"
        val binding = requireNotNull(container.storage.workspaces.binding(session))
        val root = FileScopePath(binding.workspaceId, binding.relativePath).toModelReference()
        val passed =
            turn.state == "COMPLETED" && imageCount > 0 &&
                (browserCase || calls.any { container.directoryReadContains(it, root, "input") }) &&
                calls.any { it.name == visualTool && it.state == "COMPLETED" } &&
                answer.contains("LEFT=red", true) && answer.contains("RIGHT=green", true)
        val result =
            buildJsonObject {
                put("passed", passed)
                put("turnState", turn.state)
                put("answer", answer)
                put("imageCount", imageCount)
                put("toolCalls", calls.joinToString { "${it.name}:${it.state}" })
            }
        File(app.filesDir, "real-tool-vision.json").writeText(result.toString())
        assertTrue(result.toString(), passed)
    }

    private suspend fun prepareBrowser(app: HelixApplication) {
        val controller = app.appContainer.browser
        activity.scenario.onActivity { owner ->
            val id = controller.newTab()
            tabId = id
            val html =
                "<html><body style='margin:0;" +
                    "background:linear-gradient(to right,red 50%,lime 50%)'></body></html>"
            controller.navigate(id, "data:text/html," + android.net.Uri.encode(html))
            owner.addContentView(requireNotNull(controller.hostView(id)), android.view.ViewGroup.LayoutParams(640, 320))
        }
        awaitBrowser(app)
    }

    private suspend fun awaitBrowser(app: HelixApplication) {
        val controller = app.appContainer.browser
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val tab =
                controller.state.value.tabs
                    .first { it.id == tabId }
            if (!tab.isLoading && tab.navigationGeneration > 0) {
                delay(500)
                return
            }
            delay(100)
        }
        error("Synthetic browser page did not load")
    }

    private fun createImage(file: File) {
        file.parentFile!!.mkdirs()
        val bitmap = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888)
        try {
            for (x in 0 until bitmap.width) {
                for (y in 0 until bitmap.height) bitmap.setPixel(x, y, if (x < 128) Color.RED else Color.GREEN)
            }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }
}
