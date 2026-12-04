package com.hilex.app.plugin

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.ProviderDraft
import com.hilex.core.model.AgentMode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.model.input.InputSkillActivation
import com.hilex.extensions.plugin.PluginPackageReader
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class SkillUserInvocationModelDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test
    @Suppress("LongMethod") // Explicit bounded loopback profile and synthetic package ownership.
    fun onlyTrustedAcceptedInputMakesUserOnlySkillReadable() =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            val port = requireNotNull(args.getString("pluginSkillPort")).toInt()
            val model = requireNotNull(args.getString("pluginSkillModel"))
            val c = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
            val provider =
                c.providerService.create(
                    ProviderDraft(
                        null,
                        "Invocation fixture",
                        ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                        NormalizedEndpoint.parse("http://127.0.0.1:$port/v1"),
                        model,
                        "{}",
                        false,
                    ),
                    null,
                )
            val name = "user-flow-${UUID.randomUUID()}"
            val bundle =
                PluginPackageReader().parse(
                    mapOf(
                        ".claude-plugin/plugin.json" to """{"name":"$name"}""".toByteArray(),
                        "skills/$name/SKILL.md" to
                            (
                                "---\nname: $name\ndescription: Synthetic read-only guide\n" +
                                    "disable-model-invocation: true\n---\n# User-only workflow\n" +
                                    "Report the user's parameter without external actions."
                            ).toByteArray(),
                    ),
                )
            check(c.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
            val installed = c.pluginService.install(bundle, "fixture:$name")
            val id = c.chatService.createSession("Invocation model fixture", provider, model)
            val key = installed.skills.single()
            try {
                c.pluginService.selectFromUser(id, installed.id, true)
                assertTrue(c.skillRepository.listForModel(id, "fake").none { it.key == key })
                val unavailable = c.pluginService.componentReadiness(installed, id, "fake").copy(selected = true)
                assertTrue(unavailable.modelFacts().toString().contains("REQUEST_UNAVAILABLE"))
                assertThrows(IllegalArgumentException::class.java) { c.skillRepository.read(key, id, "fake") }
                val activation = c.skillRepository.prepareUserActivation(key, id, "中文参数")
                c.chatService.openTestSessionControl(id, AgentMode.ACT, TurnBudgets(maxOutputTokens = 32768))
                val prompt =
                    "Read-only check: call skills_read for ${key.name} using its current skill selector. " +
                        "Report the first heading and my parameter. " +
                        "No external actions."
                val input =
                    InputSkillActivation(key.source.name, key.name, key.snapshotHash, activation.arguments, key.ownerId)
                val submission =
                    ChatSubmission(id, 0, UUID.randomUUID().toString(), prompt, skillActivations = listOf(input))
                c.chatService.sendSubmission(submission).await()
                val deadline = android.os.SystemClock.elapsedRealtime() + 180000

                fun terminal(): Boolean =
                    c.storage.turns.listBySession(id).lastOrNull()?.let {
                        TurnState.valueOf(it.state).isTerminal
                    } == true
                while (android.os.SystemClock.elapsedRealtime() < deadline && !terminal()) delay(250)
                val turn =
                    c.storage.turns
                        .listBySession(id)
                        .last()
                assertEquals(turn.errorCode, "COMPLETED", turn.state)
                val calls = c.storage.toolCalls.listByTurn(turn.id)
                assertTrue(calls.any { it.name == "skills_read" && it.state == "COMPLETED" })
                assertTrue(c.skillRepository.listForModel(id, "another-turn").none { it.key == key })
                println("USER_SKILL_MODEL=PASS")
            } finally {
                c.storage.turns
                    .listBySession(id)
                    .lastOrNull()
                    ?.let { c.chatService.stopTurn(it.id) }
                c.chatService.closeSession()
                c.pluginService
                    .list()
                    .filter { it.id == installed.id }
                    .forEach(c.pluginService::remove)
                c.storage.deleteSessionPermanently(id)
                c.providerService.delete(provider)
            }
        }
}
