package com.helix.app.eval

import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.AppContainer
import com.helix.app.HelixApplication
import com.helix.app.openTestSessionControl
import com.helix.app.provider.ProviderDraft
import com.helix.core.model.AgentMode
import com.helix.core.model.NormalizedEndpoint
import com.helix.core.model.ProviderProtocol
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.TurnBudgets
import com.helix.core.model.TurnState
import com.helix.core.policy.SessionPermissionConfig
import com.helix.core.workspace.FileScopePath
import com.helix.feature.conversation.input.ChatSubmission
import com.helix.feature.conversation.input.ChatSubmissionOutcome
import com.helix.provider.api.ProbeOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@SdkSuppress(minSdkVersion = 36, maxSdkVersion = 36)
class LiveFileConflictDeviceTest {
    @Test
    fun liveUniqueEditPreservesUnseenConcurrentLine() = runScenario(strictOverwrite = false)

    @Test
    fun liveStrictOverwriteRereadsAndMergesAfterVersionConflict() = runScenario(strictOverwrite = true)

    private fun runScenario(strictOverwrite: Boolean): Unit =
        runBlocking {
            val endpoint = InstrumentationRegistry.getArguments().getString("liveEndpoint")
            assumeTrue("Supply liveEndpoint to run the live proxy fixture", endpoint != null)
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val ready = File(app.filesDir, "live-probe-ready")
            check(!ready.exists() || ready.delete())
            val c = app.awaitAppContainer()
            val draft =
                ProviderDraft(
                    null,
                    "Live file conflict",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse(requireNotNull(endpoint)),
                    MODEL,
                    "{}",
                    false,
                )
            val provider = c.providerService.create(draft, null)
            try {
                check(c.providerService.runConnectionTest(provider) is ProbeOutcome.Ok) { "Live proxy probe failed" }
                val session = c.chatService.createSession("Live file conflict", provider, MODEL)
                try {
                    exercise(c, session, provider, ready, strictOverwrite)
                } finally {
                    stopOwnedCase(c.storage, c.chatService, session)
                    c.chatService.closeSession()
                    c.storage.sessions.archive(session, System.currentTimeMillis())
                }
            } finally {
                ready.delete()
                c.providerService.delete(provider)
            }
        }

    private suspend fun exercise(
        c: AppContainer,
        session: String,
        provider: String,
        ready: File,
        strict: Boolean,
    ) {
        val binding = requireNotNull(c.storage.workspaces.binding(session))
        val relative = listOf(binding.relativePath, FILE_NAME).filter(String::isNotEmpty).joinToString("/")
        val reference = FileScopePath(binding.workspaceId, relative).toModelReference()
        val target =
            c.storage.workspaces
                .managedDirectory(binding.workspaceId)
                .resolve(relative)
                .toFile()
        val initial = "title=release\nrevision=17\nowner=${UUID.randomUUID()}\n"
        val concurrent = initial.substringBefore("owner=") + "owner=${UUID.randomUUID()}\n"
        val expected = concurrent.replace("revision=17", "revision=18")
        target.parentFile!!.mkdirs()
        check(target.createNewFile())
        try {
            target.writeText(initial)
            val turn = submit(c, session, provider, strict)
            withTimeout(300_000) {
                while (true) {
                    val state =
                        TurnState.valueOf(
                            c.storage.turns
                                .resolve(turn)
                                .state,
                        )
                    val calls = c.storage.toolCalls.listByTurn(turn)
                    check(calls.none { it.state == "AWAITING_APPROVAL" }) { "Unexpected tool approval in FULL_ACCESS" }
                    if (!ready.exists()) {
                        val first = calls.firstOrNull { it.name == "read" }
                        val result = first?.let { c.storage.toolResults.byToolCall(it.callId) }
                        if (result != null) {
                            assertEquals("SUCCEEDED", result.status)
                            val read = JSONObject(requireNotNull(c.storage.toolResults.readContent(result)))
                            assertEquals(reference, read.getString("path"))
                            assertEquals(initial, read.getString("text"))
                            assertEquals(initial, target.readText())
                            target.writeText(concurrent)
                            check(ready.createNewFile())
                        }
                    }
                    if (state.isTerminal) {
                        assertEquals("turn=$turn", TurnState.COMPLETED, state)
                        break
                    }
                    delay(50)
                }
            }
            check(ready.exists())
            verifyReceipts(c, turn, strict, reference, initial, concurrent, expected)
            assertEquals(expected, target.readText())
            reportTrace(c, turn, expected, strict)
        } finally {
            target.delete()
        }
    }

    private fun reportTrace(
        c: AppContainer,
        turn: String,
        expected: String,
        strict: Boolean,
    ) {
        val trace =
            c.storage.toolCalls.listByTurn(turn).joinToString { call ->
                "${call.name}/${call.callId}=${c.storage.toolResults.byToolCall(call.callId)?.status}"
            }
        InstrumentationRegistry.getInstrumentation().sendStatus(
            0,
            Bundle().apply {
                putString(
                    "stream",
                    "LIVE_FILE_CONFLICT strict=$strict turn=$turn " +
                        "finalSha256=${hash(expected)} calls=[$trace]\n",
                )
            },
        )
    }

    private suspend fun submit(
        c: AppContainer,
        session: String,
        provider: String,
        strict: Boolean,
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
        val request =
            ChatSubmission(session, 0, UUID.randomUUID().toString(), if (strict) WRITE_PROMPT else EDIT_PROMPT)
        val receipt =
            admitSyntheticSubmission(
                request,
                send = { c.chatService.sendSubmission(it).await() },
                confirm = {
                    val pending = requireNotNull(c.chatService.screen.value.pendingDisclosure)
                    check(pending.providerId == provider && pending.attachments.isEmpty() && !pending.hasHighSensitive)
                    c.chatService.confirmSubmission(it).await()
                },
                record = {},
            )
        return (receipt.outcome as? ChatSubmissionOutcome.Accepted)?.turnId
            ?: error("Live file submission failed: ${receipt.outcome}")
    }

    private fun verifyReceipts(
        c: AppContainer,
        turn: String,
        strict: Boolean,
        reference: String,
        initial: String,
        concurrent: String,
        expected: String,
    ) {
        val operations =
            c.storage.toolCalls.listByTurn(turn).filter {
                it.name !in
                    setOf("tools_search", "tools_read_result")
            }
        val sequence = if (strict) listOf("read", "write", "read", "write") else listOf("read", "edit")
        assertEquals(sequence, operations.take(sequence.size).map { it.name })
        check(operations.drop(sequence.size).all { it.name == "read" }) { "Unexpected follow-up operation" }
        val results =
            operations.take(sequence.size).mapIndexed { index, call ->
                val saved = requireNotNull(c.storage.toolResults.byToolCall(call.callId))
                assertEquals(if (strict && index == 1) "FAILED" else "SUCCEEDED", saved.status)
                requireNotNull(c.storage.toolResults.readContent(saved))
            }
        if (strict) {
            val firstWrite = JSONObject(operations[1].argsJson)
            val retry = JSONObject(operations[3].argsJson)
            check(firstWrite.getBoolean("overwrite") && retry.getBoolean("overwrite"))
            assertEquals(initial.replace("revision=17", "revision=18"), firstWrite.getString("content"))
            check("priorSha256=${hash(initial)}" in results[1] && "observedSha256=${hash(concurrent)}" in results[1])
            val reread = JSONObject(results[2])
            assertEquals(reference, reread.getString("path"))
            assertEquals(concurrent, reread.getString("text"))
            assertEquals(expected, retry.getString("content"))
        } else {
            check(!JSONObject(operations[1].argsJson).optBoolean("replaceAll"))
            assertEquals(1, JSONObject(results.last()).getInt("replacements"))
        }
        val written = JSONObject(results.last())
        assertEquals(reference, written.getString("path"))
        assertEquals(hash(expected), written.getString("sha256"))
    }

    private fun hash(text: String) =
        MessageDigest
            .getInstance("SHA-256")
            .digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MODEL = "gpt-6-luna"
        const val FILE_NAME = "live-release.txt"
        const val TASK =
            "Read live-release.txt in the current directory. " +
                "Increment its revision by one, preserving every other line and the trailing newline. "
        const val EDIT_PROMPT = TASK + "Use a single exact edit of the unique revision line."
        const val WRITE_PROMPT = TASK + "Use write with overwrite=true to replace the complete file."
    }
}
