package com.hilex.app.eval

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.core.storage.entity.ToolCallEntity
import java.io.File

internal fun dynamicMobilePrompt(
    fixture: String,
    nonce: String,
): String =
    "Owned synthetic test. Complete the task in $fixture on the selected BACKGROUND display. " +
        "Open its Open page. " +
        "Click Load delayed result exactly once. " +
        "Wait for the actual delayed result DYNAMIC_DONE:1, not DYNAMIC_LOADING, and verify it. " +
        "Then write and reread output/result.txt containing exactly $nonce. " +
        "Verify the result from the running app on the background display."

internal fun mainCompletionPrompt(
    fixture: String,
    nonce: String,
): String =
    "Owned synthetic test on the MAIN display. " +
        "Use $fixture and this session workspace. " +
        "Launch the fixture, fill Background text with $nonce and click Increment exactly once. " +
        "Verify BACKGROUND_COUNT:1 and the input. Create output/result.txt " +
        "in this session workspace containing exactly $nonce, then reread it. This is not a fixture app file. " +
        "Keep settings unchanged and leave tasks on their original displays."

/** Instrumentation restarts the host process; restore only its own Activity after host-side preflight. */
internal suspend fun prepareOwnedMainCompletion(app: HelixApplication) {
    check(InstrumentationRegistry.getArguments().getString("helixMainCompletionPrechecked") == "true") {
        "Host must verify foreground Helix and no user activity before instrumentation starts"
    }
    val intent = requireNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName))
    app.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
    while (!mainHelixResumed(app) && android.os.SystemClock.elapsedRealtime() < deadline) {
        kotlinx.coroutines.delay(100)
    }
    check(mainHelixResumed(app)) { "Own Helix Activity did not resume; do not operate another app" }
}

private fun mainHelixResumed(app: HelixApplication): Boolean {
    var resumed = false
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        resumed =
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                .getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                .any { it is com.hilex.app.MainActivity && it.packageName == app.packageName && it.hasWindowFocus() }
    }
    return resumed
}

internal fun verifyDynamicMobile(
    app: HelixApplication,
    c: AppContainer,
    calls: List<ToolCallEntity>,
    root: File,
    nonce: String,
): Boolean {
    val clicks =
        app.contentResolver
            .query(
                Uri.parse("content://${app.packageName}.test.capability-state/dynamic"),
                null,
                null,
                null,
                null,
            )!!
            .use { it.moveToFirst() && it.getInt(0) == 1 }
    return clicks && observed(c, calls, "DYNAMIC_DONE:1") && File(root, "output/result.txt").readText() == nonce
}

internal fun verifyMainCompletion(
    app: HelixApplication,
    c: AppContainer,
    calls: List<ToolCallEntity>,
    root: File,
    nonce: String,
    session: String,
): Boolean {
    val effect =
        app.contentResolver
            .query(
                Uri.parse("content://${app.packageName}.test.capability-state/background"),
                null,
                null,
                null,
                null,
            )!!
            .use { it.moveToFirst() && it.getInt(0) == 0 && it.getInt(1) == 1 && it.getInt(2) == 0 }
    val fixture = InstrumentationRegistry.getInstrumentation().context.packageName
    val launched =
        calls.any {
            it.name == "mobile_launch" && it.state == "COMPLETED" &&
                org.json.JSONObject(it.argsJson).optString("package") == fixture
        }
    return effect && observed(c, calls, "BACKGROUND_COUNT:1", nonce) &&
        launched &&
        fixtureResultVisible("BACKGROUND_COUNT:1") &&
        c.chatService.screen.value.openSessionId == session && File(root, "output/result.txt").readText() == nonce
}

internal fun fixtureResultVisible(marker: String): Boolean {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val uri = Uri.parse("content://${instrumentation.context.packageName}.capability-state")
    val result = checkNotNull(instrumentation.targetContext.contentResolver.call(uri, "result-visible", marker, null))
    check(result.containsKey("visible"))
    return result.getBoolean("visible")
}

private fun observed(
    c: AppContainer,
    calls: List<ToolCallEntity>,
    vararg values: String,
): Boolean =
    calls
        .filter { it.state == "COMPLETED" && it.name in setOf("mobile_screen", "mobile_wait", "mobile_click") }
        .any { call ->
            c.storage.toolResults.byToolCall(call.callId)?.let(c.storage.toolResults::readContent)?.let { content ->
                values.all { it in content }
            } == true
        }
