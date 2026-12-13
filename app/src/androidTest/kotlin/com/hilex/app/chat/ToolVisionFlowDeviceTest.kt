package com.hilex.app.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.ToolArtifactRegistrationSink
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.infrastructure.agent.RoomTurnRoundStore
import com.hilex.app.internal.InMemoryLineStore
import com.hilex.app.internal.LineStore
import com.hilex.app.provider.ArtifactVisionImageSource
import com.hilex.app.vision.BoundImageAccess
import com.hilex.app.vision.ToolImagePreparer
import com.hilex.app.vision.ToolVisionConsent
import com.hilex.core.agent.SettledCall
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.ArtifactRef
import com.hilex.core.model.AttachmentPurpose
import com.hilex.core.model.BoundToolResult
import com.hilex.core.model.Clock
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ImageBinding
import com.hilex.core.model.ImageReference
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderAuth
import com.hilex.core.model.ProviderConnection
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ProviderProvisioningKind
import com.hilex.core.model.ProviderTransport
import com.hilex.core.model.SecretAlias
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.repository.ProviderConfigSpec
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.resolveFileScopePath
import com.hilex.feature.browser.BrowserController
import com.hilex.feature.browser.BrowserToolBridgeImpl
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.openai.responses.ImagePayload
import com.hilex.provider.openai.responses.ImageResolver
import com.hilex.provider.openai.responses.ResponsesRequestEncoder
import com.hilex.tools.browser.BrowserTools
import com.hilex.tools.files.ViewImageTool
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** Offline pixel, storage and encoding integration; no model service is invoked. */
class ToolVisionFlowDeviceTest {
    @Test
    fun actualBrowserScreenshotPixelsFlowThroughHistoryAndConsent() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val c = app.appContainer
            // A clean test install must finish onboarding before MainActivity resumes its browser owner.
            app.finishStartupPermissions()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var tab: String
                scenario.onActivity { activity ->
                    val html =
                        "<meta name=viewport content='width=device-width,initial-scale=1'>" +
                            "<body style='margin:0;background:linear-gradient(to right," +
                            "red 0%,red 50%,lime 50%,lime 100%)'>Browser pixels</body>"
                    tab = c.browser.openTab("data:text/html," + android.net.Uri.encode(html)).tabId
                    activity.setContentView(
                        c.browser.hostView(tab)!!,
                        android.view.ViewGroup.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }
                try {
                    val deadline = android.os.SystemClock.elapsedRealtime() + 10000
                    var loaded = false
                    while (!loaded && android.os.SystemClock.elapsedRealtime() < deadline) {
                        scenario.onActivity { loaded = c.browser.tab(tab)?.isLoading == false }
                        if (!loaded) delay(50)
                    }
                    assertTrue("Synthetic browser page did not settle", loaded)
                    awaitBrowserDraw(c.browser, tab)
                    Fixture(browser = c.browser, tabId = tab).use { fixture ->
                        val result = fixture.prepare() as ToolExecutorResult.Completed
                        assertTrue("Screenshot must contain actual pixels", result.visualArtifact != null)
                        fixture.coordinator.settleBatchCall("call", false)
                        kotlinx.coroutines.runBlocking {
                            fixture.coordinator.openNextModelCall(
                                listOf(fixture.draft(result)),
                                "next",
                            )
                        }
                        assertUnapprovedPixelsBlocked(fixture)
                        val messages = authorizeProjection(fixture)
                        val pixels = fixture.source.load(messages.last().images.single(), fixture.config)
                        assertBrowserPixels(pixels.base64)
                        val body =
                            ResponsesRequestEncoder(
                                ImageResolver { image ->
                                    ImagePayload.Base64(fixture.source.load(image, fixture.config).base64)
                                },
                            ).encode(ModelRequest("vision", messages))
                        assertTrue(body.contains(pixels.base64))
                        assertTrue(body.contains("input_image"))
                    }
                } finally {
                    scenario.onActivity { c.browser.closeTab(tab) }
                }
            }
        }

    private suspend fun awaitBrowserDraw(
        browser: BrowserController,
        tab: String,
    ) {
        // Loading completion does not guarantee the next draw contains the current DOM.
        // https://developer.android.com/reference/android/webkit/WebView.VisualStateCallback
        val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            requireNotNull(browser.hostView(tab)).postVisualStateCallback(
                1,
                object : android.webkit.WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        ready.complete(Unit)
                    }
                },
            )
        }
        kotlinx.coroutines.withTimeout(10000) { ready.await() }
    }

    private fun assertBrowserPixels(base64: String) {
        val bytes = Base64.getDecoder().decode(base64)
        val evidence =
            File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "vision-evidence")
        check(evidence.isDirectory || evidence.mkdirs())
        File(evidence, "browser.png").writeBytes(bytes)
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertTrue(bitmap.width >= 64 && bitmap.height >= 64)
            val left = bitmap.getPixel(bitmap.width / 4, bitmap.height / 2)
            val right = bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height / 2)
            println("BROWSER_SCREENSHOT_PIXELS=${bitmap.width}x${bitmap.height} left=$left right=$right")
            assertTrue("Missing rendered red half", Color.red(left) > 200 && Color.green(left) < 40)
            assertTrue("Missing rendered green half", Color.green(right) > 200 && Color.red(right) < 40)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun pixelsFlowThroughHistoryAndConsent() =
        runBlocking {
            Fixture().use { fixture ->
                val result = fixture.prepare() as ToolExecutorResult.Completed
                fixture.coordinator.settleBatchCall("call", false)
                kotlinx.coroutines.runBlocking {
                    fixture.coordinator.openNextModelCall(
                        listOf(fixture.draft(result)),
                        "next",
                    )
                }
                assertUnapprovedPixelsBlocked(fixture)
                val messages = authorizeProjection(fixture)
                val pixels = fixture.source.load(messages.last().images.single(), fixture.config)
                assertPixelContent(pixels.base64)
                val body =
                    ResponsesRequestEncoder(
                        ImageResolver { image ->
                            ImagePayload.Base64(fixture.source.load(image, fixture.config).base64)
                        },
                    ).encode(ModelRequest("vision", messages))
                assertTrue(body.contains("input_image"))
                assertTrue(body.contains(pixels.base64))
                assertEquals(
                    1,
                    fixture.storage.messages
                        .listBySession("s")
                        .count { it.role == "USER" },
                )
            }
        }

    @Test
    fun localToolPixelsNeedNoNetworkConsentAndCannotBeReusedForNetwork(): Unit =
        runBlocking {
            Fixture(onDevice = true).use { fixture ->
                val result = fixture.prepare() as ToolExecutorResult.Completed
                fixture.coordinator.settleBatchCall("call", false)
                kotlinx.coroutines.runBlocking {
                    fixture.coordinator.openNextModelCall(
                        listOf(fixture.draft(result)),
                        "next",
                    )
                }
                val rows = fixture.history()
                val projected =
                    fixture.feedback.restore(
                        ToolVisualFeedback.Target("s", "turn", fixture.config, "vision"),
                        ChatHistoryBuilder.toModelMessages(rows),
                        rows,
                    ) { fixture.image(it.messageId) }
                val image = projected.last().images.single()
                assertEquals(null, image.binding!!.consentId)
                assertTrue(
                    fixture.consent.pending.value
                        .isEmpty(),
                )
                assertPixelContent(fixture.source.load(image, fixture.config).base64)
                val remote =
                    ProviderConfig(
                        "p",
                        "Remote",
                        ProviderProtocol.OPENAI_RESPONSES,
                        NormalizedEndpoint.parse("https://fixture.example/v1"),
                        "vision",
                        emptyMap(),
                        SecretAlias("fixture"),
                        "{}",
                    )
                assertThrows(IllegalArgumentException::class.java) { fixture.source.load(image, remote) }
            }
        }

    @Test fun originalScreenCaptureAllowsActiveTurnReadsAndRejectsMismatchedOrCancellingReads() =
        runBlocking {
            for (local in listOf(false, true)) {
                Fixture(onDevice = local, toolName = "mobile_screen").use { fixture ->
                    val capture = fixture.publishScreen()
                    val result =
                        ToolExecutorResult.Completed(
                            JsonObject(emptyMap()),
                            visualArtifact = requireNotNull(capture.visual),
                        )
                    fixture.coordinator.settleBatchCall("call", false)
                    fixture.coordinator.openNextModelCall(listOf(fixture.draft(result)), "next")
                    fixture.phoneScope = null
                    fixture.allowCaptureLookups = false
                    val rows = fixture.history()
                    val rowId = requireNotNull(rows.single { it.role == "TOOL" }.messageId)
                    val relation =
                        fixture.storage.messageAttachments
                            .listByMessage(rowId)
                            .single()
                    assertEquals(AttachmentPurpose.SCREEN_CAPTURE, relation.purpose)
                    val projected =
                        kotlinx.coroutines.withTimeout(2000) {
                            fixture.feedback.restore(
                                ToolVisualFeedback.Target("s", "turn", fixture.config, "vision"),
                                ChatHistoryBuilder.toModelMessages(rows),
                                rows,
                            ) { fixture.image(it.messageId) }
                        }
                    val image = projected.last().images.single()
                    val binding = requireNotNull(image.binding)
                    assertEquals(null, binding.consentId)
                    assertEquals(ToolVisionConsent.identity(image, fixture.config), binding.destinationIdentity)
                    assertTrue(
                        fixture.consent.pending.value
                            .isEmpty(),
                    )
                    assertPixelContent(fixture.source.load(image, fixture.config).base64)
                    val other = fixture.config.copy(id = "other-provider")
                    assertThrows(IllegalArgumentException::class.java) { fixture.source.load(image, other) }
                    val mismatches =
                        listOf(
                            binding.copy(turnId = "other"),
                            binding.copy(sessionId = "other"),
                            binding.copy(sha256 = "b".repeat(64)),
                        )
                    for (mismatch in mismatches) {
                        assertThrows(IllegalArgumentException::class.java) {
                            fixture.source.load(image.copy(binding = mismatch), fixture.config)
                        }
                    }
                    val turn = fixture.storage.turns.resolve("turn")
                    fixture.storage.turns.updateState(turn, TurnState.CANCELLING, turn.stepCount, null, null)
                    assertThrows(IllegalArgumentException::class.java) { fixture.source.load(image, fixture.config) }
                }
            }
        }

    @Test fun capturedBytesReopenedThroughViewImageReuseLiveGrantThroughFinalPixelRead() =
        runBlocking {
            for (local in listOf(false, true)) {
                Fixture(onDevice = local).use { fixture ->
                    // Synthetic native publisher input; no real screen or network account is used.
                    val captured = fixture.publishScreen()
                    assertTrue(captured.visual != null)
                    val result = fixture.prepare() as ToolExecutorResult.Completed
                    assertTrue(result.visualArtifact!!.artifactId != captured.visual!!.artifactId)
                    fixture.coordinator.settleBatchCall("call", false)
                    fixture.coordinator.openNextModelCall(listOf(fixture.draft(result)), "next")
                    val rows = fixture.history()
                    val projected =
                        kotlinx.coroutines.withTimeout(2000) {
                            fixture.feedback.restore(
                                ToolVisualFeedback.Target("s", "turn", fixture.config, "vision"),
                                ChatHistoryBuilder.toModelMessages(rows),
                                rows,
                            ) { fixture.image(it.messageId) }
                        }
                    assertTrue(
                        fixture.consent.pending.value
                            .isEmpty(),
                    )
                    val image = projected.last().images.single()
                    assertTrue(image.binding!!.consentId!!.startsWith("mobile-screen-consent-"))
                    assertPixelContent(fixture.source.load(image, fixture.config).base64)
                    fixture.phoneScope = null
                    assertThrows(IllegalArgumentException::class.java) { fixture.source.load(image, fixture.config) }
                }
            }
        }

    private fun assertUnapprovedPixelsBlocked(fixture: Fixture) {
        val row =
            fixture.storage.messages
                .listBySession("s")
                .single { it.role == "TOOL" }
        val binding =
            fixture.storage.messageAttachments
                .listByMessage(row.id)
                .single()
        assertEquals("TOOL_OBSERVATION", binding.purpose)
        assertFalse(
            fixture.storage.messages
                .readContent(row)!!
                .contains("base64"),
        )
        val unapproved =
            fixture.image(row.id).copy(
                binding = ImageBinding("s", row.id, binding.boundSha256, "turn", "vision"),
            )
        assertThrows(IllegalArgumentException::class.java) { fixture.source.load(unapproved, fixture.config) }
    }

    private suspend fun authorizeProjection(fixture: Fixture) =
        kotlinx.coroutines.coroutineScope {
            val rows = fixture.history()
            val pending =
                async(start = CoroutineStart.UNDISPATCHED) {
                    fixture.feedback.restore(
                        ToolVisualFeedback.Target("s", "turn", fixture.config, "vision"),
                        ChatHistoryBuilder.toModelMessages(rows),
                        rows,
                    ) { fixture.image(it.messageId) }
                }
            assertFalse(pending.isCompleted)
            assertTrue(fixture.consent.hasPending("s", "turn"))
            assertFalse(fixture.consent.hasPending("s", "other-turn"))
            assertFalse(fixture.consent.hasPending("other-session", "turn"))
            fixture.consent.respond(
                fixture.consent.pending.value
                    .single()
                    .id,
                true,
            )
            pending.await().also { assertFalse(fixture.consent.hasPending("s", "turn")) }
        }

    private fun assertPixelContent(base64: String) {
        val bytes = Base64.getDecoder().decode(base64)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        try {
            assertEquals(Color.RED, bitmap.getPixel(2, 8))
            assertEquals(Color.GREEN, bitmap.getPixel(13, 8))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun invalidBindingRollsBackHistory() {
        Fixture().use { fixture ->
            val result = fixture.prepare() as ToolExecutorResult.Completed
            val draft = fixture.draft(result)
            val invalid = draft.copy(visualArtifacts = listOf(result.visualArtifact!!.copy(sha256 = "b".repeat(64))))
            fixture.coordinator.settleBatchCall("call", false)
            val before = fixture.storage.messages.listBySession("s")
            assertThrows(IllegalStateException::class.java) {
                kotlinx.coroutines.runBlocking { fixture.coordinator.openNextModelCall(listOf(invalid), "next") }
            }
            assertEquals(before, fixture.storage.messages.listBySession("s"))
            assertThrows(IllegalArgumentException::class.java) { fixture.storage.modelCalls.resolve("next") }
        }
    }

    @Test
    fun invalidSourcesDoNotPublishImages() {
        Fixture().use { fixture ->
            fixture.input.writeText("not an image")
            assertTrue(fixture.prepare() is ToolExecutorResult.Failed)
            assertTrue(
                fixture.storage.artifacts
                    .listBySession("s")
                    .isEmpty(),
            )
            assertThrows(IllegalArgumentException::class.java) {
                fixture.preparer.prepare(fixture.call, "scope:ws:input/sample.png", "a".repeat(64))
            }
        }
    }

    private class Fixture(
        onDevice: Boolean = false,
        private val browser: BrowserController? = null,
        private val tabId: String? = null,
        private val toolName: String = if (browser == null) "view_image" else "browser_screenshot",
    ) : Closeable {
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val name = "vision-${UUID.randomUUID()}.db"
        private val root = File(context.cacheDir, name).apply { mkdirs() }
        val storage = HelixStorage.open(context, name, File(root, "content"))
        private val clock =
            object : Clock {
                override fun now(): Instant = Instant.ofEpochMilli(1000)
            }
        val config =
            if (onDevice) {
                ProviderConfig(
                    "p",
                    "Fixture",
                    ProviderConnection(
                        ProviderProvisioningKind.ON_DEVICE_ASSET,
                        ProviderTransport.OnDeviceLocal,
                        ProviderAuth.None,
                    ),
                    "vision",
                    emptyMap(),
                    "{}",
                )
            } else {
                ProviderConfig(
                    "p",
                    "Fixture",
                    ProviderProtocol.OPENAI_RESPONSES,
                    NormalizedEndpoint.parse("https://fixture.example/v1"),
                    "vision",
                    emptyMap(),
                    SecretAlias("fixture"),
                    "{}",
                )
            }
        private val roots =
            ScopeRootResolver { scope ->
                require(scope == "ws")
                File(root, "workspace").toPath()
            }
        private val workspace = WorkspaceArtifactStore(roots).apply { ensureLayout("ws") }
        val input = File(root, "workspace/input/sample.png")
        val coordinator: TurnRoundCoordinator
        var phoneScope: com.hilex.core.policy.AutomationSessionScope? =
            com.hilex.core.policy
                .AutomationSessionScope(emptySet(), emptySet(), 0, Instant.MAX, true, "fixture-grant")
        var allowCaptureLookups = true
        private val sources = InMemoryLineStore()
        private val screenSources =
            object : LineStore by sources {
                override fun lines(key: String): List<String> {
                    check(allowCaptureLookups) { "A bound screenshot must not query capture provenance" }
                    return sources.lines(key)
                }
            }
        val consent =
            ToolVisionConsent(
                storage.interactionReceipts,
                clock,
                com.hilex.app.vision
                    .MobileUseScreenConsent(clock, screenSources) {
                        check(allowCaptureLookups) { "A bound screenshot must not query the acquisition grant" }
                        phoneScope
                    },
            )
        val source =
            ArtifactVisionImageSource(storage.artifacts, workspace) { image, destination ->
                BoundImageAccess(storage, consent) { _, _ -> true }.verify(image, destination)
            }
        val feedback =
            ToolVisualFeedback(
                storage.messageAttachments::listByMessage,
                storage.artifacts::resolve,
                { _, _ -> true },
                { config },
                consent,
            )
        private val artifactSink =
            ToolArtifactRegistrationSink(storage, workspace::openRead) {
                resolveFileScopePath(it, roots).toFile()
            }
        val preparer =
            ToolImagePreparer(
                storage,
                workspace,
                artifactSink,
                "ws",
                File(root, "staging"),
                clock,
                { _, _ -> true },
                inheritScreenImage = consent.mobileScreens::inherit,
            )

        fun publishScreen() =
            com.hilex.app.vision
                .WorkspaceToolImagePublisher(
                    workspace,
                    artifactSink,
                    "ws",
                    preparer,
                    registerScreenImage = { original, image, scope, hash ->
                        consent.mobileScreens.register(original, image, scope, hash)
                    },
                    ownsTurn = { session, turn -> storage.turns.resolve(turn).sessionId == session },
                ).publish(
                    call.copy(toolName = "mobile_screen", args = screenArgs, deadline = Instant.now().plusSeconds(30)),
                    input.readBytes(),
                    phoneScope!!.toScopeRef(),
                )

        private val screenArgs = JsonObject(mapOf("view" to JsonPrimitive("image")))

        val call =
            ExecutableToolCall(
                "call",
                toolName,
                if (browser == null) {
                    "1"
                } else {
                    com.hilex.tools.browser.BrowserScreenshotTool.VERSION
                        .toString()
                },
                if (toolName == "mobile_screen") {
                    screenArgs
                } else if (browser == null) {
                    JsonObject(mapOf("path" to JsonPrimitive("scope:ws:input/sample.png")))
                } else {
                    JsonObject(mapOf("tabId" to JsonPrimitive(requireNotNull(tabId))))
                },
                ExecutionTargetType.LOCAL_ANDROID,
                if (browser == null) clock.now().plusSeconds(30) else Instant.now().plusSeconds(30),
                NoCancellation,
                "s",
                "turn",
            )

        init {
            val destination =
                ProviderConfigSpec(
                    "p",
                    "Fixture",
                    if (onDevice) null else ProviderProtocol.OPENAI_RESPONSES,
                    if (onDevice) null else "https://fixture.example/v1",
                    "vision",
                    "{}",
                    if (onDevice) null else "fixture",
                    "{}",
                    provisioningKind = if (onDevice) "ON_DEVICE_ASSET" else "USER_CONFIGURED",
                    transportKind = if (onDevice) "ON_DEVICE_LOCAL" else "NETWORK",
                    authKind = if (onDevice) "NONE" else "SECRET",
                )
            storage.providerConfigs.save(destination)
            storage.providerConfigs.save(destination.copy(id = "other-provider"))
            storage.sessions.create("s", "Vision fixture", "p", "vision", 1000)
            coordinator =
                RoomTurnRoundStore.start(
                    storage,
                    clock,
                    { UUID.randomUUID().toString() },
                    TurnStartSpec("s", "turn", "first", "fixture", "Inspect the image"),
                )
            val stream = kotlinx.coroutines.runBlocking { coordinator.beginModelStream() }
            stream.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call"), toolName))
            stream.apply(ModelEvent.ToolArgumentsDelta(0, call.args.toString()))
            stream.apply(ModelEvent.ToolCallFinished(0))
            kotlinx.coroutines.runBlocking { coordinator.beginToolBatch(listOf("call")) }
            val toolStep =
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("id", "call")
                            put("name", toolName)
                            put("arguments", call.args.toString())
                        },
                    )
                }.toString()
            kotlinx.coroutines.runBlocking { coordinator.commitModelToolStep(toolStep) }
            createPixels()
        }

        fun prepare() =
            if (browser == null) {
                ViewImageTool.executor(preparer).execute(call)
            } else {
                BrowserTools
                    .bindings(
                        BrowserToolBridgeImpl(browser, workspace, "ws"),
                        ToolOrigin.PluginOrigin("browser", "0.1.0", "browser"),
                        preparer,
                    ).single { it.descriptor.name.value == toolName }
                    .executor
                    .execute(call)
            }

        fun draft(result: ToolExecutorResult.Completed) =
            ChatToolMessageEncoder { _, _ -> "" }.toolResultDraft(
                SettledCall(
                    "call",
                    toolName,
                    ToolDispatchOutcome.Succeeded(
                        BoundToolResult(
                            result.output.toString(),
                            Sha256("a".repeat(64)),
                            false,
                            1,
                            result.visualArtifact,
                        ),
                    ),
                    nativeScreenImageRequest =
                        com.hilex.app.vision
                            .isNativeScreenImageRequest(toolName, call.args),
                ),
            )

        fun image(messageId: String): ImageReference {
            val binding = storage.messageAttachments.listByMessage(messageId).single()
            val artifact = storage.artifacts.resolve(binding.artifactId)
            return ImageReference(
                ArtifactRef(artifact.id),
                artifact.mediaType,
                ImageBinding("s", messageId, binding.boundSha256),
            )
        }

        fun history() =
            storage.messages.listBySession("s").map { row ->
                ChatHistoryBuilder.PersistedRow(
                    row.turnId,
                    row.role,
                    row.kind,
                    storage.messages.readContent(row),
                    row.id,
                )
            }

        private fun createPixels() {
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            for (x in 0 until 16) {
                for (y in 0 until 16) {
                    bitmap.setPixel(x, y, if (x < 8) Color.RED else Color.GREEN)
                }
            }
            input.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }

        override fun close() {
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }
}
