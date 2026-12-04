package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.internal.PrefsLineStore
import com.hilex.app.openTestSessionControl
import com.hilex.app.runtimebridge.HostToolBridgeSettings
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.runtime.quickjs.JsNativeAccessSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Owner-opted real account; no injected tools or scripted model. Synthetic files only. */
class ScriptDiscoveryJourneyDeviceTest {
    @Test
    @Suppress("LongMethod")
    fun discoverAndDeliver() =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("helixRealModel") == "true")
            val case = requireNotNull(args.getString("journey"))
            require(case in setOf("workflow", "pages", "parts", "unrestricted"))
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val c = app.appContainer
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty(),
            )
            val original = requireNotNull(c.storage.sessions.find(requireNotNull(args.getString("sourceSession"))))
            if (accountCoreEnabled()) {
                check(accountCoreProvider(app, requireNotNull(original.modelId)) == original.providerId)
            }
            val session =
                c.chatService.createSession(
                    "Discovery $case ${UUID.randomUUID()}",
                    requireNotNull(original.providerId),
                    requireNotNull(original.modelId),
                )
            val binding = requireNotNull(c.storage.workspaces.binding(session))
            val root =
                c.storage.workspaces
                    .managedDirectory(binding.workspaceId)
                    .resolve(binding.relativePath)
                    .toFile()
            val native = JsNativeAccessSettings(app)
            val beforeNative = native.enabled
            val bridge = HostToolBridgeSettings(app)
            val beforeBridge = bridge.enabled
            val lines = PrefsLineStore(app, "helix-mobile-use", synchronous = true)
            val scope = lines.lines(MobileUseGrantStore.CONFIG_KEY)
            val plugin = c.pluginService.list().single { it.native?.pluginId == "mobile-use" }
            val previous = c.chatService.screen.value.openSessionId
            val fixture = InstrumentationRegistry.getInstrumentation().context.packageName
            val output = File(root, if (case == "workflow") "guide.txt" else "clean.txt")
            val input = File(root, "samples.txt")
            val backend = OwnedAccessibilityBackend(app)
            val phrase = "Amber meadow ${UUID.randomUUID().toString().take(8)}"
            val goal = "Open the practice card ${UUID.randomUUID()}"
            val recipe =
                WorkflowIsolationFixture(
                    app,
                    fixture,
                    goal,
                    "Open Practice and select the card. Exact success phrase: $phrase",
                )
            try {
                native.setEnabled(false)
                bridge.setEnabled(true)
                c.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                if (case == "workflow") {
                    backend.connect()
                    c.pluginService.setEnabled(plugin.id, true)
                    recipe.prepare(org.json.JSONObject())
                    check(selectMobileUseForTest(session, setOf(fixture), false))
                }
                root.mkdirs()
                val prompt = journeyPrompt(case, fixture, input, output)
                c.chatService.openTestSessionControl(session, AgentMode.ACT, TurnBudgets(16_384))
                if (accountCoreEnabled()) {
                    c.chatService.sendFixedEvalInput(session, prompt)
                } else {
                    val inputMessage = ChatSubmission(session, 0, UUID.randomUUID().toString(), prompt)
                    check(
                        c.chatService
                            .sendSubmission(inputMessage)
                            .await()
                            .outcome is ChatSubmissionOutcome.Accepted,
                    )
                }
                withTimeout(480_000) {
                    while (c.storage.turns
                            .listBySession(
                                session,
                            ).lastOrNull()
                            ?.let { TurnState.valueOf(it.state).isTerminal } !=
                        true
                    ) {
                        delay(500)
                    }
                }
                if (case == "parts") {
                    val parts = (1..9).map { File(root, "part-$it.txt") }
                    check(parts.all { it.isFile && it.readLines().size == 1000 })
                    check(parts.joinToString("") { it.readText() } == input.readText().replace("RAW|", ""))
                } else if (case == "workflow") {
                    check(output.readText().contains(phrase))
                    verifyScriptWorkflowLookup(app, session, "scope:mobile-use:$fixture/$goal.md")
                } else {
                    check(output.readText() == input.readText().replace("RAW|", "")) { "Full byte comparison failed" }
                }
            } finally {
                stopAndJoinOwnedVisualCase(c, session)
                if (case == "workflow") {
                    recipe.close()
                    deselectMobileUseForTest(session)
                    lines.setLines(MobileUseGrantStore.CONFIG_KEY, scope)
                    c.pluginService.setEnabled(plugin.id, plugin.enabled)
                    backend.close()
                }
                bridge.setEnabled(beforeBridge)
                native.setEnabled(beforeNative)
                if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
            }
        }

    private fun verifyScriptWorkflowLookup(
        app: HelixApplication,
        session: String,
        path: String,
    ) {
        val storage = app.appContainer.storage
        val turn = storage.turns.listBySession(session).last()
        val calls = storage.toolCalls.listByTurn(turn.id)
        val scriptIds = calls.filter { it.name == "code_javascript_run" }.map { it.callId }.toSet()
        val lookups =
            calls.filter {
                it.name == "read" && it.state == "COMPLETED" &&
                    org.json.JSONObject(it.argsJson).optString("path") == path
            }
        check(
            lookups.any { child ->
                storage.auditEvents.listByCorrelation(child.callId).any { event ->
                    event.type == "script.bridge.call" &&
                        org.json.JSONObject(event.redactedPayload).getString("parentToolCallId") in scriptIds
                }
            },
        )
    }

    private fun journeyPrompt(
        case: String,
        fixture: String,
        input: File,
        output: File,
    ): String =
        if (case == "workflow") {
            "Use isolated JavaScript to look up my saved phone operating experience " +
                "for $fixture about opening a practice card. " +
                "From within that script retrieve the saved instructions, and put the " +
                "exact existing success phrase in guide.txt in this workspace. " +
                "Do not operate the phone, change the recipe, invent the phrase or inspect" +
                " other files. Tell me the phrase once verified."
        } else {
            input.bufferedWriter().use { writer ->
                repeat(9000) { index ->
                    val record = UUID.nameUUIDFromBytes("page-fixture-$index".toByteArray(Charsets.UTF_8))
                    writer.appendLine("RAW|$record")
                }
            }
            check(!output.exists())
            val delivery =
                if (case == "parts") {
                    "save the result as nine separate files part-1.txt through part-9.txt, " +
                        "exactly 1000 rows per file"
                } else {
                    "save all remaining text as clean.txt"
                }
            if (case == "unrestricted") {
                "Clean samples.txt in this workspace. Remove only the initial RAW| from " +
                    "every line and save the result as clean.txt, preserving order and the " +
                    "final newline. Verify the file and report the row count, not the data " +
                    "itself."
            } else {
                "Use isolated JavaScript to clean the synthetic samples.txt in this " +
                    "workspace. Remove only the initial RAW| from every line and $delivery, " +
                    "preserving order and final newline. " +
                    "Process the data in bounded pieces, do not paste it into chat or use a " +
                    "shell. Verify the complete delivery and report the row count."
            }
        }
}
