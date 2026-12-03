package com.hilex.app.chat

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.helix.core.model.NormalizedEndpoint
import com.helix.core.model.ProviderProtocol
import com.hilex.app.HelixApplication
import com.hilex.app.provider.ProviderDraft
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device regression for the chat screen refresh's STALE-SESSION contract (found while
 * de-flaking the approval device tests, which open sessions seeded by id):
 *
 * [com.hilex.app.AppContainer] exposes `openSession(id)` as a public service entry and the
 * refresh that follows it runs ASYNCHRONOUSLY on the chat service's work scope. The open id
 * is in-memory (never persisted), so a refresh can legitimately observe an id whose row does
 * not exist — opened by id before the row was persisted, or orphaned by a storage loss
 * (sessions are archived, never deleted, but a future retention wipe would orphan it too).
 *
 * The contract under test: such a refresh DEGRADES to the session list
 * (`openSessionId -> null`) and never throws. Before the fix, `refreshScreen` resolved the
 * id straight into `SessionRepository.resolve`, which throws for an unknown id — an uncaught
 * exception on that IO coroutine KILLS THE WHOLE APP PROCESS (observed: `FATAL EXCEPTION:
 * DefaultDispatcher-worker` with `IllegalArgumentException: session not found: flow-session`
 * while the device suite opened a not-yet-seeded session).
 */
@RunWith(AndroidJUnit4::class)
class ChatSessionLifecycleDeviceTest {
    private lateinit var container: com.hilex.app.AppContainer

    /** Per-run suffix: the device Room persists across test runs — ids must be unique. */
    private val run = System.nanoTime()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        container = (app as HelixApplication).appContainer
    }

    @Test
    fun openingARealSessionShowsIt() {
        val sessionId = "lifecycle-real-$run"
        container.storage.sessions.create(sessionId, "lifecycle real", null, null, System.currentTimeMillis())
        container.chatService.openSession(sessionId)
        // The refresh runs on the service's work scope: poll (bounded) for it to land.
        awaitOpenSession(sessionId)
        assertEquals(sessionId, container.chatService.screen.value.openSessionId)
    }

    @Test
    fun queuedUnknownRefreshCannotCloseTheLastSelectedRealSession() {
        val sessionId = "lifecycle-last-$run"
        container.storage.sessions.create(sessionId, "latest", null, null, System.currentTimeMillis())
        repeat(30) { index ->
            container.chatService.openSession("missing-$run-$index")
            container.chatService.openSession(sessionId)
        }
        awaitOpenSession(sessionId)
        repeat(20) {
            Thread.sleep(50)
            assertEquals(sessionId, container.chatService.screen.value.openSessionId)
        }
    }

    @Test
    fun queuedPersistedRefreshCannotDiscardTheLastSelectedDraft() {
        val chat = container.chatService
        val instrumentation =
            androidx.test.platform.app.InstrumentationRegistry
                .getInstrumentation()
        repeat(30) { index ->
            instrumentation.runOnMainSync {
                chat.openSession("missing-draft-$run-$index")
                chat.newUnassignedDraft()
            }
            chat.onRecoveryCompleted()
        }
        val deadline = System.currentTimeMillis() + 10_000
        var confirmed: String? = null
        while (confirmed == null && System.currentTimeMillis() < deadline) {
            val screen = chat.screen.value
            val candidate = screen.openSessionId
            // Confirm the projection names the actual current draft, not the preceding queued frame.
            // Clearing an already-empty directory neither creates a row nor changes the open identity.
            if (screen.isDraft && candidate != null &&
                runBlocking { chat.setSessionDirectory(null, candidate).await() }
            ) {
                confirmed = candidate
            } else {
                Thread.sleep(20)
            }
        }
        val selected = requireNotNull(confirmed) { "The explicit new conversation must remain an ephemeral draft" }
        repeat(20) {
            Thread.sleep(50)
            assertTrue(chat.screen.value.isDraft)
            assertEquals(selected, chat.screen.value.openSessionId)
            assertNull(container.storage.sessions.find(selected))
        }
    }

    @Test
    fun openingAnUnknownSessionDegradesToTheSessionListWithoutCrashing() {
        // Never persisted. Before the fix this killed the app process during the async
        // refresh; the test dying with it would be the regression.
        val ghost = "lifecycle-ghost-$run"
        container.chatService.openSession(ghost)
        // Self-heal: the refresh must settle on the session list (no open session).
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (container.chatService.screen.value.openSessionId == null) return
            Thread.sleep(50)
        }
        val actual = container.chatService.screen.value.openSessionId
        assertNull("a refresh of an unknown session id must degrade to the session list, was: $actual", actual)
    }

    @Test
    fun providerFreeSessionAndShareDraftNeverRetainThePreviousSelectedModel() {
        val providerId = createModelProvider()
        val bound = "lifecycle-bound-$run"
        val unbound = "lifecycle-unbound-$run"
        try {
            container.storage.sessions.create(bound, "bound", providerId, "fixture", System.currentTimeMillis())
            container.storage.sessions.create(unbound, "unbound", null, null, System.currentTimeMillis())
            container.chatService.openSession(bound)
            awaitOpenSession(bound)
            assertEquals(
                providerId,
                container.chatService.screen.value.selectedModel
                    ?.providerId,
            )
            container.chatService.openSession(unbound)
            awaitOpenSession(unbound)
            assertNull(
                "unbound session must not inherit a previous model",
                container.chatService.screen.value.selectedModel,
            )
            container.chatService.openSession(bound)
            awaitOpenSession(bound)
            container.chatService.acceptShareDraft("share-$run", emptyList(), emptyList())
            val deadline = System.currentTimeMillis() + 10_000
            while (container.chatService.screen.value.shareDraftText != "share-$run" &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(50)
            }
            val draft = container.chatService.screen.value
            assertEquals("share-$run", draft.shareDraftText)
            assertNull("share draft must offer explicit provider binding", draft.selectedModel)
            assertNull(
                container.storage.sessions
                    .resolve(requireNotNull(draft.openSessionId))
                    .providerId,
            )
        } finally {
            container.chatService.closeSession()
            runBlocking { container.providerService.delete(providerId) }
        }
    }

    @Test
    fun providerRenameUpdatesRowsWithoutChangingOpenSelection() {
        val providerId = createModelProvider()
        val sessionId = "lifecycle-provider-refresh-$run"
        try {
            container.storage.sessions.create(sessionId, "refresh", providerId, "fixture", System.currentTimeMillis())
            container.chatService.openSession(sessionId)
            awaitOpenSession(sessionId)
            runBlocking {
                container.providerService.update(
                    providerId,
                    modelProviderDraft().copy(displayName = "renamed-$run"),
                    null,
                )
            }
            val deadline = System.currentTimeMillis() + 10_000
            while (container.providerService.rows.value
                    .firstOrNull { it.id == providerId }
                    ?.displayName != "renamed-$run" &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(50)
            }
            assertEquals(
                "renamed-$run",
                container.providerService.rows.value
                    .firstOrNull { it.id == providerId }
                    ?.displayName,
            )
            assertEquals(
                providerId,
                container.chatService.screen.value.selectedModel
                    ?.providerId,
            )
            assertEquals(sessionId, container.chatService.screen.value.openSessionId)
            assertEquals(
                "fixture",
                container.chatService.screen.value.selectedModel
                    ?.model,
            )
        } finally {
            container.chatService.closeSession()
            runBlocking { container.providerService.delete(providerId) }
        }
    }

    @Test
    fun newConversationInheritsExactCurrentModelAndUnboundStaysEmpty() {
        val providerId = createModelProvider()
        val sessionId = "lifecycle-inherit-$run"
        try {
            container.storage.sessions.create(
                sessionId,
                "inherit",
                providerId,
                "different-model",
                System.currentTimeMillis(),
            )
            container.chatService.refreshSessions()
            val deadline = System.currentTimeMillis() + 10_000
            while (container.chatService.sessions.value
                    .none { it.id == sessionId } &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(50)
            }
            container.chatService.openSession(sessionId)
            awaitOpenSession(sessionId)
            container.chatService.newUnassignedDraft()
            assertTrue(runBlocking { container.chatService.saveDraftForGoal("inherited fixture") })
            val inherited =
                container.storage.sessions.resolve(
                    requireNotNull(container.chatService.screen.value.openSessionId),
                )
            assertEquals(providerId, inherited.providerId)
            assertEquals("different-model", inherited.modelId)
            // No open conversation inherits the saved draft preference. An explicitly unbound
            // source is a different contract: it must remain unbound even on a configured device.
            val unboundId = "lifecycle-unbound-$run"
            container.storage.sessions.create(unboundId, "unbound", null, null, System.currentTimeMillis())
            container.chatService.refreshSessions()
            val indexed = System.currentTimeMillis() + 10_000
            while (container.chatService.sessions.value
                    .none { it.id == unboundId } &&
                System.currentTimeMillis() < indexed
            ) {
                Thread.sleep(50)
            }
            container.chatService.openSession(unboundId)
            awaitOpenSession(unboundId)
            container.chatService.newUnassignedDraft()
            assertTrue(runBlocking { container.chatService.saveDraftForGoal("empty fixture") })
            val empty =
                container.storage.sessions.resolve(
                    requireNotNull(container.chatService.screen.value.openSessionId),
                )
            assertNull(empty.providerId)
            assertNull(empty.modelId)
        } finally {
            container.chatService.closeSession()
            runBlocking { container.providerService.delete(providerId) }
        }
    }

    private fun createModelProvider(): String =
        runBlocking {
            container.providerService.create(
                modelProviderDraft(),
                apiKey = null,
            )
        }

    private fun modelProviderDraft() =
        ProviderDraft(
            templateId = null,
            displayName = "badge-$run",
            protocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
            endpoint = NormalizedEndpoint.parse("https://badge.invalid/v1"),
            model = "fixture",
            headersJson = "{}",
            credentialRequired = false,
        )

    /** Bounded poll until [expected] is the open session (the refresh is asynchronous). */
    private fun awaitOpenSession(expected: String) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (container.chatService.screen.value.openSessionId == expected) return
            Thread.sleep(50)
        }
        val actual = container.chatService.screen.value.openSessionId
        assertTrue("the refresh must land on the opened session, was: $actual", actual == expected)
    }
}
