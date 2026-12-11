package com.hilex.app.eval

import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.openTestSessionControl
import com.hilex.app.proot.ensureInstalledRuntime
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class LiveFfmpegFrameDeviceTest {
    @Test
    fun extractsFirstFrameAndReportsObservedManualContent() =
        runBlocking {
            requireLiveEvaluation()
            val provider = builtInEvaluationProvider()
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            ensureInstalledRuntime(app)
            val c = app.awaitAppContainer()
            val session = c.chatService.createSession("视频首帧", provider, BuiltInModel.MODEL_ID)
            try {
                val binding = requireNotNull(c.storage.workspaces.binding(session))
                val directory =
                    c.storage.workspaces
                        .managedDirectory(
                            binding.workspaceId,
                        ).resolve(binding.relativePath)
                        .toFile()
                check(directory.isDirectory || directory.mkdirs())
                val suffix = UUID.randomUUID().toString().take(8)
                val source = File(directory, "短片-$suffix.h264")
                val output = File(directory, "封面-$suffix.png")
                check(!output.exists() && source.createNewFile())
                try {
                    source.writeBytes(Base64.decode(CLIP, Base64.DEFAULT))
                    val prompt = "请把《${source.name}》的第一帧按原尺寸保存为「${output.name}」。"
                    val turn = submit(c, session, prompt)
                    withTimeoutOrNull(300_000L) {
                        while (!TurnState
                                .valueOf(
                                    c.storage.turns
                                        .resolve(turn)
                                        .state,
                                ).isTerminal
                        ) {
                            delay(250)
                        }
                    }
                    val state =
                        c.storage.turns
                            .resolve(turn)
                            .state
                    val frameMatches = matchesFrame(output)
                    report(
                        "turn=$turn state=$state output=${output.name} bytes=${output.length()} " +
                            "frameMatches=$frameMatches",
                    )
                    reportBash(c, turn, app)
                    assertEquals("turn=$turn", TurnState.COMPLETED.name, state)
                    assertTrue("Expected the original red/blue frame in ${output.name}", frameMatches)
                } finally {
                    stopOwnedCase(c.storage, c.chatService, session)
                    source.delete()
                    output.delete()
                }
            } finally {
                c.chatService.closeSession()
                c.storage.sessions.archive(session, System.currentTimeMillis())
            }
        }

    private suspend fun submit(
        c: AppContainer,
        session: String,
        prompt: String,
    ): String {
        c.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        assertEquals(
            SessionPermissionMode.FULL_ACCESS,
            c.storage.sessionPermissionConfigs
                .forSession(session)
                ?.mode,
        )
        c.chatService.openTestSessionControl(session, AgentMode.ACT, TurnBudgets(16_384))
        val request = ChatSubmission(session, 0, UUID.randomUUID().toString(), prompt)
        val receipt = SyntheticModelSubmission(session) {}.submit(c, request)
        return (receipt.outcome as? ChatSubmissionOutcome.Accepted)?.turnId
            ?: error("Submission failed: ${receipt.outcome}")
    }

    private fun matchesFrame(file: File): Boolean =
        file.isFile && hasExpectedDimensionsAndFormat(file) && matchesFrameColors(file)

    private fun hasExpectedDimensionsAndFormat(file: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return bounds.outMimeType == "image/png" && bounds.outWidth == 64 && bounds.outHeight == 32
    }

    private fun matchesFrameColors(file: File): Boolean {
        val frame = BitmapFactory.decodeFile(file.path) ?: return false
        try {
            val left = frame.getPixel(16, 16)
            val right = frame.getPixel(48, 16)
            return Color.red(left) > 200 && Color.blue(left) < 50 && Color.blue(right) > 200 && Color.red(right) < 50
        } finally {
            frame.recycle()
        }
    }

    private fun reportBash(
        c: AppContainer,
        turn: String,
        app: HelixApplication,
    ) {
        val manualLines =
            app.assets.open("runtime/media/README.md").bufferedReader().use { it.readLines() }.filter {
                it.length >=
                    32
            }
        val calls =
            c.storage.toolCalls
                .listByTurn(turn)
                .filter { it.name == "bash" }
        var observed = false
        for (call in calls) {
            val result = c.storage.toolResults.byToolCall(call.callId)
            val raw = result?.let { c.storage.toolResults.readContent(it) }.orEmpty()
            val payload = jsonObjectOrNull(raw)
            val stdout = payload?.optString("stdout").orEmpty()
            val script = jsonObjectOrNull(call.argsJson)?.optString("script") ?: call.argsJson
            val matched = manualLines.firstOrNull { it in stdout && it !in script }?.take(100)
            if (matched != null) observed = true
            val exitCode = payload?.opt("exitCode")
            report(
                "call=${call.callId} script=${script.take(1200)} status=${result?.status} " +
                    "exit=$exitCode matched=$matched result=${raw.take(400)}",
            )
        }
        report("turn=$turn bashCalls=${calls.size} manualContentObservedInBash=$observed")
    }

    private fun jsonObjectOrNull(text: String): JSONObject? =
        try {
            JSONObject(text)
        } catch (_: JSONException) {
            null
        }

    private fun report(message: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            0,
            Bundle().apply {
                putString("stream", "LIVE_FFMPEG $message\n")
            },
        )
    }

    private companion object {
        // Two Annex B H.264 frames, 64x32 pixels, red on the left and blue on the right.
        const val CLIP =
            "AAAAAWdkAAqs2URbARAAAAMAEAAAAwAg8SJZYAAAAAFo6+PLIsAAAAFliIQAFv/+7lT+BTa7" +
                "SV0wQMBb4KLdeLtDKWAonvOOrprW6Cj6S7DhPw0B4QAAAAFBmiFsQV/+1qnA"
    }
}
