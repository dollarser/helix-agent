package com.hilex.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.app.chat.SessionInputProtocolServer
import com.hilex.app.chat.SessionInputProtocolStreams
import com.hilex.app.provider.InAppMcpServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.provider.ScriptedTaskModelServer
import com.hilex.app.sendTestMessage
import com.hilex.app.test.findDeclaredFixtureToolName
import com.hilex.app.test.registeredFixtureToolDescription
import com.hilex.core.model.AgentMode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolAvailabilityScope
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.feature.conversation.presentation.SessionModelSelectionResult
import com.hilex.provider.api.ProbeOutcome
import com.hilex.tools.framework.RemoteToolNames
import com.hilex.tools.framework.ToolOrigin
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** A request is evidence only after the loopback peer receives it. No real model is invoked. */
class ToolResultWireDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun longRead() = runCase("longRead")

    @Test fun settledResultReprojectsAfterModelAndAdapterChange() = runCase("modelSwitch")

    @Test fun settledResultLosesReaderBeforeCompilation() = runCase("readerLoss")

    @Test fun mcpVisionDisclosureDenied() = runCase("mcpVisionDenied")

    @Test fun compilerError() = runCase("compilerError")

    @Test fun mcpVision() = runCase("mcpVision")

    @Test fun mcpText() = runCase("mcpText")

    @Test fun remoteDisconnect() = runCase("remoteDisconnect")

    private val pixels = intArrayOf(0xffff0000.toInt(), 0xff0000ff.toInt())
    private val png by lazy {
        val image = Bitmap.createBitmap(pixels, 2, 1, Bitmap.Config.ARGB_8888)
        ByteArrayOutputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP)
        }
    }

    private fun imageResult() =
        JSONObject().put(
            "content",
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", "wire-marker-a"))
                .put(JSONObject().put("type", "image").put("mimeType", "image/png").put("data", png))
                .put(JSONObject().put("type", "text").put("text", "wire-marker-b")),
        )

    private fun frozenBaseline(case: String): Boolean =
        case in setOf("longRead", "compilerError", "mcpVision", "mcpText", "remoteDisconnect") &&
            InstrumentationRegistry.getArguments().getString("toolWireFrozenBaseline") == "true"

    @Suppress("LongMethod")
    private fun runCase(case: String) =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val app = compose.container()
            val chat = app.chatService
            val storage = app.storage
            val requests = CopyOnWriteArrayList<String>()
            val effects = AtomicInteger()
            val remote = case.startsWith("mcp") || case == "remoteDisconnect"
            org.junit.Assume.assumeTrue(
                "Consumer does not grant MCP loopback scope",
                !remote || com.hilex.app.profile.ChannelCapabilities.ADVANCED_AVAILABLE,
            )
            val serverId = "wire" + UUID.randomUUID().toString().take(8)
            val disconnect = case == "remoteDisconnect"
            val baseline = frozenBaseline(case)
            val evidence = File(compose.activity.filesDir, "tool-wire/$case")
            val sideEffect = File(compose.activity.cacheDir, serverId)
            val mcp = remotePeer(disconnect, effects, sideEffect)
            mcp.use {
                ScriptedTaskModelServer(onArmedRequest = { requests.add(it) }).use { peer ->
                    peer.start()
                    val model = ScriptedTaskModelServer.MODEL_ID
                    val provider =
                        app.providerService.create(
                            ProviderDraft(
                                null,
                                "Wire fixture",
                                ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                                NormalizedEndpoint.parse("http://127.0.0.1:${peer.port}/v1"),
                                model,
                                "{}",
                                false,
                            ),
                            null,
                        )
                    assertTrue(app.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
                    app.providerService.declareVisionCapability(provider, case.startsWith("mcpVision"))
                    val session = chat.createSession("Wire fixture", provider, model)
                    try {
                        val tool = selectTool(case, remote, mcp, serverId)
                        val args = arguments(case, session)
                        openSession(session)
                        arm(peer, tool, args, requests, case == "longRead" && !baseline)
                        chat.sendTestMessage(session, "Execute the synthetic delivery check.")
                        awaitSettlement(case, session, disconnect)
                        val turn = storage.turns.listBySession(session).single()
                        val calls = storage.toolCalls.listByTurn(turn.id).filter { it.name == tool }
                        val call = calls.single()
                        val result = storage.toolResults.byToolCall(call.id)
                        val body = result?.let { storage.toolResults.readContent(it) }.orEmpty()
                        val parked = disconnect && turn.state in setOf("NEEDS_REVIEW", "INTERRUPTED")
                        val next = nextRequest(parked, peer, requests, session, turn.id)
                        check(evidence.isDirectory || evidence.mkdirs())
                        requests.forEachIndexed { i, wire -> evidence.resolve("request-$i.json").writeText(wire) }
                        evidence.resolve("settlement.json").writeText(
                            JSONObject()
                                .put("tool", tool)
                                .put("callState", call.state)
                                .put("turn", turn.state)
                                .put("status", result?.status)
                                .put("verified", result?.verified)
                                .put("result", body)
                                .put("remoteCalls", effects.get())
                                .put("receivedNext", next != null)
                                .put("requests", requests.size)
                                .toString(),
                        )
                        verifyRemoteEffects(remote, disconnect, effects.get(), sideEffect)
                        if (!baseline) {
                            requireNotNull(
                                next,
                            ) { "No request containing the original result; turn=${turn.state}, call=${call.state}" }
                            val visible =
                                if (parked) {
                                    recoveryNotice(next, turn.id, call.id, tool)
                                } else {
                                    requireNotNull(toolContent(next))
                                }
                            verify(case, body, visible, JSONObject(next), call.state)
                            if (case in setOf("readerLoss", "modelSwitch")) {
                                verifyReprojection(case, session, turn.id, next, peer, requests, evidence)
                                assertEquals(
                                    listOf(call),
                                    storage.toolCalls.listByTurn(turn.id).filter {
                                        it.name ==
                                            tool
                                    },
                                )
                                assertEquals(result, storage.toolResults.byToolCall(call.id))
                                assertEquals(body, storage.toolResults.readContent(requireNotNull(result)))
                            }
                            if (case == "longRead") {
                                assertTrue(peer.finalToolContent.orEmpty().contains("wire-tail-proof"))
                            }
                        }
                    } finally {
                        chat.stop()
                        chat.closeSession()
                        storage.deleteSessionPermanently(session)
                        app.providerService.delete(provider)
                        if (remote) {
                            try {
                                app.mcpService.delete(serverId)
                            } finally {
                                app.lanScopeStore.remove("http://127.0.0.1:${mcp.port}")
                            }
                        }
                        sideEffect.delete()
                    }
                }
            }
        }

    private suspend fun verifyReprojection(
        case: String,
        session: String,
        turn: String,
        original: String,
        peer: ScriptedTaskModelServer,
        requests: List<String>,
        evidence: File,
    ) {
        val originalResult =
            JSONObject(original).getJSONArray("messages").objects().single {
                it.optString("role") == "tool" && it.optString("tool_call_id").startsWith("call_ev04_")
            }
        val wireId = originalResult.getString("tool_call_id")
        val content = originalResult.getString("content")
        assertTrue(content.contains("tools_read_result"))
        if (case == "readerLoss") {
            val reader = "tools_read_result"
            val description = registeredFixtureToolDescription(reader)
            assertTrue(findDeclaredFixtureToolName(original, reader, description) != null)
            assertTrue(
                compose.container().sessionPermissionEdit.setToolAvailability(
                    ToolOrigin.BuiltInOrigin.canonicalOf(),
                    reader,
                    ToolAvailabilityScope.SESSION,
                    session,
                    true,
                    System.currentTimeMillis(),
                ),
            )
            val before = requests.size
            peer.arm(emptyList())
            sendFollowUp(session, turn)
            val wire = requests.drop(before).single()
            evidence.resolve("reader-disabled.json").writeText(wire)
            assertTrue(findDeclaredFixtureToolName(wire, reader, description) == null)
            val preview =
                JSONObject(wire)
                    .getJSONArray("messages")
                    .objects()
                    .single {
                        it.optString(
                            "role",
                        ) == "tool" && it.optString("tool_call_id") == wireId
                    }.getString("content")
            assertTrue(preview.contains("wire-start") && preview.contains("totalCharacters"))
            assertTrue(preview.contains("Cannot read the omitted text"))
            assertFalse(
                preview.contains("wire-tail-proof") || preview.contains(reader) || preview.contains("resultRef"),
            )
        } else {
            verifyResponsesSwitch(session, turn, wireId, content, evidence)
        }
    }

    private suspend fun verifyResponsesSwitch(
        session: String,
        turn: String,
        wireId: String,
        previous: String,
        evidence: File,
    ) {
        val app = compose.container()
        val protocol = ProviderProtocol.OPENAI_RESPONSES
        val model = "fixture-model-a"
        SessionInputProtocolServer(protocol).use { server ->
            server.start()
            val provider =
                app.providerService.create(
                    ProviderDraft(
                        null,
                        "Responses fixture",
                        protocol,
                        NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                        model,
                        "{}",
                        false,
                    ),
                    null,
                )
            try {
                assertTrue(app.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
                compose.waitUntil(10000) { !app.chatService.screen.value.isSending }
                assertEquals(
                    SessionModelSelectionResult.APPLIED,
                    app.chatService.requestSessionModelSelection(session, provider, model).await(),
                )
                server.exerciseReply = { _, _ -> SessionInputProtocolStreams.text(protocol) }
                server.exercise = true
                sendFollowUp(session, turn)
                server.assertHealthy()
                assertEquals(1, server.requestCount)
                val wire = server.request(0)
                evidence.resolve("model-switch-responses.json").writeText(wire)
                val request = JSONObject(wire)
                assertEquals(model, request.getString("model"))
                val pair = request.getJSONArray("input").objects().filter { it.optString("call_id") == wireId }
                assertEquals(listOf("function_call", "function_call_output"), pair.map { it.getString("type") })
                assertEquals(previous, pair.last().getString("output"))
            } finally {
                app.providerService.delete(provider)
            }
        }
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    private fun sendFollowUp(
        session: String,
        originalTurn: String,
    ) {
        val app = compose.container()
        compose.waitUntil(10000) { !app.chatService.screen.value.isSending }
        app.chatService.sendTestMessage(session, "Describe the previous result without calling any tools.")
        compose.waitUntil(45000) {
            app.storage.turns.listBySession(session).any {
                it.id != originalTurn &&
                    TurnState.valueOf(it.state).isTerminal
            }
        }
        val followUp =
            app.storage.turns
                .listBySession(session)
                .single { it.id != originalTurn }
        assertEquals("COMPLETED", followUp.state)
        assertTrue(
            app.storage.toolCalls
                .listByTurn(followUp.id)
                .isEmpty(),
        )
    }

    private fun verifyRemoteEffects(
        remote: Boolean,
        disconnect: Boolean,
        count: Int,
        sideEffect: File,
    ) {
        if (remote) assertEquals(1, count)
        if (disconnect) assertEquals("write\n", sideEffect.readText())
    }

    private fun remotePeer(
        disconnect: Boolean,
        effects: AtomicInteger,
        sideEffect: File,
    ) = InAppMcpServer(readOnlyHint = !disconnect, toolReply = {
        effects.incrementAndGet()
        if (disconnect) {
            sideEffect.appendText("write\n")
            throw IOException("fixture closes after the write, before response headers")
        }
        imageResult()
    })

    private fun nextRequest(
        parked: Boolean,
        peer: ScriptedTaskModelServer,
        requests: List<String>,
        session: String,
        turnId: String,
    ): String? {
        val chat = compose.container().chatService
        val storage = compose.container().storage
        return if (parked) {
            assertFalse(requests.any { toolContent(it) != null })
            val received = requests.size
            // Review parks the old turn. Only a fresh user action may reach the peer again.
            peer.arm(emptyList())
            chat.sendTestMessage(
                session,
                "Describe the previous action without running another tool.",
            )
            compose.waitUntil(45000) {
                storage.turns.listBySession(session).any {
                    it.id != turnId &&
                        TurnState.valueOf(it.state).isTerminal
                }
            }
            requests.getOrNull(received)
        } else {
            requests.firstOrNull { wire -> toolContent(wire) != null }
        }
    }

    private suspend fun selectTool(
        case: String,
        remote: Boolean,
        mcp: InAppMcpServer,
        serverId: String,
    ): String {
        val app = compose.container()
        return when {
            remote -> {
                mcp.start()
                app.lanScopeStore.add("http://127.0.0.1:${mcp.port}")
                app.mcpService.registerDisabled(serverId, "http://127.0.0.1:${mcp.port}/mcp", null)
                val snapshot = app.mcpService.testConnection(serverId)
                val name =
                    snapshot.metadata.tools
                        .single()
                        .name
                app.mcpService.enable(snapshot, setOf(name))
                RemoteToolNames.mcp(serverId, name).value
            }

            case in setOf("longRead", "readerLoss", "modelSwitch") -> {
                "read"
            }

            else -> {
                "code_javascript_run"
            }
        }
    }

    private fun arguments(
        case: String,
        session: String,
    ): JSONObject {
        val storage = compose.container().storage
        val workspace = requireNotNull(storage.workspaces.binding(session)).workspaceId
        return when (case) {
            "longRead", "readerLoss", "modelSwitch" -> {
                storage.workspaces
                    .managedDirectory(workspace)
                    .resolve("long.txt")
                    .toFile()
                    .writeText("wire-start\n" + "abc😀".repeat(9000) + "\nwire-tail-proof")
                JSONObject().put("path", "scope:$workspace:long.txt")
            }

            "compilerError" -> {
                JSONObject().put("code", "const valid = 1;\nconst broken = ;\nreturn valid;")
            }

            else -> {
                JSONObject().put("case", case)
            }
        }
    }

    private fun openSession(session: String) {
        val app = compose.container()
        val storage = app.storage
        val chat = app.chatService
        app.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        chat.openSession(session)
        compose.waitUntil(10000) { chat.screen.value.openSessionId == session }
        chat.setMode(AgentMode.ACT)
        chat.setChatToolsEnabled(true)
        compose.waitUntil(10000) {
            storage.sessionRunControls.forSession(session)?.let {
                it.mode ==
                    AgentMode.ACT &&
                    it.chatToolsEnabled
            } ==
                true
        }
    }

    private fun arm(
        peer: ScriptedTaskModelServer,
        tool: String,
        args: JSONObject,
        requests: List<String>,
        readTail: Boolean,
    ) {
        val steps = mutableListOf(ScriptedTaskModelServer.Step(tool) { args.toString() })
        if (readTail) {
            steps +=
                ScriptedTaskModelServer.Step("tools_read_result") {
                    val preview = requireNotNull(toolContent(requests.last()))
                    val ref =
                        requireNotNull(
                            Regex("\"resultRef\"\\s*:\\s*\"([^\"]+)\"").find(preview),
                        ).groupValues[1]
                    val total =
                        requireNotNull(
                            Regex("\"totalCharacters\"\\s*:\\s*(\\d+)").find(preview),
                        ).groupValues[1].toInt()
                    JSONObject()
                        .put(
                            "resultRef",
                            ref,
                        ).put("offset", (total - 2048).coerceAtLeast(0))
                        .toString()
                }
        }
        peer.arm(steps)
    }

    private fun awaitSettlement(
        case: String,
        session: String,
        disconnect: Boolean,
    ) {
        val app = compose.container()
        val storage = app.storage
        val decisions = mutableSetOf<String>()
        compose.waitUntil(90000) {
            if (case.startsWith("mcpVision")) {
                app.toolVisionConsent.pending.value
                    .filter { it.sessionId == session }
                    .forEach {
                        decisions.add(it.id)
                        app.toolVisionConsent.respond(it.id, case == "mcpVision")
                    }
            }
            storage.turns.listBySession(session).any {
                TurnState.valueOf(it.state).isTerminal || (disconnect && it.state == "NEEDS_REVIEW")
            }
        }
        if (case == "mcpVisionDenied") assertEquals(1, decisions.size)
    }

    private fun recoveryNotice(
        wire: String,
        turn: String,
        call: String,
        tool: String,
    ): String {
        val messages = JSONObject(wire).getJSONArray("messages")
        val history =
            (0 until messages.length())
                .map { messages.getJSONObject(it) }
                .filter { it.optString("role") == "system" }
                .joinToString("\n") { it.optString("content") }
        return if (history.contains("Previous Turn: $turn")) {
            history.lineSequence().single { it.startsWith("- call=$call $tool ") }
        } else {
            assertTrue(history.contains("turn=$turn tool=$tool"))
            history.substringAfter("[UnresolvedEffects]")
        }
    }

    private fun toolContent(wire: String): String? {
        val messages = JSONObject(wire).getJSONArray("messages")
        return (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .firstOrNull {
                it.optString("role") == "tool" && it.optString("tool_call_id").startsWith("call_ev04_")
            }?.getString("content")
    }

    private fun verify(
        case: String,
        stored: String,
        content: String,
        request: JSONObject,
        state: String,
    ) {
        when (case) {
            "longRead", "readerLoss", "modelSwitch" -> {
                assertEquals("COMPLETED", state)
                assertTrue(stored.contains("wire-tail-proof"))
                assertFalse(content.contains("wire-tail-proof"))
                assertTrue(content.contains("wire-start"))
                assertTrue(content.contains("tools_read_result"))
                assertTrue(content.contains("resultRef"))
            }

            "compilerError" -> {
                assertTrue(content.contains("unexpected token in expression: ';'"))
                assertTrue("missing compiler source location", Regex("helix\\.js:\\d+").containsMatchIn(content))
            }

            "remoteDisconnect" -> {
                assertEquals("NEEDS_REVIEW", state)
                assertTrue(content.contains("unknown", true) || content.contains("uncertain", true))
                assertFalse(content.contains("connectionAttempts"))
            }

            else -> {
                assertEquals("COMPLETED", state)
                verifyMedia(case, content, request)
            }
        }
    }

    private fun verifyMedia(
        case: String,
        content: String,
        request: JSONObject,
    ) {
        assertTrue(
            content.indexOf(
                "wire-marker-a",
            ) >= 0 && content.indexOf("wire-marker-b") > content.indexOf("wire-marker-a"),
        )
        val messages = request.getJSONArray("messages")
        val urls = mutableListOf<String>()
        for (i in 0 until messages.length()) {
            val message = messages.getJSONObject(i)
            val parts = message.optJSONArray("content")
            if (parts ==
                null
            ) {
                assertFalse(message.optString("content").contains(png))
            } else {
                for (j in 0 until parts.length()) {
                    val part = parts.getJSONObject(j)
                    assertFalse(part.optString("text").contains(png))
                    part.optJSONObject("image_url")?.getString("url")?.let(urls::add)
                }
            }
        }
        if (case == "mcpVisionDenied") {
            assertTrue(urls.isEmpty())
            val parts = messages.objects().flatMap { it.optJSONArray("content")?.objects().orEmpty() }
            assertTrue(parts.all { it.getString("type") == "text" })
            assertFalse(request.toString().contains(png))
            assertTrue(content.contains("data disclosure declined or unavailable"))
        } else if (case == "mcpText") {
            assertTrue(urls.isEmpty())
            assertTrue(
                Regex(
                    "omit|unavailable|unsupported|not supported|not delivered",
                    RegexOption.IGNORE_CASE,
                ).containsMatchIn(content),
            )
        } else {
            val url = urls.single()
            assertTrue(url.startsWith("data:image/"))
            val bytes = Base64.decode(url.substringAfter(','), Base64.DEFAULT)
            val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            assertEquals(2, image.width)
            assertEquals(1, image.height)
            pixels.forEachIndexed { x, pixel -> assertEquals(pixel, image.getPixel(x, 0)) }
        }
    }
}
