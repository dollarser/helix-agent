package com.hilex.app.proot

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.terminal.ManualTerminalActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Actual manual PTY -> guest wrapper -> packaged Bionic programs; no real accounts or external media. */
class ProotMediaTerminalDeviceTest {
    @Test
    fun versionsAndChineseFilenameAudioConversionRunWithoutLinkerErrors() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ensureInstalledRuntime(context)
        val container = (context.applicationContext as HelixApplication).appContainer
        val terminal = checkNotNull(container.manualTerminal)

        val relative = "media-regression-${UUID.randomUUID()}"
        val workspace = File(context.filesDir, "workspaces/app/terminal/$relative").apply { check(mkdirs()) }
        ActivityScenario.launch(ManualTerminalActivity::class.java).use { activity ->
            runBlocking {
                var session: String? = null
                try {
                    check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
                    session = terminal.start(workspace.canonicalPath, 60_000).sessionId
                    val connection = terminal.attach(session)
                    try {
                        val command =
                            ANDROID_SHELL_IDENTITY_CHECK +
                                " > shell.txt; " +
                                "echo \$? > shell.exit; " +
                                "cat /data/hilex-media/bin/README.md > README.md; " +
                                "printenv HILEX_FFMPEG_BRIDGE > bridge.txt; " +
                                "ffmpeg -version > ffmpeg.txt 2> ffmpeg.err; echo \$? > ffmpeg.exit; " +
                                "ffprobe -version > ffprobe.txt 2> ffprobe.err; echo \$? > ffprobe.exit; " +
                                "python3 -c \"import wave; w=wave.open('输入.wav','wb'); " +
                                "w.setparams((1,2,16000,16000,'NONE','none')); " +
                                "w.writeframes(b'\\\\x00\\\\x00'*16000); w.close()\" && " +
                                "ffmpeg -nostdin -v error -i 输入.wav -c:a flac 输出.flac 2> convert.err; " +
                                "echo \$? > convert.exit; " +
                                "ffprobe -v error -show_entries stream=codec_name,sample_rate,channels " +
                                "-of json 输出.flac > probe.json 2> probe.err; echo \$? > probe.exit; " +
                                "printf done > complete\n"
                        assertEquals("ACCEPTED", connection.write(command.toByteArray(Charsets.UTF_8)))
                        withTimeout(45_000) { while (!File(workspace, "complete").exists()) delay(50) }
                        val expected = context.assets.open("runtime/media/README.md").use { it.readBytes() }
                        assertArrayEquals(expected, File(workspace, "README.md").readBytes())
                        verifyAndroidShell(workspace)
                        verifyMediaExitCodes(workspace)
                        assertEquals("ready-av1-bionic", File(workspace, "bridge.txt").readText().trim())
                        assertTrue(File(workspace, "ffmpeg.txt").readText().contains("ffmpeg version"))
                        assertTrue(File(workspace, "ffprobe.txt").readText().contains("ffprobe version"))
                        val probe = File(workspace, "probe.json").readText()
                        assertTrue(probe, probe.contains("flac") && probe.contains("16000"))
                        assertTrue(File(workspace, "输出.flac").length() > 0)
                    } finally {
                        connection.detach()
                    }
                } finally {
                    // Close the UI reclamation owner before explicitly settling this test terminal.
                    activity.close()
                    session?.let { owned ->
                        terminal.stop(owned)
                        withTimeout(15_000) { while (!terminal.query(owned).canSettle) delay(50) }
                        terminal.settle(owned)
                    }
                    workspace.deleteRecursively()
                }
            }
        }
    }

    private fun verifyMediaExitCodes(workspace: File) {
        for (name in listOf("ffmpeg", "ffprobe", "convert", "probe")) {
            val stderr = File(workspace, "$name.err").readText()
            assertEquals(stderr, "0", File(workspace, "$name.exit").readText().trim())
            assertEquals("$name stderr", "", stderr)
        }
    }

    private fun verifyAndroidShell(workspace: File) {
        assertEquals("0", File(workspace, "shell.exit").readText().trim())
        val expectedShell = expectedAndroidShellIdentity()
        assertEquals(expectedShell, File(workspace, "shell.txt").readLines())
    }
}
