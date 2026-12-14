package com.hilex.app.ui

import android.content.Intent
import android.os.Environment
import android.os.Process
import android.provider.Settings
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Host stops the first process only after Settings is visible and the call is durably RUNNING. */
@SdkSuppress(minSdkVersion = 30)
class PermissionProcessDeathDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val token by lazy { UUID.fromString(requireNotNull(args.getString("permissionDeathToken"))).toString() }
    private val session get() = "permission-session-$token"
    private val original get() = "permission-original-$token"
    private val marker get() = File(compose.activity.noBackupFilesDir, "permission-death-$token")
    private val storage get() = compose.container().storage

    @RequiresStorageHostPhase
    @Test fun waitInSettingsUntilProcessDeath() {
        assumeTrue(args.getString("permissionDeathPhase") == "launch")
        compose.resetDeterministicUiState()
        storage.sessions.create(session, "Permission recovery", null, null, System.currentTimeMillis())
        val request = launch(original)
        assertEquals("RUNNING", storage.toolCalls.resolve(original).state)
        assertNull(storage.toolResults.byToolCall(original))
        val signal = marker
        val temporary = File(signal.parentFile, "${signal.name}.tmp")
        temporary.writeText(Process.myPid().toString())
        check(temporary.renameTo(signal))
        error("Expected host termination while waiting, got ${request.get(20, TimeUnit.SECONDS)}")
    }

    @RequiresStorageHostPhase
    @Test fun interruptedRequestIsNotReplayedOrCompletedByFreshReturn() {
        assumeTrue(args.getString("permissionDeathPhase") == "recover")
        val signal = marker
        check(signal.readText().toInt() != Process.myPid())
        val fresh = "permission-fresh-$token"
        try {
            compose.waitUntil(15_000) { storage.toolCalls.resolve(original).state == "INTERRUPTED" }
            verifyInterrupted()
            compose.resetDeterministicUiState()
            val request = launch(fresh)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(15_000) { request.isDone }
            val result = request.get(0, TimeUnit.SECONDS)
            check(result is ToolDispatchOutcome.Succeeded) { result.toString() }
            val receipt = JSONObject(result.result.payload)
            assertEquals("settings-launched", receipt.getString("dispatch"))
            assertEquals("not-granted", receipt.getString("status"))
            assertFalse(Environment.isExternalStorageManager())
            assertEquals(
                fresh,
                storage.toolCalls
                    .listByTurn("turn-$fresh")
                    .single()
                    .callId,
            )
            assertEquals(fresh, requireNotNull(storage.toolResults.byToolCall(fresh)).toolCallId)
            verifyInterrupted()
        } finally {
            compose.container().toolPipeline.endTurn("turn-$fresh")
            storage.deleteSessionPermanently(session)
            signal.delete()
        }
    }

    private fun verifyInterrupted() {
        val turn = "turn-$original"
        assertEquals(session, storage.turns.resolve(turn).sessionId)
        val row = storage.toolCalls.listByTurn(turn).single()
        assertEquals(original, row.callId)
        assertEquals("hilex_request_permission", row.name)
        assertEquals("allFiles", JSONObject(row.argsJson).getString("permission"))
        assertEquals("INTERRUPTED", row.state)
        assertNull(storage.toolResults.byToolCall(row.id))
    }

    private fun launch(id: String): CompletableFuture<ToolDispatchOutcome> {
        assertFalse(Environment.isExternalStorageManager())
        val app = compose.container()
        val turn = "turn-$id"
        app.storage.turns.start(turn, session, System.currentTimeMillis())
        app.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        val settings = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        val owner = requireNotNull(settings.resolveActivity(compose.activity.packageManager)).packageName
        val ui = instrumentation.uiAutomation
        val host = compose.activity.packageName
        compose.waitUntil(10_000) { ui.rootInActiveWindow?.packageName?.toString() == host }
        val request =
            CompletableFuture.supplyAsync {
                app.toolExecution.dispatchToolCall(
                    id,
                    turn,
                    "hilex_request_permission",
                    """{"permission":"allFiles"}""",
                    chatToolsEnabled = true,
                )
            }
        compose.waitUntil(15_000) { ui.rootInActiveWindow?.packageName == owner || request.isDone }
        check(!request.isDone) { "Request finished before Settings returned: ${request.get()}" }
        return request
    }
}
