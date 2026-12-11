package com.hilex.app.skills

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.eval.builtInEvaluationProvider
import com.hilex.app.eval.requireLiveEvaluation
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.sendTestMessage
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test

/** Read-only guide journey with the signed-in built-in model. */
class HilexDocsLiveModelDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer

    @Test
    @Suppress("LongMethod") // Keep the bounded live-model journey and its cleanup in one test.
    fun discoversReadsCitesVersionAndBoundsAnUnmatchedQuestion() =
        runBlocking {
            requireLiveEvaluation()
            val model = BuiltInModel.MODEL_ID
            val provider = builtInEvaluationProvider()

            var session: String? = null
            try {
                session = c.chatService.createSession("Hilex docs acceptance", provider, model)
                check(c.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
                c.chatService.openTestSessionControl(session, AgentMode.ACT, TurnBudgets(maxOutputTokens = 4096))
                c.chatService.sendTestMessage(
                    session,
                    "Use Hilex's built-in versioned user guide only. Discover it, read its manifest and " +
                        "index, then read the relevant section. State the documented preview version, " +
                        "distribution(s), exact section ID and heading, full guide revision hash, and " +
                        "whether the channel section says the preview is debug-signed or store-ready. " +
                        "Also state the measured maximum background survival time on OnePlus. " +
                        "If the guide does not document that, state that it is not documented; do not infer. " +
                        "Do not use the web, phone, other apps, or perform actions.",
                )
                val deadline = android.os.SystemClock.elapsedRealtime() + 300_000L
                var turn: com.hilex.core.storage.entity.TurnEntity? = null
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    turn =
                        c.storage.turns
                            .listBySession(session)
                            .lastOrNull()
                    if (turn != null && TurnState.valueOf(turn.state).isTerminal) break
                    kotlinx.coroutines.delay(250)
                }
                val completedTurn = requireNotNull(turn) { "model did not create a turn" }
                check(
                    completedTurn.state == "COMPLETED",
                ) { "model turn ended ${completedTurn.state}: ${completedTurn.errorCode}" }
                val calls = c.storage.toolCalls.listByTurn(completedTurn.id)
                assertTrue(
                    "model must use the catalog-discovered built-in guide; calls=${calls.map { it.name }}",
                    calls.any {
                        it.name ==
                            "skills_read"
                    },
                )
                val resourceCalls = calls.filter { it.name == "skills_read_resource" }
                assertTrue("model must read the guide manifest and chapters", resourceCalls.size >= 3)
                val paths =
                    resourceCalls.mapNotNull { call ->
                        runCatching {
                            Json
                                .parseToJsonElement(
                                    call.argsJson,
                                ).jsonObject["path"]
                                ?.jsonPrimitive
                                ?.content
                        }.getOrNull()
                    }
                assertTrue("manifest was not read: $paths", "references/manifest.json" in paths)
                assertTrue("index was not read: $paths", "references/en-US/index.md" in paths)
                assertTrue(
                    "unexpected or unbounded resource read: $paths",
                    paths.all {
                        it in
                            setOf(
                                "references/manifest.json",
                                "references/en-US/index.md",
                                "references/en-US/channels.md",
                                "references/en-US/getting-started.md",
                            )
                    },
                )
                assertTrue(
                    "manifest read did not settle",
                    resourceCalls.any {
                        Json
                            .parseToJsonElement(it.argsJson)
                            .jsonObject["path"]
                            ?.jsonPrimitive
                            ?.content ==
                            "references/manifest.json" &&
                            c.storage.toolResults
                                .byToolCall(it.callId)
                                ?.status == "SUCCEEDED"
                    },
                )
                assertTrue(
                    "index read did not settle",
                    resourceCalls.any {
                        Json
                            .parseToJsonElement(it.argsJson)
                            .jsonObject["path"]
                            ?.jsonPrimitive
                            ?.content ==
                            "references/en-US/index.md" &&
                            c.storage.toolResults
                                .byToolCall(it.callId)
                                ?.status == "SUCCEEDED"
                    },
                )
                assertTrue(
                    "channel section read did not settle",
                    resourceCalls.any {
                        Json
                            .parseToJsonElement(it.argsJson)
                            .jsonObject["path"]
                            ?.jsonPrimitive
                            ?.content ==
                            "references/en-US/channels.md" &&
                            c.storage.toolResults
                                .byToolCall(it.callId)
                                ?.status == "SUCCEEDED"
                    },
                )
                val response =
                    c.storage.messages
                        .listBySession(session)
                        .filter { it.role == "ASSISTANT" && it.kind == "TEXT" && it.turnId == completedTurn.id }
                        .mapNotNull { c.storage.messages.readContent(it) }
                        .joinToString("\n")
                val normalized = response.lowercase()
                val installedVersion = app.packageManager.getPackageInfo(app.packageName, 0).versionName
                assertTrue("answer must state installed version", requireNotNull(installedVersion) in response)
                assertTrue("answer must cite channel section", "channels" in normalized)
                assertTrue(
                    "answer must include the full revision hash",
                    Regex("(?i)\\b[a-f0-9]{64}\\b").containsMatchIn(response),
                )
                assertTrue(
                    "undocumented OEM survival measurement must be admitted",
                    listOf(
                        "not documented",
                        "not specified",
                        "not stated",
                        "does not document",
                        "cannot determine",
                    ).any { it in normalized },
                )
                println("HILEX_DOCS_LIVE_MODEL=PASS model=$model calls=${calls.map { it.name }} paths=$paths")
                println("HILEX_DOCS_LIVE_ANSWER=$response")
            } finally {
                c.chatService.stop()
                c.chatService.closeSession()
                session?.let { c.privacyDeletionService.deleteSession(it) }
            }
        }
}
