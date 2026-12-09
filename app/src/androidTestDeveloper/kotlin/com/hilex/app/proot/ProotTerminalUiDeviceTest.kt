package com.hilex.app.proot

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.language.AppLanguage
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.terminal.ManualTerminal
import com.hilex.app.terminal.ManualTerminalActivity
import com.hilex.core.model.SafetyProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real production page, InputConnection, renderer and private PRoot; no synthetic terminal text. */
class ProotTerminalUiDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val container get() = (context.applicationContext as HelixApplication).appContainer
    private val localized get() = AppLanguageStore.wrapForLocale(context, AppLanguageStore.effectiveLocaleList(context))

    @Test
    fun directoryEntriesBindEachShellToItsSelectedDirectory() {
        ensureInstalledRuntime(context)
        val terminal = checkNotNull(container.manualTerminal)
        check(runBlocking { !terminal.hasSession() })
        val root = File(context.filesDir, "workspaces/app/selected-${UUID.randomUUID()}")
        try {
            for (name in listOf("first", "second")) {
                val selected = File(root, name).apply { check(mkdirs()) }
                val intent =
                    Intent(context, ManualTerminalActivity::class.java)
                        .putExtra(ManualTerminalActivity.DIRECTORY, selected.canonicalPath)
                ActivityScenario.launch<ManualTerminalActivity>(intent).use { activity ->
                    awaitNode("terminal-viewport")
                    send(activity, "printf '$name' > opened.txt\n")
                    awaitFile(selected, "opened.txt", name)
                    activity.recreate()
                    awaitNode("terminal-viewport")
                    send(activity, "printf '$name' > restored.txt\n")
                    awaitFile(selected, "restored.txt", name)
                }
            }
            assertEquals(2, runBlocking { terminal.sessions().size })
        } finally {
            runBlocking {
                for (session in terminal.sessions()) {
                    terminal.stop(session.sessionId)
                    withTimeout(15_000) { while (!terminal.query(session.sessionId).canSettle) delay(50) }
                    terminal.settle(session.sessionId)
                }
            }
            root.deleteRecursively()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun chineseInputReplAndRotationPreserveTheOriginalShell() {
        ensureInstalledRuntime(context)

        val previousLanguage = AppLanguageStore.stored(context)
        val locale = InstrumentationRegistry.getArguments().getString("terminalLocale", "en")
        require(locale in setOf("en", "zh"))
        val language = if (locale == "zh") AppLanguage.ZH_CN else AppLanguage.EN
        AppLanguageStore.applyChoice(context, language)
        val terminal = checkNotNull(container.manualTerminal)
        runBlocking { check(!terminal.hasSession()) { "Retained user terminal must not be replaced by this fixture" } }
        val relative = "terminal-ui-${UUID.randomUUID()}"
        val workspace = File(context.filesDir, "workspaces/app/terminal/$relative").apply { check(mkdirs()) }
        check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
        val intent =
            Intent(
                context,
                ManualTerminalActivity::class.java,
            ).putExtra(ManualTerminalActivity.DIRECTORY, workspace.canonicalPath)
        try {
            ActivityScenario.launch<ManualTerminalActivity>(intent).use { scenario ->
                awaitNode("terminal-viewport")
                awaitPhase("RUNNING")
                openInfo()
                compose.onNodeWithTag("terminal-workspace").assertTextContains(relative, substring = true)
                compose.onNodeWithTag("terminal-info-close").performClick()
                compose.onNodeWithTag("terminal-workspace").assertDoesNotExist()
                compose.onNodeWithTag("terminal-help-content").assertDoesNotExist()
                compose.onNodeWithTag("terminal-menu").performClick()
                compose.onNodeWithTag("terminal-help").performClick()
                compose.onNodeWithTag("terminal-help-content").assertExists()
                compose.onNodeWithTag("terminal-help-close").performClick()
                compose.onNodeWithTag("terminal-help-content").assertDoesNotExist()
                send(scenario, "parts=(Bash ready); printf '%s %s' \"\${parts[@]}\" > shell.txt\n")
                awaitFile(workspace, "shell.txt", "Bash ready")
                send(
                    scenario,
                    "export KEEP=preserved; printf '中文' > chinese.txt; printf '\\033[32mHELIX_中文_READY\\033[0m\\n'\n",
                )
                awaitFile(workspace, "chinese.txt", "中文")
                visibleGlyphs("terminal-shell.png")
                InstrumentationRegistry
                    .getInstrumentation()
                    .uiAutomation
                    .executeShellCommand("settings put secure show_ime_with_hard_keyboard 1")
                    .close()
                compose.onNodeWithTag("terminal-viewport").performTouchInput { click() }
                compose.waitUntil(10_000) {
                    var visible = false
                    scenario.onActivity {
                        visible = ViewCompat
                            .getRootWindowInsets(it.window.decorView)
                            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    }
                    visible
                }
                visibleGlyphs("terminal-keyboard.png")
                compose.onNodeWithTag("terminal-keyboard").performClick()
                compose.waitUntil(10_000) {
                    var hidden = false
                    scenario.onActivity {
                        hidden = ViewCompat
                            .getRootWindowInsets(it.window.decorView)
                            ?.isVisible(WindowInsetsCompat.Type.ime()) == false
                    }
                    hidden
                }
                send(scenario, "python3 -q\n")
                send(scenario, "value = 40\n")
                send(scenario, "open('repl.txt', 'w').write(str(value + 2))\n")
                awaitFile(workspace, "repl.txt", "42")
                compose.onNodeWithTag("terminal-key-4").performClick()
                send(scenario, "printf '\\033[32mREPL_COMPLETE\\033[0m\\n'\n")
                scenario.recreate()
                awaitNode("terminal-viewport")
                send(scenario, "printf \"%s\" \"\$KEEP\" > rotated.txt; printf '\\033[32mROTATED_保留\\033[0m\\n'\n")
                awaitFile(workspace, "rotated.txt", "preserved")
                visibleGlyphs("terminal-rotated.png")
                compose.onNodeWithTag("terminal-settle").performClick()
                assertTrue(runBlocking { terminal.hasSession() })
                compose
                    .onNode(
                        hasText(localized.getString(R.string.terminal_stop_close)) and hasClickAction(),
                    ).performClick()
                compose.waitUntil(10_000) { runBlocking { !terminal.hasSession() } }
            }
        } finally {
            runBlocking {
                if (terminal.hasSession()) {
                    terminal.stop()
                    withTimeout(15_000) { while (!terminal.query().canSettle) delay(50) }
                    terminal.settle()
                }
            }
            AppLanguageStore.applyChoice(context, previousLanguage)
            workspace.deleteRecursively()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun closedPageReconnectsAfterOutputOverflowAndRejectsOversizedInput() {
        ensureInstalledRuntime(context)

        val terminal = checkNotNull(container.manualTerminal)
        runBlocking { check(!terminal.hasSession()) { "Retained user terminal must not be replaced by this fixture" } }
        val relative = "terminal-pressure-${UUID.randomUUID()}"
        val workspace = File(context.filesDir, "workspaces/app/terminal/$relative").apply { check(mkdirs()) }
        check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
        val intent =
            Intent(context, ManualTerminalActivity::class.java)
                .putExtra(ManualTerminalActivity.DIRECTORY, workspace.canonicalPath)
        try {
            var original = ""
            ActivityScenario.launch<ManualTerminalActivity>(intent).use { first ->
                awaitNode("terminal-viewport")
                awaitPhase("RUNNING")
                original = runBlocking { terminal.query().sessionId }
                send(
                    first,
                    "export KEEP=after_close; python3 -c \"import sys,time; " +
                        "open('started','w').write('yes'); time.sleep(1); " +
                        "sys.stdout.write('中文'*180000); sys.stdout.flush(); " +
                        "open('finished','w').write('yes')\"; " +
                        "printf '\\033[32mTAIL_READY\\033[0m\\n'\n",
                )
                awaitFile(workspace, "started", "yes")
            }
            // No UI reader remains. A bounded ring must keep draining rather than block the child.
            awaitFile(workspace, "finished", "yes")
            assertEquals(original, runBlocking { terminal.query().sessionId })
            ActivityScenario.launch(ManualTerminalActivity::class.java).use { second ->
                awaitNode("terminal-viewport")
                awaitNode("terminal-output-gap")
                visibleGlyphs("terminal-overflow.png")
                send(second, "printf \"%s\" \"\$KEEP\" > reconnected.txt\n")
                awaitFile(workspace, "reconnected.txt", "after_close")
                assertEquals(original, runBlocking { terminal.query().sessionId })
                send(second, "x".repeat(8193))
                awaitNode("terminal-input-error")
                compose.onNodeWithTag("terminal-key-3").performClick()
                send(second, "sh -c 'echo $$ > foreground.pid; exec sleep 120'\n")
                val pidFile = File(workspace, "foreground.pid")
                compose.waitUntil(10_000) { pidFile.exists() }
                val pid = pidFile.readText().trim().toInt()
                require(pid > 1)
                compose.waitUntil(5000) { File("/proc/$pid/cmdline").readText().contains("sleep") }
                compose.onNodeWithTag("terminal-key-3").performClick()
                send(second, "printf '%s' \"$?\" > interrupted.txt\n")
                awaitFile(workspace, "interrupted.txt", "130")
                compose.waitUntil(5000) { !File("/proc/$pid").exists() }
                compose.onNodeWithTag("terminal-settle").performClick()
                assertTrue(runBlocking { terminal.hasSession() })
                compose
                    .onNode(
                        hasText(localized.getString(R.string.terminal_stop_close)) and hasClickAction(),
                    ).performClick()
                compose.waitUntil(10_000) { runBlocking { !terminal.hasSession() } }
            }
        } finally {
            runBlocking {
                if (terminal.hasSession()) {
                    terminal.stop()
                    withTimeout(15_000) { while (!terminal.query().canSettle) delay(50) }
                    terminal.settle()
                }
            }
            workspace.deleteRecursively()
        }
    }

    /** External manager policy belongs to the owned device, never to this instrumentation. */
    @Test
    @Suppress("LongMethod")
    fun androidShellReturnsToOriginalForegroundGuest() {
        val mode = InstrumentationRegistry.getArguments().getString("manualAndroidShell")
        org.junit.Assume.assumeTrue("Requires an explicitly prepared Android shell fixture", mode != null)
        require(mode in setOf("su-absent", "su-root", "rish-missing", "rish-denied", "rish-shell"))
        val command = checkNotNull(mode).substringBefore('-')
        ensureInstalledRuntime(context)
        val terminal = checkNotNull(container.manualTerminal)
        check(!runBlocking { terminal.hasSession() })
        val relative = "android-shell-${UUID.randomUUID()}"
        val workspace = File(context.filesDir, "workspaces/app/terminal/$relative").apply { check(mkdirs()) }
        val intent =
            Intent(context, ManualTerminalActivity::class.java)
                .putExtra(ManualTerminalActivity.DIRECTORY, workspace.canonicalPath)
        AutoCloseable {
            runBlocking {
                if (terminal.hasSession()) {
                    terminal.stop()
                    withTimeout(15_000) { while (!terminal.query().canSettle) delay(50) }
                    terminal.settle()
                }
            }
            workspace.deleteRecursively()
            Unit
        }.use {
            ActivityScenario.launch<ManualTerminalActivity>(intent).use { scenario ->
                awaitNode("terminal-viewport")
                awaitPhase("RUNNING")
                send(
                    scenario,
                    "mkdir nested && cd nested && export KEEP=preserved; " +
                        "printf '%s' \"$$:\$PWD:\$KEEP\" > before; $command; printf '%s' \"$?\" > status\n",
                )
                compose.waitUntil(10_000) { File(workspace, "nested/before").length() > 0 }
            }
            runBlocking {
                val connection = terminal.attach()
                try {
                    verifyAndroidCommand(connection, mode)
                    verifyGuestReturn(connection, workspace, mode)
                } finally {
                    connection.detach()
                }
            }
        }
    }

    private suspend fun verifyAndroidCommand(
        connection: ManualTerminal.Connection,
        mode: String,
    ) {
        val transcript = StringBuilder()
        var cursor: String? = null

        suspend fun awaitOutput(pattern: Regex) {
            val matched =
                kotlinx.coroutines.withTimeoutOrNull(45_000) {
                    while (!pattern.containsMatchIn(transcript)) {
                        val batch = connection.read(cursor)
                        cursor = batch.cursor
                        transcript.append(batch.bytes.toString(Charsets.UTF_8))
                        check(!batch.gapBefore && !batch.eof) { transcript.toString() }
                        delay(50)
                    }
                    true
                }
            if (matched != true) {
                // Leave the nested shell before fixture teardown so its diagnostic survives cleanup.
                connection.write("exit\n".toByteArray())
                throw AssertionError("Expected $pattern; terminal output:\n$transcript")
            }
        }
        if (mode == "su-root" || mode == "rish-shell") {
            // mksh may redraw the prompt with a carriage return or pad and backspace to its cursor.
            fun prompt(text: String) = Regex("(?:^|[\\r\\n])" + Regex.escape(text) + "(?=\\r| *\\x08+|$)")
            awaitOutput(prompt("host:/$ "))
            val uid = if (mode == "su-root") "0" else "2000"
            val inspect =
                "printf 'HOST_%s:%s:%s\\n' \"$(/system/bin/id -u)\" \"$(/system/bin/tty)\" " +
                    "\"$(/system/bin/getprop ro.build.version.sdk)\"\n"
            assertEquals("ACCEPTED", connection.write(inspect.toByteArray()))
            awaitOutput(Regex("HOST_$uid:/dev/[^\\s:]+:[0-9]+"))
            assertEquals("ACCEPTED", connection.write("cd /system/etc/security\n".toByteArray()))
            awaitOutput(prompt("host:…/etc/security$ "))
            assertEquals("ACCEPTED", connection.write("exit 0\n".toByteArray()))
            // Terminal control sequences may follow the guest prompt.
            awaitOutput(Regex("(?:^|[\\r\\n])" + Regex.escape("/workspace/nested$ ") + "(?=\\x1b|$)"))
        } else {
            val error =
                when (mode) {
                    "su-absent" -> "Android su was not found"
                    "rish-missing" -> "Install and start Shizuku"
                    else -> "(?i)(permission.*denied|permission.*not granted|authorization.*denied)"
                }
            awaitOutput(Regex(error))
        }
    }

    private suspend fun verifyGuestReturn(
        connection: ManualTerminal.Connection,
        workspace: File,
        mode: String,
    ) {
        val nested = File(workspace, "nested")
        val status = File(nested, "status")
        withTimeout(10_000) { while (status.length() == 0L) delay(50) }
        when (mode) {
            "su-root", "rish-shell" -> assertEquals("0", status.readText())
            "su-absent", "rish-missing" -> assertEquals("127", status.readText())
        }
        assertEquals("ACCEPTED", connection.write("printf '%s' \"$$:\$PWD:\$KEEP\" > after\n".toByteArray()))
        awaitFile(nested, "after", File(nested, "before").readText())
    }

    private fun awaitPhase(phase: String) {
        openInfo()
        val label = if (phase == "RUNNING") localized.getString(R.string.terminal_state_running) else phase
        compose.waitUntil(10_000) {
            compose
                .onAllNodes(hasTestTag("terminal-state") and hasText(label, substring = true))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(phase, runBlocking { checkNotNull(container.manualTerminal).query().phase })
        compose.onNodeWithTag("terminal-info-close").performClick()
    }

    private fun openInfo() {
        compose.onNodeWithTag("terminal-menu").performClick()
        compose.onNodeWithTag("terminal-info").performClick()
    }

    private fun awaitNode(tag: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun send(
        scenario: ActivityScenario<ManualTerminalActivity>,
        text: String,
    ) {
        compose.waitForIdle()
        scenario.onActivity { activity ->
            val view = checkNotNull(findInput(activity.window.decorView))
            val input = checkNotNull(view.onCreateInputConnection(EditorInfo()))
            assertTrue(input.commitText(text, 1))
        }
    }

    private fun findInput(view: View): View? =
        when {
            view.javaClass.simpleName == "ImeInputView" -> view
            view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findInput(view.getChildAt(it)) }
            else -> null
        }

    private fun awaitFile(
        directory: File,
        name: String,
        expected: String,
    ) {
        val file = File(directory, name)
        compose.waitUntil(15_000) { file.exists() && file.readText() == expected }
        assertEquals(expected, file.readText())
    }

    private fun visibleGlyphs(name: String) {
        compose.waitUntil(10_000) {
            val pixels = compose.onNodeWithTag("terminal-viewport").captureToImage().toPixelMap()
            var green = 0
            for (y in 0 until pixels.height) {
                for (x in 0 until pixels.width) {
                    val color = pixels[x, y]
                    if (color.green > 0.3 && color.green > color.red * 1.5 && color.green > color.blue * 1.5) green++
                }
            }
            green > 40
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        var bitmap = automation.takeScreenshot()
        var stableFrames = 0
        val deadline = SystemClock.elapsedRealtime() + 8000
        while (stableFrames < 3 && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50)
            val next = automation.takeScreenshot()
            stableFrames = if (next.sameAs(bitmap)) stableFrames + 1 else 0
            bitmap.recycle()
            bitmap = next
        }
        assertTrue("Terminal screenshot did not stabilize", stableFrames >= 3)
        val target = File(context.cacheDir, "terminal-ui/$name").apply { parentFile!!.mkdirs() }
        target.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
}
