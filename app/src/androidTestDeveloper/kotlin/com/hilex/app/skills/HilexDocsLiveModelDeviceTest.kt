package com.hilex.app.skills

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.eval.awaitModelTurnOutcome
import com.hilex.app.eval.builtInEvaluationProvider
import com.hilex.app.eval.requireLiveEvaluation
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.submitLiveTestMessage
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SafetyProfile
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
                c.chatService.openTestSessionControl(session, AgentMode.ACT)
                val turnId =
                    c.chatService.submitLiveTestMessage(
                        session,
                        "Use Hilex's built-in versioned user guide only. Discover it, read its manifest and " +
                            "index, then read the relevant section. State the documented preview version, " +
                            "distribution(s), exact section ID and heading, full guide revision hash, and " +
                            "whether the channel section says the preview is debug-signed or store-ready. " +
                            "Also state the measured maximum background survival time on OnePlus. " +
                            "If the guide does not document that, state that it is not documented; do not infer. " +
                            "Do not use the web, phone, other apps, or perform actions.",
                    )
                val completedTurn = awaitModelTurnOutcome(c.storage, turnId)
                check(
                    completedTurn.state == "COMPLETED",
                ) { "model turn ended ${completedTurn.state}: ${completedTurn.errorCode}" }
                val calls = c.storage.toolCalls.listByTurn(completedTurn.id)
                val guideReads =
                    calls.filter { call ->
                        call.name == "skills_read" &&
                            Json
                                .parseToJsonElement(call.argsJson)
                                .jsonObject["name"]
                                ?.jsonPrimitive
                                ?.content ==
                            "hilex-docs"
                    }
                assertTrue(
                    "model must load the guide instructions",
                    guideReads.any {
                        "path" !in Json.parseToJsonElement(it.argsJson).jsonObject &&
                            c.storage.toolResults
                                .byToolCall(it.callId)
                                ?.status == "SUCCEEDED"
                    },
                )
                val resourceCalls = guideReads.filter { "path" in Json.parseToJsonElement(it.argsJson).jsonObject }
                val paths =
                    resourceCalls.map {
                        Json
                            .parseToJsonElement(
                                it.argsJson,
                            ).jsonObject
                            .getValue("path")
                            .jsonPrimitive.content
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
