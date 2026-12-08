package com.hilex.app.ui

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import com.hilex.app.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class FileConversationHandoffDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun currentAndNewDestinationsStageWithoutSendingOrChangingOriginal() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val chat = compose.container().chatService
            var current: String? = null
            compose.runOnIdle { current = chat.newUnassignedDraft() }
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.screen.value.openSessionId == current }
            val file = compose.activity.filesDir.resolve("workspaces/app/work/handoff-${UUID.randomUUID()}.txt")
            file.parentFile?.mkdirs()
            file.writeText("Original input")
            try {
                val uri =
                    FileProvider.getUriForFile(
                        compose.activity,
                        "${compose.activity.packageName}.fileprovider",
                        file,
                        "资料.txt",
                    )
                var opened: String? = null
                val handoff = FileConversationHandoff(chat) { opened = it }
                assertTrue(handoff.attach(uri.toString(), current, false))
                awaitRetainedAttachment(chat, requireNotNull(current), file)
                assertEquals(current, opened)
                assertEquals(
                    "资料.txt",
                    chat.screen.value.pendingAttachments
                        .single()
                        .fileName,
                )
                assertTrue(
                    chat.screen.value.messages
                        .isEmpty(),
                )
                assertNull(chat.screen.value.activeTurn)
                val beforeHandoff = handoffState(chat, requireNotNull(current))
                val attachedToNew = handoff.attach(uri.toString(), current, true)
                assertTrue(
                    "New handoff rejected; before=$beforeHandoff; after=${handoffState(chat, requireNotNull(current))}",
                    attachedToNew,
                )
                awaitRetainedAttachment(chat, requireNotNull(opened), file)
                assertNotEquals(current, opened)
                assertFalse(chat.screen.value.isDraft)
                assertTrue(
                    chat.screen.value.messages
                        .isEmpty(),
                )
                assertNull(chat.screen.value.activeTurn)
                assertEquals("Original input", file.readText())
            } finally {
                file.delete()
            }
        }

    @Test fun targetAuthorityAcceptsNewDraftWithoutWaitingForPresentationAndRejectsReplacement() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val chat = compose.container().chatService
            compose.runOnIdle {
                val oldProjection = chat.screen.value
                val created = requireNotNull(chat.newUnassignedDraft())
                // Keep the pre-creation projection deliberately stale. Navigation must not consult it.
                assertNotEquals(created, oldProjection.openSessionId)
                val staleProjectionGuard = NavigationCompletion({ oldProjection.openSessionId == created })
                assertFalse(
                    staleProjectionGuard.complete { error("The stale projection cannot authorize this target") },
                )
                assertTrue(chat.isCurrentConversation(created))
                var opened = 0
                val valid = NavigationCompletion({ chat.isCurrentConversation(created) })
                assertTrue(valid.complete { opened++ })
                assertFalse(valid.complete { opened++ })
                val late = NavigationCompletion({ chat.isCurrentConversation(created) })
                val replacement = requireNotNull(chat.newUnassignedDraft())
                assertFalse(late.complete { opened++ })
                assertTrue(chat.isCurrentConversation(replacement))
                val departed = NavigationCompletion({ chat.isCurrentConversation(replacement) })
                departed.invalidate()
                assertFalse(departed.complete { opened++ })
                assertEquals(1, opened)
            }
        }

    @Test fun staleDestinationCannotAttachToAnotherConversation() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val chat = compose.container().chatService
            var original: String? = null
            var replacement: String? = null
            compose.runOnIdle { original = chat.newUnassignedDraft() }
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.screen.value.openSessionId == original }
            var navigated = false
            val handoff = FileConversationHandoff(chat) { navigated = true }
            compose.runOnIdle {
                replacement = chat.newUnassignedDraft()
            }
            assertFalse(handoff.attach("content://unavailable", original, false))
            assertFalse(handoff.attach("content://unavailable", original, true))
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.screen.value.openSessionId == replacement }
            assertFalse(handoff.attach("content://unavailable", replacement, false) { false })
            assertFalse(handoff.attach("content://unavailable", replacement, true) { false })
            assertFalse(navigated)
            assertEquals(replacement, chat.screen.value.openSessionId)
            assertTrue(
                chat.screen.value.pendingAttachments
                    .isEmpty(),
            )
        }

    /** A visible metadata row precedes automatic retention/import; never race its preparation owner. */
    private fun awaitRetainedAttachment(
        chat: com.hilex.feature.conversation.application.ChatService,
        sessionId: String,
        original: java.io.File,
    ) {
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            val screen = chat.screen.value
            chat.isCurrentConversation(sessionId) && screen.openSessionId == sessionId &&
                !screen.isDraft && !draftInput(chat).drafts.preparing && screen.pendingAttachments.size == 1
        }
        val storage = compose.container().storage
        assertNotNull(storage.sessions.find(sessionId))
        val pending =
            chat.screen.value.pendingAttachments
                .single()
        val artifact = storage.artifacts.listBySession(sessionId).single { it.id == pending.id }
        assertEquals(original.length(), artifact.size)
        assertEquals(
            com.hilex.core.storage.content.FileContentStore
                .sha256Hex(original),
            artifact.sha256,
        )
        assertTrue(storage.turns.listBySession(sessionId).isEmpty())
    }

    private fun draftInput(
        chat: com.hilex.feature.conversation.application.ChatService,
    ): com.hilex.feature.conversation.application.ComposerInputState {
        val field = chat.javaClass.getDeclaredField("inputState").apply { isAccessible = true }
        return field.get(chat) as com.hilex.feature.conversation.application.ComposerInputState
    }

    private fun handoffState(
        chat: com.hilex.feature.conversation.application.ChatService,
        expected: String,
    ): String {
        val input = draftInput(chat)
        return "current=${chat.isCurrentConversation(expected)},draft=${chat.screen.value.isDraft}," +
            "preparing=${input.drafts.preparing},attachments=${chat.screen.value.pendingAttachments.size}"
    }
}
