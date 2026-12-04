package com.hilex.app.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.hilex.app.FloatingChatActivity
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.ui.container
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.plugin.PluginTaskIdentity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class PendingQuestionHostsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val container get() = compose.container()
    private val questions get() = requireNotNull(container.userQuestions)
    private val owner = "questions-${UUID.randomUUID()}"
    private val other = "$owner-other"
    private val first = "$owner-1"
    private val second = "$owner-2"
    private val third = "$other-1"

    @Test fun laterPreservesNonFirstQuestionAcrossSessionsAndBothHosts() =
        runBlocking {
            compose.resetDeterministicUiState()
            try {
                seed(owner, first to "Destination?", second to "Format?")
                seed(other, third to "Format?")
                openSession(owner)
                waitForText("Destination?")
                later()
                verifyCount(first, 1, 2, "Destination?")
                verifyCount(second, 2, 2, "Format?")
                selectSecond()
                openSession(other)
                waitForText("Format?")
                compose.onNodeWithText("Compact").assertIsNotSelected()
                later()
                verifyCount(third, 1, 1, "Format?")
                compose.onNodeWithTag(tag(second)).assertDoesNotExist()
                openSession(owner)
                waitForEntry(second)
                compose.activityRule.scenario.recreate()
                waitForEntry(second)
                verifyFloatingHandoff()
                assertEquals(listOf(first, second), questions.pending(owner).map { it.id })
                assertEquals(listOf(third), questions.pending(other).map { it.id })
                for (id in listOf(first, second, third)) {
                    assertNull(container.storage.messages.find("dismiss:$id"))
                    assertNull(container.storage.sessionInputs.get("answer:$id"))
                }
            } finally {
                compose.runOnUiThread { FloatingChatActivity.collapse() }
                container.chatService.closeSession()
                for (session in listOf(owner, other)) {
                    if (container.storage.sessions.find(session) != null) {
                        container.storage.sessions.archive(session, System.currentTimeMillis())
                    }
                }
            }
        }

    private fun seed(
        session: String,
        vararg rows: Pair<String, String>,
    ) {
        val now = System.currentTimeMillis()
        container.storage.sessions.create(session, session, null, null, now)
        container.storage.sessionPermissionConfigs.setForSession(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            now,
        )
        for ((id, prompt) in rows) {
            val args =
                buildJsonObject {
                    put("question", prompt)
                    put("options", buildJsonArray { add(JsonPrimitive("Compact")) })
                }
            questions.offer(id, session, null, args)
        }
    }

    private fun verifyFloatingHandoff() {
        val collapse = compose.activity.getString(R.string.floating_chat_collapse)
        val context = compose.activity.applicationContext
        // Native-button admission is covered separately; here both real Activity hosts share one draft.
        compose.runOnUiThread { FloatingChatActivity.open(context, PluginTaskIdentity(owner, "host-handoff")) }
        waitForText(collapse)
        waitForEntry(second)
        compose.onNodeWithTag(tag(second)).performScrollTo().performClick()
        compose.onNodeWithText("Compact").assertIsSelected().performClick()
        later()
        compose.onNodeWithText(collapse).performClick()
        compose.waitUntil(10_000) { !FloatingChatActivity.expanded.value }
        waitForEntry(second)
        compose.onNodeWithTag(tag(second)).performScrollTo().performClick()
        compose.onNodeWithText("Compact").assertIsNotSelected()
        later()
    }

    private fun selectSecond() {
        compose.onNodeWithTag(tag(second)).performScrollTo().performClick()
        compose.onNodeWithText("Format?").assertIsDisplayed()
        compose.onNodeWithText("Compact").performClick().assertIsSelected()
        later()
    }

    private fun openSession(session: String) {
        container.chatService.openSession(session)
        compose.waitUntil(10_000) { container.chatService.screen.value.openSessionId == session }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
    }

    private fun waitForEntry(id: String) {
        val title = compose.activity.getString(R.string.user_question_title)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag(tag(id)).fetchSemanticsNodes().size == 1
        }
    }

    private fun verifyCount(
        id: String,
        index: Int,
        count: Int,
        prompt: String,
    ) {
        waitForEntry(id)
        compose
            .onNodeWithTag(tag(id))
            .performScrollTo()
            .assertTextEquals(compose.activity.getString(R.string.user_question_pending, index, count, prompt))
    }

    private fun later() {
        val label = compose.activity.getString(R.string.user_question_later)
        compose.onNodeWithText(label).performClick()
    }

    private fun tag(id: String) = "pending-question-$id"
}
