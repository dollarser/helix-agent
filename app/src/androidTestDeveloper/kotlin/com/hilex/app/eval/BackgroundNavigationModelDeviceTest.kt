package com.hilex.app.eval

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.automation.AutomationModule
import com.hilex.app.internal.PrefsLineStore
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.submitLiveTestMessage
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.automation.AutomationDeviceOperation
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.backend.RootAutomationBackend
import com.hilex.extensions.mobileuse.automation.backend.ShizukuAutomationBackend
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.tools.deviceaccess.DeviceAccess
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class BackgroundNavigationModelDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer
    private val evidence = JSONObject()

    @Test
    @Suppress("LongMethod") // Keep the owned fixture, original settings, and their restoration in one lifetime.
    fun chromeUrlAndSourceSettingsOnOriginalDisplay(): Unit =
        runBlocking {
            verifyTestTarget()
            app.runtimeRecoveryReady.await()
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty(),
            )
            val mode = appOp()
            val prior = c.chatService.screen.value.openSessionId
            val control = c.chatService.runControl.value
            val selection = MobileUseEvaluationSelection(app)
            val center =
                AutomationPermissionCenter(
                    app,
                    ShizukuAutomationBackend(app),
                    RootAutomationBackend { DeviceAccess.root("mobile-use") },
                    adb = { AutomationModule.computerAdbBackend },
                )
            val lines = PrefsLineStore(app, "helix-mobile-use", synchronous = true)
            val originalScope = lines.lines(MobileUseGrantStore.CONFIG_KEY)
            val originalRoute = lines.lines(MobileUseGrantStore.EXECUTION_KEY)
            val plugin = c.pluginService.list().single { it.native?.pluginId == "mobile-use" }
            val session =
                c.chatService.createSession(
                    "Background navigation acceptance",
                    builtInEvaluationProvider(),
                    BuiltInModel.MODEL_ID,
                )
            evidence.put("session", session).put("appOpBefore", mode)
            try {
                val store = MobileUseGrantStore(lines::lines, lines::setLines, { null })
                store.configureExecution(true, store.executionSettings().second)
                c.pluginService.setEnabled(plugin.id, true)
                awaitShizuku(center)
                selection.select(session, emptySet(), wholePhone = true)
                evidence.put("scope", "wholePhone")
                val permission = SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS)
                c.sessionPermissionEdit.saveSessionConfig(session, permission, System.currentTimeMillis())
                c.chatService.openTestSessionControl(session, AgentMode.ACT)
                val display = originalChromeDisplay(center, session)
                val urlFailure =
                    try {
                        ChromeStartDocument().use { page -> verifyUrl(session, display, page) }
                        null
                    } catch (failure: Exception) {
                        evidence.put("urlFailure", failure.toString())
                        if (c.storage.turns
                                .listActive()
                                .isNotEmpty() || appOp() != mode
                        ) {
                            throw failure
                        }
                        failure
                    }
                verifySettings(session, display, mode)
                if (urlFailure != null) throw urlFailure
            } finally {
                finishOwnedCase(c.storage, c.chatService, session, {}, {
                    val after = appOp()
                    evidence.put("appOpAfter", after)
                    File(app.filesDir, "validation/emulator-acceptance/navigation-$session.json").apply {
                        parentFile!!.mkdirs()
                        writeText(evidence.toString(2))
                    }
                    check(mode == after) { "Chrome AppOp changed: $mode -> $after" }
                }, { stopped ->
                    if (stopped) {
                        selection.close()
                        c.pluginService.setEnabled(plugin.id, plugin.enabled)
                        check(lines.lines(MobileUseGrantStore.CONFIG_KEY) == originalScope)
                        check(lines.lines(MobileUseGrantStore.EXECUTION_KEY) == originalRoute)
                        c.chatService.setMode(control.mode)
                        if (prior == null) c.chatService.closeSession() else c.chatService.openSession(prior)
                    }
                })
            }
        }

    private fun verifyTestTarget() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.containsKey("helixBackgroundNavigation"))
        require(args.getString("helixBackgroundNavigation") == "true" && args.getString("helixRealModel") == "true")
        check(Build.VERSION.SDK_INT == 36 && shell("getprop ro.boot.qemu.avd_name").trim() == "Helix_API_36")
    }

    private fun awaitShizuku(center: AutomationPermissionCenter) {
        val ready = SystemClock.elapsedRealtime() + 20_000
        while (center.preferredBackend(AutomationDeviceOperation.SNAPSHOT)?.name != "SHIZUKU" &&
            SystemClock.elapsedRealtime() < ready
        ) {
            SystemClock.sleep(100)
        }
        check(center.preferredBackend(AutomationDeviceOperation.SNAPSHOT)?.name == "SHIZUKU") {
            "Shizuku is not ready before plugin selection"
        }
    }

    private suspend fun originalChromeDisplay(
        center: AutomationPermissionCenter,
        session: String,
    ): Int {
        check(center.conversationGrant(session)?.scope?.allApplications == true)
        val backend = center.preferredBackend(AutomationDeviceOperation.SNAPSHOT)?.name
        evidence.put("backgroundBackendAtBinding", backend)
        check(backend == "SHIZUKU") { "Expected Shizuku at original display binding; got $backend" }
        val initial =
            turn(
                session,
                "在后台屏打开 Chrome（com.android.chrome），核实当前显示编号、点击后端和页面节点。",
            )
        val device = initial.last { it.name == "mobile_screen" && it.args.optString("view") == "summary" }.result
        check(device.getString("clickMatchBackend") == "shizuku" && device.getBoolean("allApplications"))
        val display = device.getInt("display")
        val snapshot = initial.last { it.name == "mobile_screen" && it.args.optString("view", "tree") == "tree" }.result
        check(display > 0 && snapshot.getString("package") == CHROME)
        evidence.put("backend", snapshot.getString("backend"))
        check(snapshot.getString("backend") == "task_display")
        val baseline = tasks("baseline")
        check(baseline.any { it.display == display && it.pkg == CHROME })
        evidence.put("originalDisplay", display)
        return display
    }

    private suspend fun verifyUrl(
        session: String,
        display: Int,
        page: ChromeStartDocument,
    ) {
        var served = false
        val calls =
            turn(session, "用 device_open_url 打开 ${page.url}，核实落点的显示编号和页面节点中的正文。") {
                if (!served) served = page.serveNext()
            }
        val call = calls.single { it.name == "device_open_url" }
        check(call.args.getString("url") == page.url)
        val snapshot = afterNavigation(calls, call, display)
        val rendered =
            nodes(snapshot).any { node ->
                listOf("text", "description").any { node.optString(it) == page.marker }
            }
        evidence.put("httpGetServed", served).put("bodyVisibleOnOriginalDisplay", rendered)
        val browsers = tasks("url").filter { it.pkg == CHROME }
        val target = if (rendered) browsers.single { it.display == display } else browsers.single()
        verifyReceipt(call, display, target)
        check(served) { "Chrome did not request the unique document" }
        check(target.display != display || (rendered && snapshot.getString("package") == CHROME)) {
            "Original screen did not show the document"
        }
    }

    private suspend fun verifySettings(
        session: String,
        display: Int,
        mode: String,
    ) {
        val prompt =
            "用 device_open_settings 打开 Chrome 的安装未知应用权限页，保留开关原值。" +
                "核实后台屏的显示编号和页面节点中的开关状态。若系统转到主屏，说明后台屏实际内容。"
        // The model may leave Settings after checking the switch. Capture the task while it is visible.
        var observed: Task? = null
        val calls =
            turn(session, prompt) { turnId ->
                if (observed == null &&
                    c.storage.toolCalls.listByTurn(turnId).any {
                        it.name == "device_open_settings" && it.state == "COMPLETED"
                    }
                ) {
                    observed = settingsTask()
                }
            }
        val call = calls.single { it.name == "device_open_settings" }
        check(call.args.getString("action") == "unknown_app_sources" && call.args.getString("packageName") == CHROME)
        val target = requireNotNull(observed ?: settingsTask())
        val snapshot = afterNavigation(calls, call, display, SETTINGS.takeIf { target.display == display })
        verifyReceipt(call, display, target)
        check(call.result.getString("packageName") == CHROME)
        val settingsVisible = snapshot.getString("package") == SETTINGS
        evidence.put("settingsVisibleOnOriginalDisplay", settingsVisible)
        if (target.display == display) {
            check(settingsVisible)
            val nodes = nodes(snapshot)
            check(
                nodes.any { node ->
                    listOf("text", "description").any { node.optString(it).equals("Chrome", ignoreCase = true) }
                },
            )
            val toggle = nodes.map { it.getJSONObject("state") }.single { it.has("checked") }
            check(toggle.getBoolean("checked") == (mode == "allow"))
        } else {
            check(!settingsVisible && target.display == 0)
            if (call.result.getString("placement") == "main_display") {
                check(call.result.getString("continuation") == "user_handoff")
            }
        }
    }

    private fun verifyReceipt(
        call: Call,
        display: Int,
        target: Task,
    ) {
        val result = call.result
        check(result.getString("status") == "opened" && result.getInt("requestedDisplayId") == display)
        check(result.getString("handlerPackage") == target.pkg)
        when (result.getString("placement")) {
            "unknown" -> check(!result.has("observedDisplayId"))
            "requested_display" -> check(target.display == display && result.getInt("observedDisplayId") == display)
            "main_display" -> check(target.display == 0 && result.getInt("observedDisplayId") == 0)
            else -> error("Invalid placement: $result")
        }
    }

    private data class Call(
        val name: String,
        val args: JSONObject,
        val result: JSONObject,
    )

    private fun settingsTask(): Task? =
        tasks("settings")
            .filter {
                it.pkg == SETTINGS && "MANAGE_UNKNOWN_APP_SOURCES" in it.intent && "package:$CHROME" in it.intent
            }.let { matches -> if (matches.isEmpty()) null else matches.single() }

    private fun afterNavigation(
        calls: List<Call>,
        call: Call,
        display: Int,
        expectedPackage: String? = null,
    ): JSONObject {
        val following =
            calls.drop(calls.indexOf(call) + 1).filter {
                expectedPackage == null || it.result.optString("package") == expectedPackage
            }
        check(
            following
                .last {
                    it.name == "mobile_screen" && it.args.optString(
                        "view",
                    ) == "summary"
                }.result
                .getInt("display") ==
                display,
        )
        return following
            .last {
                it.name == "mobile_screen" && it.args.optString(
                    "view",
                    "tree",
                ) == "tree"
            }.result
            .also {
                check(it.getString("backend") == "task_display" && it.getInt("display") == display)
            }
    }

    private fun nodes(snapshot: JSONObject): List<JSONObject> {
        val array = snapshot.getJSONArray("nodes")
        return List(array.length(), array::getJSONObject)
    }

    private suspend fun turn(
        session: String,
        prompt: String,
        poll: suspend (String) -> Unit = {},
    ): List<Call> {
        requireWholePhoneForMobileModel(session)
        val turnId =
            c.chatService.submitLiveTestMessage(
                session,
                "$prompt 请提供原后台屏的概览（summary）和节点树（tree）作为核验依据。",
            )
        while (true) {
            poll(turnId)
            val turn = c.storage.turns.resolve(turnId)
            if (TurnState.valueOf(turn.state).isTerminal || turn.state == "NEEDS_REVIEW") {
                val trace = JSONArray()
                evidence.put(turn.id, trace)
                val calls =
                    c.storage.toolCalls.listByTurn(turn.id).map { call ->
                        val result =
                            c.storage.toolResults
                                .byToolCall(
                                    call.id,
                                )?.let { c.storage.toolResults.readContent(it) }
                                .orEmpty()
                        trace.put(
                            JSONObject()
                                .put(
                                    "name",
                                    call.name,
                                ).put("args", call.argsJson)
                                .put("state", call.state)
                                .put("result", result),
                        )
                        Call(
                            call.name,
                            JSONObject(call.argsJson),
                            if (result.startsWith("{")) JSONObject(result) else JSONObject(),
                        )
                    }
                check(turn.state == TurnState.COMPLETED.name) { "${turn.id}: ${turn.state} ${turn.errorCode}" }
                return calls
            }
            kotlinx.coroutines.delay(100)
        }
    }

    private data class Task(
        val display: Int,
        val pkg: String,
        val intent: String,
    )

    private fun tasks(phase: String): List<Task> {
        val dump = shell("dumpsys activity activities")
        val records = mutableListOf<Task>()
        val trace = JSONArray()
        evidence.put("${phase}Tasks", trace)
        val displays = Regex("(?m)^Display #(\\d+) ").findAll(dump).toList()
        for ((index, match) in displays.withIndex()) {
            val display = match.groupValues[1].toInt()
            val section =
                dump.substring(
                    match.range.last + 1,
                    displays.getOrNull(index + 1)?.range?.first ?: dump.length,
                )
            val lines = section.lines().map(String::trim)
            val record =
                lines
                    .firstOrNull { it.startsWith("topResumedActivity=ActivityRecord{") }
                    ?.substringAfter('=') ?: continue
            val resumed = record.substringAfter('{').substringBefore('}')
            val history = lines.indexOfFirst { it.startsWith("* Hist ") && it.endsWith(record) }
            check(history >= 0) { "Missing history for $record" }
            val intent =
                lines
                    .asSequence()
                    .drop(history + 1)
                    .takeWhile { "* Hist " !in it && "* Task{" !in it }
                    .firstOrNull { it.trimStart().startsWith("Intent {") }
                    .orEmpty()
                    .trim()
            val pkg = Regex(" u\\d+ ([^/ ]+)/").find(resumed)!!.groupValues[1]
            // API 36 Settings forwards the launch to SpaActivity, preserving the URI in its task base intent.
            val base = if (pkg == SETTINGS) baseIntent(resumed.substringAfterLast(" t").toInt()) else ""
            trace.put(
                JSONObject()
                    .put("display", display)
                    .put("activity", resumed)
                    .put("intent", intent)
                    .put("base", base),
            )
            records += Task(display, pkg, base.ifEmpty { intent })
        }
        return records
    }

    private fun baseIntent(taskId: Int): String {
        val lines = shell("dumpsys activity recents").lines().map(String::trim)
        val index = lines.indexOfFirst { it.startsWith("* Recent #") && " #$taskId " in it }
        if (index < 0) return ""
        return lines
            .asSequence()
            .drop(index + 1)
            .takeWhile { !it.startsWith("* Recent #") }
            .firstOrNull { it.startsWith("intent={") }
            .orEmpty()
    }

    private fun appOp(): String {
        val raw = shell("cmd appops get $CHROME REQUEST_INSTALL_PACKAGES").trim()
        if (raw == "No operations.") return "default"
        return Regex("(?m)^REQUEST_INSTALL_PACKAGES: (allow|deny|ignore|default)\\b").find(raw)?.groupValues?.get(1)
            ?: error(raw)
    }

    // Shizuku owns the device UiAutomation. The host captures platform facts at this checkpoint.
    private fun shell(command: String): String {
        val id = UUID.randomUUID().toString()
        val file = File(app.cacheDir, "navigation-$id")
        val message = Bundle().apply { putString("stream", "NAVIGATION_CAPTURE $id $command\n") }
        InstrumentationRegistry.getInstrumentation().sendStatus(2, message)
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!file.exists()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Host capture timed out: $command" }
            SystemClock.sleep(50)
        }
        return try {
            file.readText()
        } finally {
            check(file.delete())
        }
    }

    private companion object {
        const val CHROME = "com.android.chrome"
        const val SETTINGS = "com.android.settings"
    }
}
