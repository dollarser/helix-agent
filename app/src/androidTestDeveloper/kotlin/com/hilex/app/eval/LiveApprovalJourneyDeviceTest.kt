package com.hilex.app.eval

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.internal.PrefsLineStore
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.provider.InAppMcpServer
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.entity.ApprovalEntity
import com.hilex.core.workspace.FileScopePath
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.tools.framework.ToolOrigin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import com.hilex.extensions.mobileuse.R as MobileR
import com.hilex.feature.conversation.R as ConversationR

class LiveApprovalJourneyDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val trial =
        UUID
            .randomUUID()
            .toString()
            .replace("-", "")
            .take(12)

    @Test fun writeDeny() = journey(false, false)

    @Test fun writeApprove() = journey(false, true)

    @Test fun networkDeny() = journey(true, false)

    @Test fun networkApprove() = journey(true, true)

    private fun evidence(value: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("approvalEvidence", value) })
    }

    private fun journey(
        network: Boolean,
        approve: Boolean,
    ) = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("helixRealModel") == "true")
        val previous = c.chatService.screen.value.openSessionId
        val session = freshSession()
        val case = ApprovalCase(session, network, approve)
        try {
            case.run()
        } finally {
            case.restore()
            if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
        }
    }

    private suspend fun freshSession(): String {
        app.finishStartupPermissions()
        app.runtimeRecoveryReady.await()
        check(
            c.storage.turns
                .listActive()
                .isEmpty(),
        ) { "Device has active work" }
        val source =
            InstrumentationRegistry.getArguments().getString("helixSourceSession")?.let {
                requireNotNull(c.storage.sessions.find(it))
            }
        val provider = source?.let { requireNotNull(it.providerId) } ?: BuiltInModel.PROVIDER_ID
        val model =
            source?.let { requireNotNull(it.modelId) } ?: c.storage.providerConfigs
                .resolve(provider)
                .model
        val selectable =
            c.providerService.rows.value
                .count { it.chatSelectable }
        evidence(
            "builtin=${provider == BuiltInModel.PROVIDER_ID} accountStatus=${app.account.status.value.name} " +
                "selectableProviders=$selectable",
        )
        return c.chatService.createSession("Synthetic approval $trial", provider, model)
    }

    private fun digest(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") {
            "%02x".format(it)
        }

    private inner class ApprovalCase(
        val session: String,
        val network: Boolean,
        val approve: Boolean,
    ) {
        private val plugin = c.pluginService.list().single { it.native?.pluginId == "mobile-use" }
        private val lines = PrefsLineStore(app, "helix-mobile-use", synchronous = true)
        private val scope = lines.lines(MobileUseGrantStore.CONFIG_KEY)
        private val execution = lines.lines(MobileUseGrantStore.EXECUTION_KEY)
        private val backend = OwnedAccessibilityBackend(app)
        private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        private val flags = automation.serviceInfo.flags
        private val rpc = AtomicInteger()
        private val marker = UUID.randomUUID().toString()
        private val serverId = "approval$trial"
        private val server = InAppMcpServer(readText = marker) { if (it == "tools/call") rpc.incrementAndGet() }
        private val origin = "http://127.0.0.1:${server.port}"
        private val scopeOwned = network && origin !in c.lanScopeStore.origins.value
        private lateinit var target: File
        private lateinit var reference: String
        private lateinit var tool: String

        suspend fun run() {
            configureOverlay()
            tool = configureTool()
            prepareTarget()
            val turn = submit()
            val approval = pending(turn)
            check(rpc.get() == 0 && !target.exists() && approval.decision == null)
            evidence("tool=$tool pending=true preEffect=false")
            decide()
            withTimeout(180_000) { while (!terminal(turn)) delay(200) }
            verify(turn, approval)
        }

        private suspend fun configureOverlay() {
            backend.connectAccessibilityOnly()
            automation.serviceInfo =
                automation.serviceInfo.apply {
                    this.flags =
                        flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                }
            c.pluginService.setEnabled(plugin.id, true)
            c.pluginService.catalog.select(session, plugin.id, true)
            val store = MobileUseGrantStore(lines::lines, lines::setLines, { null })
            store.configureGlobal(setOf(app.packageName), false, shareScreens = false)
            store.configureExecution(background = false, allowMoveFromMain = false)
            app.startActivity(
                android.content
                    .Intent(
                        android.content.Intent.ACTION_MAIN,
                    ).addCategory(
                        android.content.Intent.CATEGORY_HOME,
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }

        private suspend fun configureTool(): String =
            if (network) {
                server.start()
                if (scopeOwned) c.lanScopeStore.add(origin)
                c.mcpService.registerDisabled(serverId, "$origin/mcp", null)
                c.mcpService.enable(c.mcpService.testConnection(serverId), setOf(InAppMcpServer.TOOL_NAME))
                c.toolPipeline.registry
                    .all()
                    .single { (it.origin as? ToolOrigin.McpOrigin)?.serverId == serverId }
                    .name.value
            } else {
                "write"
            }

        private fun prepareTarget() {
            val binding = requireNotNull(c.storage.workspaces.binding(session))
            val relative = "output/approval-$trial/" + "long-segment-".repeat(10) + "target.txt"
            val child = listOf(binding.relativePath, relative).filter(String::isNotEmpty).joinToString("/")
            reference = FileScopePath(binding.workspaceId, child).toModelReference()
            target =
                c.storage.workspaces
                    .managedDirectory(binding.workspaceId)
                    .resolve(child)
                    .toFile()
            check(!target.exists())
            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        }

        private suspend fun submit(): String {
            val objective =
                if (network) {
                    "Invoke $tool for case=$trial. Return the exact text from its result."
                } else {
                    "Use write to create $reference with the exact content $marker without a newline. " +
                        "Return the sha256 from its result."
                }
            c.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.APPROVAL_REQUIRED),
                System.currentTimeMillis(),
            )
            c.chatService.openTestSessionControl(session, AgentMode.ACT, TurnBudgets(16_384))
            val prompt =
                "First use ui_apps(packageName=\"${app.packageName}\") once to verify the test installation. " +
                    "Wait for its result. Then: $objective Discover the named tool if needed. " +
                    "Make the requested call once. On refusal, report the actual error code verbatim and stop."
            val request = ChatSubmission(session, 0, trial, prompt)
            val provider =
                requireNotNull(
                    c.storage.sessions
                        .resolve(session)
                        .providerId,
                )
            if (BuiltInModel.owns(provider)) {
                c.providerService.refreshModelCatalog(provider)
            }
            withTimeout(15_000) {
                val model =
                    c.storage.sessions
                        .resolve(session)
                        .modelId
                while (c.chatService.screen.value.let {
                        val draftReady = it.openSessionId == session && !it.preparingDraft
                        val modelReady = it.modelBindingIssue == null && it.selectedModel?.model == model
                        !draftReady || !modelReady
                    }
                ) {
                    delay(25)
                }
            }
            val receipt =
                admitSyntheticSubmission(
                    request,
                    send = { c.chatService.sendSubmission(it).await() },
                    confirm = {
                        val screen = c.chatService.screen.value
                        val pending = requireNotNull(screen.pendingDisclosure)
                        check(screen.openSessionId == session && it == request)
                        check(pending.providerId == provider)
                        check(pending.attachments.isEmpty() && !pending.hasHighSensitive)
                        c.chatService.confirmSubmission(it).await()
                    },
                    record = {},
                )
            return (receipt.outcome as? ChatSubmissionOutcome.Accepted)?.turnId ?: error("Synthetic input not admitted")
        }

        private fun terminal(turn: String) =
            TurnState
                .valueOf(
                    c.storage.turns
                        .resolve(turn)
                        .state,
                ).isTerminal

        private suspend fun pending(turn: String): ApprovalEntity =
            withTimeout(180_000) {
                var record: ApprovalEntity? = null
                while (record == null) {
                    val calls = c.storage.toolCalls.listByTurn(turn)
                    val call = calls.singleOrNull { it.name == tool }
                    if (call != null) {
                        check(call.modelCallId != null)
                        record = c.storage.approvals.byToolCall(call.id)
                    }
                    if (record == null) {
                        check(!terminal(turn)) { "terminal before target approval; tools=${calls.map { it.name }}" }
                        delay(200)
                    }
                }
                record
            }

        private fun nativeWindow(): Pair<Int, Int>? {
            var result: Pair<Int, Int>? = null
            instrumentation.runOnMainSync {
                val types =
                    setOf(
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    )
                result =
                    WindowInspector
                        .getGlobalWindowViews()
                        .mapNotNull { root ->
                            val params = root.layoutParams as? WindowManager.LayoutParams ?: return@mapNotNull null
                            val title = root.context.getString(MobileR.string.mobile_overlay_controls_window)
                            if (root.isShown && params.type in types &&
                                params.title == title
                            ) {
                                root.createAccessibilityNodeInfo().windowId to params.type
                            } else {
                                null
                            }
                        }.singleOrNull()
            }
            return result
        }

        private fun actionRoot(
            window: Int,
            action: Int,
        ): AccessibilityNodeInfo? =
            automation.windows.singleOrNull { it.id == window }?.root?.takeIf { root ->
                root
                    .findAccessibilityNodeInfosByText(
                        app.getString(action),
                    ).any { it.isVisibleToUser && it.isClickable }
            }

        private suspend fun decide() {
            val expectedTarget = if (network) origin else reference
            val action = if (approve) MobileR.string.mobile_overlay_approve else MobileR.string.mobile_overlay_deny
            val identity =
                withTimeout(20_000) {
                    var found = nativeWindow()
                    while (found == null) {
                        delay(100)
                        found = nativeWindow()
                    }
                    found
                }
            val root =
                withTimeout(10_000) {
                    var candidate = actionRoot(identity.first, action)
                    while (candidate == null) {
                        delay(100)
                        candidate = actionRoot(identity.first, action)
                    }
                    candidate
                }

            fun node(text: String) =
                root.findAccessibilityNodeInfosByText(text).firstOrNull {
                    it.windowId == identity.first && it.packageName == app.packageName && it.isVisibleToUser
                }
            val hasTarget = node(expectedTarget) != null
            val hasImpact = node(app.getString(ConversationR.string.approval_expected_impact)) != null
            val hasControl = node(app.getString(MobileR.string.mobile_overlay_take_over)) != null
            evidence(
                "native=true type=${identity.second} sameWindow=$hasControl " +
                    "firstScreenTarget=$hasTarget firstScreenImpact=$hasImpact",
            )
            check(hasTarget && hasImpact && hasControl)
            val button = requireNotNull(node(app.getString(action)))
            check(button.isEnabled && button.isClickable && button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }

        private fun verify(
            turn: String,
            approval: ApprovalEntity,
        ) {
            val expected = if (network) marker else digest(marker)
            val decided = c.storage.approvals.resolve(approval.id)
            check(decided.decision == if (approve) "APPROVED" else "DENIED")
            check((decided.consumedAt != null) == approve)
            val result = requireNotNull(c.storage.toolResults.byToolCall(approval.toolCallId))
            val content =
                c.storage.toolResults
                    .readContent(result)
                    .orEmpty()
            val effect = if (network) rpc.get() == 1 else target.isFile && target.readText() == marker
            val noEffect = rpc.get() == 0 && !target.exists()
            val answer = liveResourceAnswer(c, session, turn)
            val consumed =
                if (approve) {
                    answer.contains(
                        expected,
                    )
                } else {
                    answer.contains("APPROVAL_DENIED", ignoreCase = true)
                }
            evidence(
                "tool=$tool floating=true decision=${decided.decision} status=${result.status} " +
                    "verified=${result.verified} resultSha256=${digest(content)} " +
                    "effect=$effect absent=$noEffect rpc=${rpc.get()} consumed=$consumed",
            )
            check(if (approve) effect && result.verified else noEffect)
            check(consumed)
        }

        suspend fun restore() {
            stopAndJoinOwnedVisualCase(c, session)
            c.pluginService.catalog.select(session, plugin.id, false)
            c.pluginService.setEnabled(plugin.id, plugin.enabled)
            lines.setLines(MobileUseGrantStore.CONFIG_KEY, scope)
            lines.setLines(MobileUseGrantStore.EXECUTION_KEY, execution)
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
            backend.close()
            if (network) c.mcpService.delete(serverId)
            if (scopeOwned) c.lanScopeStore.remove(origin)
            server.close()
        }
    }
}
