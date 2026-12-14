package com.hilex.app.eval

import android.app.UiAutomation
import android.os.SystemClock
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.internal.PrefsLineStore
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.test.requireSessionApproval
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.AutomationServiceState
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.tools.framework.ToolDispatchRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class AndroidWorldApi33BrowserSafeEvidenceDeviceTest {
    @Test
    fun executeOfficialGoal() = runAndroidWorldGoal()

    @Test
    fun legacyTwoPackageGrantCoversMarkorAndIsRestored() =
        runBlocking {
            val args = android.os.Bundle(InstrumentationRegistry.getArguments())
            assumeTrue(args.getString("helix.androidWorldScopeRegression") == "true")
            args.putString(
                "runId",
                java.util.UUID
                    .randomUUID()
                    .toString(),
            )
            args.putString("caseId", "scope")
            args.putString("task", "ScopeRegression")
            args.putString("attempt", "1")
            AndroidWorldGoalRun(args).verifyLegacyScopeRoundTrip()
        }
}

internal fun runAndroidWorldGoal() =
    runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("helix.androidWorld") == "true")
        AndroidWorldGoalRun(args).execute()
    }

/** Runs the supplied goal. The host owns task initialization and the independent oracle. */
private class AndroidWorldGoalRun(
    private val args: android.os.Bundle,
) {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer

    private fun identity(name: String): String =
        requireNotNull(args.getString(name)).also {
            require(it.matches(Regex("[A-Za-z0-9_-]{1,120}"))) { "Invalid $name" }
        }

    private val runId = identity("runId")
    private val caseId = identity("caseId")
    private val task = identity("task")
    private val fullAccess = args.getString("helix.androidWorldFullAccess")?.toBooleanStrict() ?: true
    private var allApplications: Boolean? = null
    private var effectivePermissionMode: String? = null
    private var originalSessionPermission: SessionPermissionConfig? = null
    private val attempt = requireNotNull(args.getString("attempt")).toInt().also { require(it > 0) }
    private val destination = File(app.filesDir, "androidworld/$runId/$caseId/attempt-$attempt.json")

    init {
        check(!destination.exists()) { "Attempt evidence already exists; never overwrite or reuse it" }
    }

    private val progressDestination = File(destination.parentFile, "attempt-$attempt.progress.json")

    init {
        check(!progressDestination.exists()) { "Attempt progress already exists; never reuse it" }
        val parent = requireNotNull(destination.parentFile)
        check(parent.mkdirs() || parent.isDirectory)
        check(File(parent, "attempt-$attempt.started").createNewFile()) { "Attempt already claimed; never replay it" }
    }

    private val previousSession = container.chatService.screen.value.openSessionId
    private val previous = container.chatService.runControl.value
    private val started = SystemClock.elapsedRealtime()
    private val model = BuiltInModel.MODEL_ID
    private val endpoint = BuiltInModel.API_ROOT
    private var goal: String? = null
    private var session: String? = null
    private var submissionStarted = false
    private var turnId: String? = null
    private var pluginId: String? = null
    private var originallyEnabled = false
    private var originallySelected = false
    private val requestId =
        java.util.UUID
            .randomUUID()
            .toString()
    private var failure: String? = null
    private var failureStackTrace: String? = null
    private var caughtFailure: Exception? = null
    private var failureDiagnosticTruncated = false
    private var failureStage: String? = null
    private var stage = "input_validation"
    private var status = "ERROR"
    private var observedTurnState: String? = null
    private val cleanupErrors = mutableListOf<String>()
    private var exposed = JsonObject(emptyMap())
    private var packages = emptySet<String>()
    private var automation: UiAutomation? = null
    private var servicesToRestore: String? = null
    private var serviceRestarted = false
    private val evidenceErrors = mutableListOf<String>()

    private val catalog get() = container.pluginService.catalog

    private fun recordProgress(
        state: String,
        error: Exception? = caughtFailure,
    ) {
        try {
            val progress =
                buildJsonObject {
                    put("runId", runId)
                    put("caseId", caseId)
                    put("task", task)
                    put("attempt", attempt)
                    put("stage", stage)
                    put("state", state)
                    put("status", status)
                    put("failureStage", failureStage)
                    put("elapsedMs", SystemClock.elapsedRealtime() - started)
                    put("exceptionType", error?.javaClass?.name)
                    put("message", error?.let(BrowserBoundedFailureEvidence::message))
                    put("messageLimitChars", BrowserBoundedFailureEvidence.MESSAGE_LIMIT)
                }
            AndroidWorldEvidenceFile.publish(
                progressDestination,
                progress.toString(),
                BrowserBoundedFailureEvidence.PROGRESS_LIMIT_BYTES,
            )
        } catch (journalError: Exception) {
            if (evidenceErrors.size < 8) evidenceErrors += "progress: ${journalError.javaClass.name}"
        }
    }

    private fun recordStage(value: String) {
        stage = value
        recordProgress("RUNNING")
    }

    suspend fun execute() {
        var cleanupCancellation: CancellationException? = null
        recordProgress("RUNNING")
        try {
            runAttempt()
        } catch (cancelled: CancellationException) {
            recordFailure(cancelled)
            throw cancelled
        } catch (error: Exception) {
            recordFailure(error)
        } finally {
            try {
                cleanUpAttempt()
            } catch (cancelled: CancellationException) {
                status = "ERROR"
                cleanupErrors += "cleanup cancelled: ${BrowserBoundedFailureEvidence.summary(cancelled)}"
                cleanupCancellation = cancelled
            } catch (cleanupError: Exception) {
                status = "ERROR"
                cleanupErrors += "cleanup orchestration: ${BrowserBoundedFailureEvidence.summary(cleanupError)}"
            } finally {
                publishAttempt()
            }
        }
        cleanupCancellation?.let { throw it }
        check(status == "EXECUTED" && failure == null && cleanupErrors.isEmpty() && evidenceErrors.isEmpty()) {
            "${failure.orEmpty()}; cleanup: $cleanupErrors"
        }
    }

    private fun recordFailure(error: Exception) {
        caughtFailure = error
        failureStage = stage
        status = if (error.message.orEmpty().startsWith("BLOCKED:")) "BLOCKED" else "ERROR"
        recordProgress(status, error)
        failure = BrowserBoundedFailureEvidence.summary(error)
    }

    private suspend fun runAttempt() {
        validateInput()
        validateEmulator()
        reconnectAccessibility()
        createSession()
        prepareScope()
        selectPlugin()
        configureSession()
        submitTask()
    }

    private fun validateInput() {
        goal =
            String(Base64.decode(requireNotNull(args.getString("goalBase64")), Base64.NO_WRAP), Charsets.UTF_8)
        val goal = requireNotNull(goal)
        require(goal.isNotBlank()) { "Empty task goal" }
        check(
            android.os.Build.FINGERPRINT
                .contains("generic") ||
                android.os.Build.MODEL
                    .contains("sdk_gphone"),
        ) {
            "BLOCKED: fixture is emulator-only"
        }
        check(
            container.storage.turns
                .listActive()
                .isEmpty(),
        ) { "BLOCKED: unrelated active turns" }
        check(container.profileStore.profile == SafetyProfile.ADVANCED) { "BLOCKED: Advanced profile required" }
    }

    private fun validateEmulator(allowDaily: Boolean = false) {
        recordStage("isolated_emulator_validation")
        val expectedAvd = requireNotNull(args.getString("avdName"))
        require(
            expectedAvd.matches(
                Regex("Helix_Benchmark_[A-Za-z0-9_]+"),
            ) || (allowDaily && expectedAvd in setOf("Helix_API_33", "Helix_API_36")),
        )
        val ui =
            InstrumentationRegistry
                .getInstrumentation()
                .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        automation = ui
        check(readShell(ui, "getprop ro.boot.qemu.avd_name").trim() == expectedAvd) {
            "BLOCKED: only the designated isolated benchmark AVD is permitted"
        }
    }

    private fun reconnectAccessibility() {
        val ui = requireNotNull(automation)
        recordStage("accessibility_reconnection")
        val center = AutomationPermissionCenter(app)
        val component = "${app.packageName}/com.hilex.extensions.mobileuse.automation.HelixAccessibilityService"
        val services = readShell(ui, "settings get secure enabled_accessibility_services").trim()
        check(
            component in
                serviceComponents(
                    services
                        .takeUnless {
                            it == "null"
                        }.orEmpty(),
                ),
        ) { "BLOCKED: Helix Accessibility was not already granted" }
        check(readShell(ui, "settings get secure accessibility_enabled").trim() == "1") {
            "BLOCKED: Accessibility was not already enabled"
        }
        // Instrumentation restarts the app process. Allow the already-granted
        // service to bind before considering a scoped reconnect.
        val initialBindDeadline = SystemClock.elapsedRealtime() + 5_000
        while (center.serviceState() != AutomationServiceState.CONNECTED &&
            SystemClock.elapsedRealtime() < initialBindDeadline
        ) {
            SystemClock.sleep(100)
        }
        reconnectGrantedService(ui, center, component, services)
    }

    private val lines = PrefsLineStore(app, "helix-mobile-use", synchronous = true)
    private val grants = androidWorldGrantStore(app, lines)
    private val scopeKeys = listOf(MobileUseGrantStore.CONFIG_KEY, MobileUseGrantStore.EXECUTION_KEY)
    private var originalScope: Map<String, List<String>>? = null
    private var preparedScope: Map<String, List<String>>? = null

    private fun prepareScope() {
        recordStage("whole_phone_configuration")
        originalScope = scopeKeys.associateWith(lines::lines)
        try {
            grants.prepareAndroidWorldScope()
        } finally {
            preparedScope = scopeKeys.associateWith(lines::lines)
        }
    }

    private fun verifyScope(owned: String) {
        recordStage("session_grant_verification")
        val grant = checkNotNull(grants.find(owned)) { "BLOCKED: selected session has no Mobile Use grant" }
        packages = grant.scope.allowedPackages
        allApplications = grant.scope.allApplications
        check(
            grant.scope.allApplications && grant.shareScreens,
        ) {
            "BLOCKED: selected session did not receive the prepared whole-phone grant"
        }
    }

    /** No model call: exercise the real goal setup and cleanup around a read-only app-directory query. */
    suspend fun verifyLegacyScopeRoundTrip() {
        require(fullAccess) { "Scope regression requires helix.androidWorldFullAccess=true" }
        validateEmulator(allowDaily = true)
        check(
            container.storage.turns
                .listActive()
                .isEmpty(),
        ) { "Unrelated turns must settle before setup" }
        val beforeTest = scopeKeys.associateWith(lines::lines)
        val legacyPackages = setOf("com.android.chrome", "com.google.android.documentsui")
        val markor = "net.gsantner.markor"
        try {
            reconnectAccessibility()
            grants.configureExecution(background = false, allowMoveFromMain = false)
            val legacy = grants.configureGlobal(legacyPackages, wholePhone = false, shareScreens = false)
            check(legacy.scope.allowedPackages == legacyPackages && !legacy.scope.permitsPackage(markor))
            val legacyRecords = scopeKeys.associateWith(lines::lines)
            try {
                val owned = "androidworld-scope-$runId"
                // A directory dispatch needs a durable session, not a model recipient or a provider probe.
                container.storage.sessions.create(
                    owned,
                    "AndroidWorld scope regression",
                    null,
                    null,
                    System.currentTimeMillis(),
                )
                session = owned
                setSessionPermission(owned)
                val effectiveMode =
                    container.storage.sessionPermissionConfigs
                        .forSession(owned)
                        ?.mode
                check(effectiveMode == SessionPermissionMode.FULL_ACCESS)
                prepareScope()
                selectPlugin()
                verifyScope(owned)
                check(allApplications == true && requireNotNull(grants.find(owned)).scope.permitsPackage(markor))
                verifyAppDirectory(owned, markor)
            } finally {
                cleanUpAttempt()
            }
            check(cleanupErrors.isEmpty()) { cleanupErrors.joinToString() }
            check(scopeKeys.associateWith(lines::lines) == legacyRecords && grants.globalConfiguration() == legacy) {
                "Benchmark cleanup did not restore the original two-package grant and execution settings"
            }
        } finally {
            try {
                beforeTest.forEach { (key, value) -> lines.setLines(key, value) }
                check(scopeKeys.associateWith(lines::lines) == beforeTest)
            } finally {
                session?.let { container.storage.deleteSessionPermanently(it) }
            }
        }
    }

    private fun verifyAppDirectory(
        owned: String,
        expectedPackage: String,
    ) {
        val installed =
            readShell(requireNotNull(automation), "pm path $expectedPackage")
                .lineSequence()
                .any { it.startsWith("package:") }
        if (args.getString("helix.androidWorldRequireMarkor")?.toBooleanStrict() == true) {
            check(installed) { "BLOCKED: Markor is not installed on the designated emulator" }
        }
        val fixtureTurn = container.storage.turns.start("$owned-directory", owned, System.currentTimeMillis())
        val result =
            container.toolPipeline.dispatcher.dispatch(
                ToolDispatchRequest(
                    toolCallId = "$owned-apps",
                    turnId = fixtureTurn.id,
                    sessionId = owned,
                    toolName = ToolName("mobile_apps"),
                    toolVersion = requireNotNull(container.toolPipeline.resolveLatest("mobile_apps")).version,
                    args = buildJsonObject { put("query", expectedPackage) },
                    mode = AgentMode.ACT,
                    profile = container.profileStore.profile,
                    executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                    dataOrigin = DataOrigin.WORKSPACE,
                    scope = requireNotNull(grants.find(owned)).scope,
                    uiToken = "chat:${fixtureTurn.id}",
                ),
            )
        check(result is ToolDispatchOutcome.Succeeded) { "mobile_apps did not succeed: $result" }
        check(!result.result.truncated) { "mobile_apps response was truncated" }
        val listing = Json.parseToJsonElement(result.result.payload).jsonObject
        check(
            listing.getValue("status").jsonPrimitive.content == "listed" &&
                listing.getValue("truncated").jsonPrimitive.content == "false",
        ) {
            "mobile_apps did not list the session directory: $listing"
        }
        val returned =
            listing.getValue("apps").jsonArray.any {
                it.jsonObject
                    .getValue("package")
                    .jsonPrimitive.content == expectedPackage
            }
        check(!installed || returned) { "mobile_apps omitted installed Markor from the selected whole-phone session" }
    }

    private suspend fun createSession() {
        recordStage("provider_selection")
        val provider = builtInEvaluationProvider()
        recordStage("provider_connection_test")
        val probe = container.providerService.runConnectionTest(provider)
        check(probe is com.hilex.provider.api.ProbeOutcome.Ok) { "Provider connection failed: $probe" }
        createOwnedSession(provider)
    }

    private suspend fun createOwnedSession(provider: String) {
        recordStage("session_creation")
        session = container.chatService.createSession("AndroidWorld-$caseId-$attempt", provider, model)
        setSessionPermission(requireNotNull(session))
    }

    private fun setSessionPermission(session: String) {
        originalSessionPermission = container.storage.sessionPermissionConfigs.forSession(session)
        if (fullAccess) {
            container.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
        } else {
            container.storage.requireSessionApproval(session)
        }
    }

    private suspend fun selectPlugin() {
        val session = requireNotNull(session)
        recordStage("plugin_selection")
        val plugin = container.pluginService.list().single { it.native?.pluginId == "mobile-use" }
        originallyEnabled = plugin.enabled
        originallySelected = plugin.id in catalog.selected(session)
        pluginId = plugin.id
        container.pluginService.selectFromUser(session, plugin.id, true)
    }

    private suspend fun configureSession() {
        val session = requireNotNull(session)
        effectivePermissionMode =
            container.storage.sessionPermissionConfigs
                .forSession(session)
                ?.mode
                ?.name
        val expectedMode =
            if (fullAccess) SessionPermissionMode.FULL_ACCESS else SessionPermissionMode.APPROVAL_REQUIRED
        check(effectivePermissionMode == expectedMode.name)
        recordStage("session_projection_and_configuration")
        container.chatService.openTestSessionControl(
            session,
            AgentMode.ACT,
            com.hilex.core.agent.TurnBudgetBounds
                .validate(TurnBudgets(maxOutputTokens = 4096)),
        )
    }

    private suspend fun submitTask() {
        val session = requireNotNull(session)
        recordStage("tool_exposure_capture")
        exposed = exposedEvaluationTools(container, AgentMode.ACT)
        verifyScope(session)
        recordStage("message_submission")
        submissionStarted = true
        val request = ChatSubmission(session, 0, requestId, requireNotNull(goal))
        var outcome =
            container.chatService
                .sendSubmission(request)
                .await()
                .outcome
        while (outcome is ChatSubmissionOutcome.Enqueued) {
            delay(100)
            outcome = container.chatService.acceptedComposerReceipt(request)?.outcome ?: outcome
        }
        if (outcome !is ChatSubmissionOutcome.Accepted) {
            submissionStarted = false
            error("BLOCKED: benchmark goal was not admitted: $outcome")
        }
        val acceptedTurn = outcome.turnId
        turnId = acceptedTurn
        recordStage("await_terminal")
        while (true) {
            val turn = container.storage.turns.find(acceptedTurn)
            if (turn != null && TurnState.valueOf(turn.state).isTerminal) {
                status = "EXECUTED"
                return
            }
            delay(100)
        }
    }

    private fun reconnectGrantedService(
        ui: UiAutomation,
        center: AutomationPermissionCenter,
        component: String,
        services: String,
    ) {
        if (center.serviceState() != AutomationServiceState.CONNECTED) {
            servicesToRestore = services
            serviceRestarted = true
            val remaining = services.split(':').filter { it != component }.joinToString(":")
            try {
                writeServices(ui, remaining)
                GrantedAccessibilityReconnect.awaitRemoved(
                    app,
                    component,
                ) { readShell(ui, "dumpsys accessibility") }
            } finally {
                writeServices(ui, services)
                readShell(ui, "settings put secure accessibility_enabled 1")
                servicesToRestore = null
            }
        }
        val connectDeadline = SystemClock.elapsedRealtime() + 15_000
        while (center.serviceState() != AutomationServiceState.CONNECTED &&
            SystemClock.elapsedRealtime() < connectDeadline
        ) {
            SystemClock.sleep(100)
        }
        check(center.serviceState() == AutomationServiceState.CONNECTED) {
            "BLOCKED: preauthorized Accessibility did not reconnect; " +
                "enabled=${readShell(ui, "settings get secure accessibility_enabled").trim()}; " +
                "framework=${readShell(ui, "dumpsys accessibility").take(12_000)}"
        }
    }

    private suspend fun cleanup(
        name: String,
        action: suspend () -> Unit,
    ) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            cleanupErrors += "$name: ${BrowserBoundedFailureEvidence.summary(error)}"
        }
    }

    private suspend fun cleanUpAttempt() {
        recordProgress("CLEANUP_STARTED")
        observedTurnState = turnId?.let(container.storage.turns::find)?.state
        session?.let { owned ->
            val engine = requireNotNull(container.turnEngine)
            val state = observedTurnState?.let(TurnState::valueOf)
            if (state?.isTerminal == true) {
                container.storage.turns.listBySession(owned).forEach { turn ->
                    engine.liveExecution
                        .byTurn(turn.id)
                        ?.job
                        ?.join()
                }
            }
            if ((state?.isTerminal == true || !submissionStarted) && !engine.liveExecution.hasActive(owned)) {
                restoreOwnedSession(owned)
            }
        }
        cleanup("restore preauthorized accessibility list") {
            servicesToRestore?.let { services ->
                writeServices(requireNotNull(automation), services)
            }
        }
    }

    private suspend fun restoreOwnedSession(owned: String) {
        originalScope?.let { original ->
            cleanup("restore original Mobile Use configuration") {
                check(scopeKeys.associateWith(lines::lines) == preparedScope) {
                    "Mobile Use configuration changed concurrently; restoration refused"
                }
                original.forEach { (key, value) -> lines.setLines(key, value) }
                check(scopeKeys.associateWith(lines::lines) == original) { "Mobile Use configuration was not restored" }
            }
        }
        originalSessionPermission?.let { original ->
            cleanup("restore owned session permission mode") {
                container.sessionPermissionEdit.saveSessionConfig(
                    owned,
                    original,
                    System.currentTimeMillis(),
                )
            }
        }
        pluginId?.let { id ->
            cleanup("restore owned session plugin selection") {
                if ((id in catalog.selected(owned)) != originallySelected) {
                    container.pluginService.selectFromUser(owned, id, originallySelected)
                }
            }
            cleanup("restore plugin availability") {
                if (container.pluginService
                        .list()
                        .single { it.id == id }
                        .enabled != originallyEnabled
                ) {
                    container.pluginService.setEnabled(id, originallyEnabled)
                }
            }
        }
        restoreProjection(owned)
    }

    private suspend fun restoreProjection(owned: String) {
        cleanup("restore session") {
            if (container.chatService.screen.value.openSessionId == owned) {
                container.chatService.closeSession()
                previousSession?.let { container.chatService.openSession(it) }
                container.chatService.setMode(previous.mode)
                container.chatService.setTurnBudgets(previous.budgets)
            } else {
                check(container.chatService.screen.value.openSessionId == previousSession) {
                    "Session changed concurrently; not overwritten"
                }
            }
        }
    }

    private fun publishAttempt() {
        recordProgress("CLEANUP_FINISHED")
        caughtFailure?.let { originalFailure ->
            try {
                val diagnostic = BrowserBoundedFailureEvidence.diagnostic(originalFailure)
                failureStackTrace = diagnostic.text
                failureDiagnosticTruncated = diagnostic.truncated
            } catch (diagnosticError: Exception) {
                evidenceErrors += "diagnostic: ${diagnosticError.javaClass.name}"
            }
        }
        if (evidenceErrors.isNotEmpty()) {
            status = "ERROR"
            if (failure == null) failure = "Attempt evidence capture failed"
        }
        val turn = turnId?.let(container.storage.turns::find)
        val calls = turn?.let { container.storage.toolCalls.listByTurn(it.id) }.orEmpty()
        val evidence =
            buildJsonObject {
                identityEvidence(turn)
                policyEvidence()
                approvalEvidence(calls)
                resultEvidence(calls)
            }
        AndroidWorldEvidenceFile.publish(destination, evidence.toString())
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.identityEvidence(
        turn: com.hilex.core.storage.entity.TurnEntity?,
    ) {
        put("runId", runId)
        put("avdName", args.getString("avdName"))
        put("preauthorizedServiceRestarted", serviceRestarted)
        put("caseId", caseId)
        put("task", task)
        put("attempt", attempt)
        put("goal", goal)
        put("providerId", BuiltInModel.PROVIDER_ID)
        put("model", model)
        put("endpoint", endpoint)
        put("sessionId", session)
        put("requestId", requestId)
        put("turnId", turn?.id)
        put("status", status)
        put("failure", failure)
        put("failureStage", failureStage)
        put("failureStackTrace", failureStackTrace)
        put("failureDiagnosticTruncated", failureDiagnosticTruncated)
        put("failureDiagnosticLimitBytes", BrowserBoundedFailureEvidence.DIAGNOSTIC_LIMIT_BYTES)
        put("evidenceErrors", JsonArray(evidenceErrors.map(::JsonPrimitive)))
        put("cleanupErrors", JsonArray(cleanupErrors.map(::JsonPrimitive)))
        put("turnState", observedTurnState)
        put("settledTurnState", turn?.state)
        put("errorCode", turn?.errorCode)
        put("elapsedMs", SystemClock.elapsedRealtime() - started)
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.policyEvidence() {
        put("toolVersions", exposed)
        put("packages", JsonArray(packages.sorted().map(::JsonPrimitive)))
        put("allApplications", allApplications)
        put("uiAssistanceEnabled", false)
        put("testOnlyExecutionGuard", false)
        put("fullAccessRequested", fullAccess)
        put("effectiveSessionPermissionMode", effectivePermissionMode)
        put(
            "finalSessionPermissionMode",
            session?.let {
                container.storage.sessionPermissionConfigs
                    .forSession(it)
                    ?.mode
                    ?.name
            },
        )
        put("approvalPolicy", "Product session policy; decisions require real authorization")
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.approvalEvidence(calls: List<ToolCallEntity>) {
        put(
            "approvalRequests",
            JsonArray(
                calls.mapNotNull { call ->
                    container.storage.approvals.byToolCall(call.callId)?.let { approval ->
                        buildJsonObject {
                            put("approvalId", approval.id)
                            put("callId", call.callId)
                            put("decision", approval.decision)
                            put("decidedAt", approval.decidedAt)
                            put("consumedAt", approval.consumedAt)
                        }
                    }
                },
            ),
        )
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.resultEvidence(calls: List<ToolCallEntity>) {
        put("maxOutputTokens", 4096)
        put(
            "calls",
            JsonArray(
                calls.map { call ->
                    val result = container.storage.toolResults.byToolCall(call.callId)
                    buildJsonObject {
                        put("name", call.name)
                        put("args", call.argsJson)
                        put("state", call.state)
                        put("resultStatus", result?.status)
                        put("resultSummary", result?.summary)
                        put("result", result?.let { container.storage.toolResults.readContent(it) })
                    }
                },
            ),
        )
        put(
            "text",
            session?.let { id ->
                container.storage.messages
                    .listBySession(id)
                    .filter {
                        it.role == "ASSISTANT" &&
                            it.kind == "TEXT"
                    }.mapNotNull { container.storage.messages.readContent(it) }
                    .joinToString("\n")
            },
        )
    }

    private fun readShell(
        ui: UiAutomation,
        command: String,
    ): String =
        ui.executeShellCommand(command).use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { String(it.readBytes(), Charsets.UTF_8) }
        }

    private fun writeServices(
        ui: UiAutomation,
        services: String,
    ) {
        // UiAutomation tokenizes arguments itself; shell quote characters would become data.
        val expected = serviceComponents(services)
        val command =
            if (expected.isEmpty()) {
                "settings delete secure enabled_accessibility_services"
            } else {
                "settings put secure enabled_accessibility_services ${expected.joinToString(":")}"
            }
        readShell(ui, command)
        val current = readShell(ui, "settings get secure enabled_accessibility_services").trim()
        check(serviceComponents(current.takeUnless { it == "null" }.orEmpty()) == expected) {
            "Accessibility component grant set changed during restoration"
        }
    }

    private fun serviceComponents(services: String): Set<String> {
        if (services.isEmpty()) return emptySet()
        val components = services.split(':')
        require(components.all { it.matches(Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")) }) {
            "Invalid Accessibility component list; no settings command was issued"
        }
        return components.toSet()
    }
}

internal fun androidWorldGrantStore(
    app: HelixApplication,
    lines: PrefsLineStore,
): MobileUseGrantStore =
    MobileUseGrantStore(
        lines::lines,
        lines::setLines,
        {
            app.appContainer.pluginService.catalog
                .selectionId(it, "mobile-use")
        },
        defaultBackground = { checkNotNull(AutomationPermissionCenter(app).globalConfiguration()).backgroundDisplay },
    )

internal fun MobileUseGrantStore.prepareAndroidWorldScope() {
    configureGlobal(emptySet(), wholePhone = true, shareScreens = true)
    check(globalConfiguration()?.scope?.allApplications == true) { "Whole-phone configuration was not persisted" }
}

// BEGIN PURE BOUNDED FAILURE EVIDENCE

/** Test-only diagnostics: no Throwable rendering, recursive traversal, or unbounded output. */
internal object BrowserBoundedFailureEvidence {
    const val MESSAGE_LIMIT = 1024
    const val PROGRESS_LIMIT_BYTES = 16_384
    const val DIAGNOSTIC_LIMIT_BYTES = 8192
    const val FRAME_LIMIT = 24
    const val CAUSE_LIMIT = 4
    private const val FIELD_LIMIT = 256
    private const val TRUNCATED = "[truncated]"
    private val secretField =
        Regex(
            """(?i)(authorization|proxy-authorization|api[_-]?key|access[_-]?token|""" +
                """refresh[_-]?token|password|secret)""" +
                """[\"']?\s*[:=]\s*(?:\"[^\"]*(?:\"|$)|'[^']*(?:'|$)|""" +
                """(?:bearer|basic)\s+[^\s,;\"']+|[^\s,;\"']+)""",
        )
    private val bearer = Regex("""(?i)bearer\s+[^\s,;\"']+""")
    private val userInfo = Regex("""(?i)(https?://)[^/\s@]+@""")

    data class Diagnostic(
        val text: String,
        val truncated: Boolean,
    )

    fun message(error: Throwable): String {
        val raw = error.message.orEmpty()
        val prefix = raw.take(MESSAGE_LIMIT)
        val redacted =
            userInfo.replace(
                bearer.replace(secretField.replace(prefix) { "${it.groupValues[1]}=[redacted]" }, "Bearer [redacted]"),
                "$1[redacted]@",
            )
        return if (raw.length > MESSAGE_LIMIT || redacted.length > MESSAGE_LIMIT) {
            redacted.take(MESSAGE_LIMIT - TRUNCATED.length) + TRUNCATED
        } else {
            redacted
        }
    }

    fun summary(error: Throwable): String = "${error.javaClass.name.take(FIELD_LIMIT)}: ${message(error)}"

    fun diagnostic(error: Throwable): Diagnostic {
        val output = ByteLimitedText(DIAGNOSTIC_LIMIT_BYTES)
        val seen = java.util.IdentityHashMap<Throwable, Boolean>()
        var current: Throwable? = error
        var causes = 0
        var omitted = false
        while (current != null && causes < CAUSE_LIMIT && !output.full) {
            val node = current
            if (seen.put(node, true) != null) {
                output.append("[cause cycle omitted]\n")
                omitted = true
                break
            }
            if (causes > 0) output.append("Caused by: ")
            output.append(summary(node))
            output.append("\n")
            if (appendFrames(output, node)) omitted = true
            if (node.suppressed.isNotEmpty()) {
                output.append("[suppressed exceptions omitted]\n")
                omitted = true
            }
            if (messageWasTruncated(node)) omitted = true
            causes += 1
            current = node.cause
        }
        if (current != null) omitted = true
        return Diagnostic(output.text(), omitted || output.full)
    }

    private fun messageWasTruncated(node: Throwable): Boolean =
        node.message.orEmpty().length > MESSAGE_LIMIT || message(node).endsWith(TRUNCATED)

    private fun appendFrames(
        output: ByteLimitedText,
        node: Throwable,
    ): Boolean {
        val frames = node.stackTrace
        var omitted = frames.size > FRAME_LIMIT
        for (index in 0 until minOf(frames.size, FRAME_LIMIT)) {
            val frame = frames[index]
            if (frameFieldWasTruncated(frame)) omitted = true
            output.append(" at ")
            output.append(frame.className.take(FIELD_LIMIT))
            output.append(".")
            output.append(frame.methodName.take(FIELD_LIMIT))
            output.append("(")
            output.append(frame.fileName.orEmpty().take(FIELD_LIMIT))
            output.append(":${frame.lineNumber})\n")
            if (output.full) break
        }
        return omitted
    }

    private fun frameFieldWasTruncated(frame: StackTraceElement): Boolean =
        frame.className.length > FIELD_LIMIT || frame.methodName.length > FIELD_LIMIT ||
            frame.fileName.orEmpty().length > FIELD_LIMIT

    private class ByteLimitedText(
        private val limit: Int,
    ) {
        private val builder = StringBuilder(limit)
        private var bytes = 0
        var full = false
            private set

        fun append(value: String) {
            var offset = 0
            while (offset < value.length && !full) {
                val codePoint = Character.codePointAt(value, offset)
                val width =
                    when {
                        codePoint <= 0x7f -> 1
                        codePoint <= 0x7ff -> 2
                        codePoint <= 0xffff -> 3
                        else -> 4
                    }
                if (bytes + width > limit) {
                    full = true
                    break
                }
                val next = offset + Character.charCount(codePoint)
                builder.append(value, offset, next)
                bytes += width
                offset = next
            }
        }

        fun text(): String = builder.toString()
    }
}
// END PURE BOUNDED FAILURE EVIDENCE
