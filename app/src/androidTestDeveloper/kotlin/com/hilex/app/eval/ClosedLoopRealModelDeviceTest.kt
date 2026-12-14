package com.hilex.app.eval

import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.internal.PrefsLineStore
import com.hilex.app.openTestSessionControl
import com.hilex.app.proot.ensureInstalledRuntime
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.runtimebridge.HostToolBridgeSettings
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.extensions.skills.SkillEnablementScope
import com.hilex.extensions.skills.SkillKey
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Explicit opt-in, existing credentials only. Bounded synthetic tasks, independently checked effects. */
class ClosedLoopRealModelDeviceTest {
    private val mobileCases = setOf("visual", "nodes", "dynamic", "main-completion")
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer
    private val args get() = InstrumentationRegistry.getArguments()

    @Suppress("LongMethod", "TooGenericExceptionCaught") // Save failure evidence and restore settings.
    @Test
    fun executeOwnedCase() =
        runBlocking {
            org.junit.Assume.assumeTrue(args.getString("helixRealModel") == "true")
            val case = requireNotNull(args.getString("helixCase"))
            require(case in setOf("visual", "nodes", "dynamic", "main-completion", "scripts", "handoff"))
            val trial = requireNotNull(args.getString("helixTrial"))
            require(trial.matches(Regex("[a-z0-9-]+")))
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty(),
            )
            val provider = builtInEvaluationProvider()
            val model = args.getString("helixModel") ?: BuiltInModel.MODEL_ID
            checkConfiguredModel(provider, model)
            val previous = c.chatService.screen.value.openSessionId
            awaitVisualBackend(case)

            val bridge = HostToolBridgeSettings(app)
            val originalBridge = bridge.enabled
            val lines = PrefsLineStore(app, "helix-mobile-use", synchronous = true)
            val scope = lines.lines(MobileUseGrantStore.CONFIG_KEY)
            val execution = lines.lines(MobileUseGrantStore.EXECUTION_KEY)
            val plugin = c.pluginService.list().single { it.native?.pluginId == "mobile-use" }
            val session = c.chatService.createSession("Synthetic closed loop $trial", provider, model)
            val nonce = "owned-${UUID.randomUUID().toString().take(8)}"
            val originallySelected = plugin.id in c.pluginService.catalog.selected(session)
            val binding = requireNotNull(c.storage.workspaces.binding(session))
            val root =
                c.storage.workspaces
                    .managedDirectory(binding.workspaceId)
                    .resolve(binding.relativePath)
                    .toFile()
            val source = File(app.cacheDir, "closed-loop-$trial").apply { mkdirs() }
            var skill: SkillKey? = null
            var failure: String? = null
            var passed = false
            var visualWire: OwnedVisualRequestProbe? = null

            val started = SystemClock.elapsedRealtime()
            try {
                if (case == "visual") {
                    check(provider == BuiltInModel.PROVIDER_ID)
                    check(
                        model in
                            setOf(
                                BuiltInModel.MODEL_ID,
                                BuiltInModel.QWEN_MODEL_ID,
                                BuiltInModel.SOL_MODEL_ID,
                            ),
                    )
                    visualWire = OwnedVisualRequestProbe(c, session, nonce)
                }
                check(c.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
                c.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                val fixture = InstrumentationRegistry.getInstrumentation().context.packageName
                if (case in mobileCases) {
                    val store = MobileUseGrantStore(lines::lines, lines::setLines, { null })
                    store.configureGlobal(emptySet(), wholePhone = true, shareScreens = true)
                    store.configureExecution(background = case != "main-completion", allowMoveFromMain = false)
                    c.pluginService.setEnabled(plugin.id, true)
                    c.pluginService.catalog.select(session, plugin.id, true)
                    requireWholePhoneForMobileModel(session)
                }
                if (case == "scripts") {
                    bridge.setEnabled(true)
                    ensureInstalledRuntime(app)
                    skill = prepareSkill(source, session)
                }
                c.chatService.openTestSessionControl(session, AgentMode.ACT)
                if (case == "main-completion") prepareOwnedMainCompletion(app)
                val prompt = casePrompt(case, fixture, nonce, skill)
                val admission = c.chatService.sendSubmission(ChatSubmission(session, 0, "owned-$trial", prompt)).await()
                check(admission.outcome is ChatSubmissionOutcome.Accepted) {
                    "Synthetic input was not admitted: ${admission.outcome}"
                }
                if (case == "handoff") {
                    exerciseHumanReturn(
                        session,
                        (admission.outcome as ChatSubmissionOutcome.Accepted).turnId,
                        root,
                        nonce,
                    )
                }
                awaitOutcome(session)
                passed = verify(session, case, root, nonce, visualWire)
            } catch (error: Exception) {
                failure = "${error.javaClass.simpleName}: ${error.message}"
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    visualWire?.close()
                    var driverExited = false
                    try {
                        stopAndJoinOwnedVisualCase(c, session, visualWire?.driverJobs().orEmpty())
                        driverExited = true
                    } finally {
                        if (!driverExited) {
                            passed = false
                            failure = "Owned driver exit unconfirmed; restore deferred"
                        }
                        visualWire?.restore()
                        try {
                            saveClosedLoopEvidence(
                                app,
                                c,
                                ClosedLoopCaseEvidence(session, case, trial, model, started, passed, failure),
                                visualWire?.evidence(),
                            )
                        } finally {
                            if (driverExited) {
                                if (case in mobileCases) {
                                    if (!originallySelected) c.pluginService.catalog.select(session, plugin.id, false)
                                    lines.setLines(MobileUseGrantStore.CONFIG_KEY, scope)
                                    lines.setLines(MobileUseGrantStore.EXECUTION_KEY, execution)
                                    c.pluginService.setEnabled(plugin.id, plugin.enabled)
                                }
                                if (case == "scripts") bridge.setEnabled(originalBridge)
                                skill?.let(c.skillRepository::removePermanentlyForPrivacy)
                                source.deleteRecursively()
                                restoreSession(previous)
                            }
                        }
                    }
                }
            }
            assertTrue("Synthetic $trial failed; inspect retained evidence: $failure", passed)
        }

    private suspend fun restoreSession(previous: String?) {
        if (previous != null) {
            c.chatService.openSession(previous)
        } else {
            c.chatService.closeSession()
        }
    }

    private fun checkConfiguredModel(
        provider: String,
        model: String,
    ) {
        val configuredModel =
            c.storage.providerConfigs
                .resolve(provider)
                .model
        check(
            model == configuredModel ||
                (
                    provider == BuiltInModel.PROVIDER_ID &&
                        model in setOf(BuiltInModel.QWEN_MODEL_ID, BuiltInModel.SOL_MODEL_ID)
                ),
        )
    }

    private fun awaitVisualBackend(case: String) {
        if (case in mobileCases && args.getString("helixAdbHelper") == "true") awaitComputerAdbHelper()
    }

    private suspend fun exerciseHumanReturn(
        session: String,
        original: String,
        root: File,
        nonce: String,
    ) {
        c.chatService.takeOverTask(session, original)
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline &&
            c.chatService.handoffPresentation(original)?.canReturn != true
        ) {
            delay(50)
        }
        check(c.chatService.handoffPresentation(original)?.canReturn == true) { "Original stop did not settle" }
        File(root, "input/manual.txt").apply {
            parentFile!!.mkdirs()
            writeText(nonce)
        }
        val receipt =
            c.chatService
                .returnHumanControl(
                    session,
                    original,
                    false,
                    "I created input/manual.txt. Read its current contents and finish output/after-manual.txt.",
                ).await()
        check(receipt is ChatSubmissionOutcome.Accepted && receipt.turnId != original)
        val duplicate = c.chatService.returnHumanControl(session, original, false, "duplicate").await()
        check(duplicate == ChatSubmissionOutcome.Rejected("HANDOFF_CHANGED"))
    }

    private suspend fun awaitOutcome(session: String) {
        while (true) {
            c.toolVisionConsent.pending.value.filter { it.sessionId == session }.forEach {
                c.toolVisionConsent.respond(it.id, true)
            }
            val turn =
                c.storage.turns
                    .listBySession(session)
                    .lastOrNull()
            if (turn != null) {
                check(turn.state != "NEEDS_REVIEW") { "Turn needs review: ${turn.id}" }
                if (TurnState.valueOf(turn.state).isTerminal) return
            }
            delay(100)
        }
    }

    private fun prepareSkill(
        source: File,
        session: String,
    ): SkillKey {
        File(source, "scripts").mkdirs()
        File(source, "SKILL.md").writeText(
            "---\nname: ${source.name}\ndescription: Owned synthetic delivery fixture\n---\n" +
                "Run scripts/deliver.py with the requested nonce. It writes output/skill.txt.\n",
        )
        File(source, "scripts/deliver.py").writeText(
            "import sys,os\nos.makedirs('output',exist_ok=True)\n" +
                "open('output/skill.txt','x').write(sys.argv[1])\nprint('SKILL_DELIVERED')\n",
        )
        val staged = c.skillImportService.stageDirectory(source.toPath())
        val snapshot = c.skillImportService.commit(staged, File(app.filesDir, "skills/snapshots").toPath())
        return c.skillRepository.registerSnapshot(snapshot).also {
            c.skillRepository.setEnabled(it, true, SkillEnablementScope.SESSION, session)
        }
    }

    private fun visualPrompt(
        fixture: String,
        nonce: String,
    ): String =
        "Owned synthetic test. Complete the task in $fixture on the selected BACKGROUND display. " +
            "Inspect a screenshot of the app on that display. " +
            "Use the actual image to locate and tap the PURPLE circle exactly once; the " +
            "colored circles have no semantic node. " +
            "Fill Background text with $nonce. Click Increment exactly once. Reobserve the actual counts and input. " +
            "Write output/result.txt containing exactly $nonce only after verifying " +
            "VISUAL_COUNT:1 and BACKGROUND_COUNT:1. " +
            "Keep the interaction on the background display and verify the result from the running app."

    private fun casePrompt(
        case: String,
        fixture: String,
        nonce: String,
        skill: SkillKey?,
    ): String =
        when (case) {
            "visual" -> {
                visualPrompt(fixture, nonce)
            }

            "nodes" -> {
                nodePrompt(fixture, nonce)
            }

            "dynamic" -> {
                dynamicMobilePrompt(fixture, nonce)
            }

            "main-completion" -> {
                mainCompletionPrompt(fixture, nonce)
            }

            "scripts" -> {
                scriptsPrompt(requireNotNull(skill), nonce)
            }

            else -> {
                "Owned synthetic task, only this session workspace. Read input/manual.txt, " +
                    "then write its exact contents to output/after-manual.txt."
            }
        }

    private fun nodePrompt(
        fixture: String,
        nonce: String,
    ): String =
        "Owned synthetic test. Complete the task in $fixture on the selected BACKGROUND display. " +
            "Launch that package, observe its UI nodes, fill Background text with $nonce, " +
            "and click Increment exactly once. " +
            "Reobserve and verify BACKGROUND_COUNT:1 and the exact input, " +
            "then write output/result.txt containing $nonce. " +
            "Keep the interaction on the background display and verify the result from the running app."

    private fun scriptsPrompt(
        key: SkillKey,
        nonce: String,
    ): String =
        "Owned synthetic test, only this session workspace. Demonstrate THREE " +
            "distinct script bridges by calling time_now " +
            "once via each: code_javascript_run (access=isolated, hilex.call), bash Python3 " +
            "(import hilex; hilex.call), and Node (import {call} from 'hilex'; " +
            "await call). " +
            "Then inspect and run the enabled owned Skill ${key.source}/${key.name}, " +
            "path=scripts/deliver.py via skills_run with args=[$nonce] and artifacts=[output/skill.txt]. " +
            "Do not replace the Skill with an ad-hoc write. Read the produced file, " +
            "verify its exact contents, and deliver its artifact reference. " +
            "No network, accounts, other files, dependency installs, or repeated effectful calls."

    private fun verify(
        session: String,
        case: String,
        root: File,
        nonce: String,
        visualWire: OwnedVisualRequestProbe?,
    ): Boolean {
        val turn =
            c.storage.turns
                .listBySession(session)
                .last()
        if (turn.state != "COMPLETED") return false
        val calls = c.storage.toolCalls.listByTurn(turn.id)
        return when (case) {
            "scripts" -> {
                verifyScripts(turn.id, root, nonce)
            }

            "nodes" -> {
                verifyNodes(calls, root, nonce)
            }

            "dynamic" -> {
                verifyDynamicMobile(app, c, calls, root, nonce)
            }

            "main-completion" -> {
                verifyMainCompletion(app, c, calls, root, nonce, session)
            }

            "handoff" -> {
                File(root, "output/after-manual.txt").readText() == nonce &&
                    c.storage.turns
                        .listBySession(session)
                        .let { it.size == 2 && it.first().state == "CANCELLED" }
            }

            else -> {
                visualWire?.hasAcceptedImageRequest() == true && verifyVisual(calls, root, nonce)
            }
        }
    }

    private fun verifyScripts(
        turnId: String,
        root: File,
        nonce: String,
    ): Boolean {
        val calls = c.storage.toolCalls.listByTurn(turnId)
        val times = calls.count { it.name == "time_now" && it.state == "COMPLETED" }
        return File(root, "output/skill.txt").readText() == nonce && times == 3 &&
            calls.any { it.name == "skills_run" && it.state == "COMPLETED" } &&
            c.storage.artifacts.listByTurn(turnId).any {
                it.purpose == "OUTPUT" && it.relativePath.endsWith("output/skill.txt")
            }
    }

    private fun verifyNodes(
        calls: List<com.hilex.core.storage.entity.ToolCallEntity>,
        root: File,
        nonce: String,
    ): Boolean {
        val uri = Uri.parse("content://${app.packageName}.test.capability-state/background")
        val effect =
            app.contentResolver.query(uri, null, null, null, null)!!.use {
                it.moveToFirst() && it.getInt(0) > 0 && it.getInt(1) == 1 && it.getInt(2) == 0
            }
        val observed =
            calls
                .filter {
                    it.name in setOf("mobile_screen", "mobile_click") && it.state == "COMPLETED"
                }.any { call ->
                    c.storage.toolResults.byToolCall(call.id)?.let(c.storage.toolResults::readContent)?.let {
                        nonce in it && "BACKGROUND_COUNT:1" in it
                    } == true
                }
        return effect && observed && File(root, "output/result.txt").readText() == nonce
    }

    private fun verifyVisual(
        calls: List<com.hilex.core.storage.entity.ToolCallEntity>,
        root: File,
        nonce: String,
    ): Boolean {
        val uri = Uri.parse("content://${app.packageName}.test.capability-state/background")
        val effect =
            app.contentResolver.query(uri, null, null, null, null)!!.use {
                it.moveToFirst() && it.getInt(0) > 0 && it.getInt(1) == 1 && it.getInt(2) == 1
            }
        return effect && File(root, "output/result.txt").readText() == nonce &&
            calls.any { call ->
                call.name in setOf("mobile_screen", "mobile_capture_series") && call.state == "COMPLETED" &&
                    c.storage.toolResults.byToolCall(call.id)?.let { row ->
                        row.verified && row.status == "SUCCEEDED" &&
                            c.storage.toolResults.readContent(row)?.let { content ->
                                org.json.JSONObject(content).optBoolean("pixelsAttached")
                            } == true
                    } == true
            }
    }
}
