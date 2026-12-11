package com.hilex.app.plugin

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.eval.builtInEvaluationProvider
import com.hilex.app.eval.requireLiveEvaluation
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.sendTestMessage
import com.hilex.core.model.AgentMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Built-in inference on synthetic and native guidance. */
class PluginSkillModelDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test
    @Suppress("LongMethod") // One explicit profile, bounded real task, assertions and owned cleanup.
    fun modelReadsTheSelectedNativeGuideThroughNormalSkillTools() =
        runBlocking {
            requireLiveEvaluation()
            val model = BuiltInModel.MODEL_ID
            val c = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
            val provider = builtInEvaluationProvider()
            var session: String? = null
            try {
                val id = c.chatService.createSession("Native guide model fixture", provider, model)
                session = id
                c.pluginService.selectFromUser(id, "bundled-plugin:chat-reply", true)
                c.chatService.openTestSessionControl(id, AgentMode.ACT, TurnBudgets(maxOutputTokens = 32768))
                c.chatService.sendTestMessage(
                    id,
                    "This is a read-only plugin documentation check. Call skills_list, find chat-reply, " +
                        "then call skills_read with its current skill selector. " +
                        "Report its first Markdown heading. " +
                        "Do not call any phone tool, send messages, or modify files.",
                )
                val deadline = android.os.SystemClock.elapsedRealtime() + 180000
                while (android.os.SystemClock.elapsedRealtime() < deadline &&
                    c.storage.turns
                        .listBySession(id)
                        .lastOrNull()
                        ?.let { TurnState.valueOf(it.state).isTerminal } != true
                ) {
                    delay(250)
                }
                val turn =
                    c.storage.turns
                        .listBySession(id)
                        .last()
                assertEquals(turn.errorCode, "COMPLETED", turn.state)
                val calls = c.storage.toolCalls.listByTurn(turn.id)
                assertTrue(calls.any { it.name == "skills_list" })
                assertTrue(calls.any { it.name == "skills_read" && it.state == "COMPLETED" })
                assertTrue(calls.none { it.name.startsWith("ui_") || it.name == "chat.reply" })
                println("PLUGIN_SKILL_MODEL=PASS calls=${calls.size}")
            } finally {
                session?.let {
                    c.storage.turns
                        .listBySession(it)
                        .lastOrNull()
                        ?.let { turn -> c.chatService.stopTurn(turn.id) }
                    c.chatService.closeSession()
                    c.storage.deleteSessionPermanently(it)
                }
            }
        }
}
