package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.HelixApplication
import com.hilex.app.composition.ConversationComposition
import com.hilex.app.infrastructure.chat.AttachmentStagingSupport
import com.hilex.app.internal.InMemoryLineStore
import com.hilex.app.language.AppLanguage
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.profile.SafetyProfileStore
import com.hilex.app.provider.ProviderFactory
import com.hilex.app.provider.ProviderService
import com.hilex.app.provider.ProviderTestStatusStore
import com.hilex.app.sendTestMessage
import com.hilex.app.test.ForegroundDeviceTestHost
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.repository.ProviderConfigSpec
import com.hilex.core.storage.repository.SessionInputState
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.application.attachment.AttachmentContext
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.feature.conversation.input.ComposerEditClock
import com.hilex.feature.files.AttachmentImporter
import com.hilex.feature.files.SafImportPipeline
import com.hilex.feature.files.SafSourceMetadata
import com.hilex.feature.files.SafSourceOpener
import com.hilex.provider.api.CapabilitySource
import com.hilex.provider.api.CredentialLookup
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * HXA-049 (ADR-0014) device acceptance for the chat-attachment send path's fail-closed
 * re-verification and egress-target binding, on real Room + real workspace files:
 *
 * - RETRY RE-VERIFICATION: a retry of a turn whose user message bound an attachment re-verifies
 *   the durable artifact file against the bound SHA-256 snapshot and blocks fail-closed (NO new
 *   turn) when the file was tampered with or deleted; an unchanged file retries exactly as before.
 * - EGRESS BINDING: the per-send confirmation is bound to the exact provider+origin shown in the
 *   disclosure dialog — an endpoint edit between the dialog and the confirm tap blocks with
 *   「出网目标已变化，请重新发送」 and starts no turn; an unchanged target proceeds, clears the
 *   staged list and persists the `message_attachments` binding.
 *
 * The model never runs: the [WireClient] fails fast, so a confirmed send turn reaches the FAILED
 * terminal deterministically — exactly the state the retry button targets. No real network is
 * touched and no real path ever crosses into UI/logs/audit/model state.
 */
@RunWith(AndroidJUnit4::class)
class ChatServiceAttachmentRetryDeviceTest : ForegroundDeviceTestHost() {
    /** The fake SAF uri -> the local file it serves (uri is never a real path). */
    private val sourceFiles = HashMap<String, File>()

    @Test
    @Suppress("LongMethod") // Production send, failure, explicit continuation and wire assertions share one fixture.
    fun budgetContinuationSendsSavedHistoryInsteadOfReplayingTheOriginalRequest() {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val fixture =
            newFixture(ApplicationProvider.getApplicationContext(), observeRequest = {
                requests.add(it.body!!.toString(Charsets.UTF_8))
            })
        try {
            openSessionWithStagedAttachment(fixture, "unchanged attachment")
            sendToDisclosure(fixture)
            confirmUntilTurnFails(fixture)
            Thread.sleep(SETTLE_MILLIS)
            val stopped =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .single()
            fixture.storage.messages.append(
                "settled-note",
                SESSION_ID,
                stopped.id,
                "ASSISTANT",
                "TEXT",
                "COMPLETED_WORK_SENTINEL",
            )
            fixture.storage.turns.updateState(
                stopped,
                TurnState.FAILED,
                stopped.stepCount,
                stopped.endedAt,
                "TURN_TOTAL_TOKEN_LIMIT",
            )
            fixture.service.openSession(SESSION_ID)
            await(fixture, "continuation becomes available") {
                fixture.service.screen.value.activeTurn
                    ?.continueFromResults ==
                    true
            }
            fixture.service.retry()
            await(fixture, "new turn sends the retained result") { requests.size >= 2 }
            val outgoing = requests.last()
            assertTrue("saved completed work must be in the wire request", outgoing.contains("COMPLETED_WORK_SENTINEL"))
            assertTrue("explicit continuation must replace replay", outgoing.contains("已结算的工具结果"))
            val turns = fixture.storage.turns.listBySession(SESSION_ID)
            assertEquals(2, turns.size)
            assertEquals("TURN_TOTAL_TOKEN_LIMIT", turns.first().errorCode)
            await(fixture, "continued turn settles") {
                fixture.storage.turns.listBySession(SESSION_ID).all {
                    it.state ==
                        "FAILED"
                }
            }
            assertEquals(
                2,
                fixture.storage.messages
                    .listBySession(SESSION_ID)
                    .count { it.role == "USER" },
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    @Suppress("LongMethod") // One real busy-turn handoff proves durable attachment ownership and deduplication.
    fun busySessionQueuesApprovedAttachmentAndDeliversItExactlyOnceAfterCompletion() =
        kotlinx.coroutines.runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val wire = QueueCompletionWire()
            val fixture = newFixture(context, wireClient = wire)
            try {
                val source = File(context.cacheDir, "source-${UUID.randomUUID()}.txt")
                source.writeText(QUEUED_ATTACHMENT_BODY)
                sourceFiles[URI_KEY] = source
                fixture.storage.sessions.create(
                    SESSION_ID,
                    "attachment retry",
                    PROVIDER_ID,
                    "model-x",
                    System.currentTimeMillis(),
                )
                fixture.service.openSession(SESSION_ID)
                await(fixture, "owned session opens") { fixture.service.screen.value.openSessionId == SESSION_ID }
                fixture.service.sendTestMessage(FIRST_ACTIVE_TEXT)
                kotlinx.coroutines.withTimeout(AWAIT_TIMEOUT_MILLIS) { wire.firstRequestOpened.await() }

                fixture.service.stageAttachment(URI_KEY)
                await(fixture, "the follow-up attachment stages while the first turn is active") {
                    fixture.service.screen.value.pendingAttachments.size == 1
                }
                fixture.service.sendTestMessage(QUEUED_ATTACHMENT_TEXT)
                await(fixture, "the queued attachment disclosure is shown") {
                    fixture.service.screen.value.pendingDisclosure != null
                }
                val submission = requireNotNull(fixture.service.pendingComposerSubmission())
                val receipt = fixture.service.confirmSubmission(submission).await()
                assertTrue(receipt.outcome is ChatSubmissionOutcome.Enqueued)
                val inputId = (receipt.outcome as ChatSubmissionOutcome.Enqueued).inputId
                val queued = requireNotNull(fixture.storage.sessionInputs.get(inputId))
                assertEquals(SessionInputState.PENDING, queued.state)
                assertEquals(1, queued.attachments.size)
                assertTrue(
                    fixture.service.screen.value.pendingAttachments
                        .isEmpty(),
                )
                assertTrue(
                    fixture.storage.sessionInputs
                        .readText(queued)
                        .contains(QUEUED_ATTACHMENT_TEXT),
                )
                assertEquals(1, wire.requestBodies.size)
                assertEquals(
                    1,
                    fixture.storage.messages
                        .listBySession(SESSION_ID)
                        .count { it.role == ModelRole.USER.name },
                )

                // Re-driving the same approved intent while busy resolves to the durable queue row.
                assertEquals(receipt, fixture.service.confirmSubmission(submission).await())
                assertEquals(1, wire.requestBodies.size)
                wire.releaseFirstRequest.complete(Unit)

                await(fixture, "the completed owner hands the queued attachment to one successor") {
                    val current = fixture.storage.sessionInputs.get(inputId)
                    wire.requestBodies.size == 2 &&
                        current?.state == SessionInputState.APPENDED &&
                        current.requestModelCallId != null &&
                        fixture.storage.turns
                            .listBySession(SESSION_ID)
                            .all { it.state == TurnState.COMPLETED.name }
                }
                val delivered = requireNotNull(fixture.storage.sessionInputs.get(inputId))
                val queuedMessage =
                    fixture.storage.messages
                        .listBySession(SESSION_ID)
                        .filter { it.role == ModelRole.USER.name }
                        .single {
                            fixture.storage.messages
                                .readContent(it)
                                ?.contains(QUEUED_ATTACHMENT_TEXT) == true
                        }
                val binding =
                    fixture.storage.messageAttachments
                        .listByMessage(queuedMessage.id)
                        .single()
                assertEquals(queued.attachments.single().artifactId, binding.artifactId)
                assertEquals(queued.attachments.single().boundSha256, binding.boundSha256)
                val queuedRequest = wire.requestBodies.single { it.contains(QUEUED_ATTACHMENT_TEXT) }
                org.junit.Assert.assertFalse(queuedRequest.contains(QUEUED_ATTACHMENT_BODY))
                val attachment = fixture.storage.artifacts.resolve(binding.artifactId)
                assertTrue(queuedRequest.contains(attachment.relativePath))
                assertTrue(queuedRequest.contains(binding.boundSha256))

                val acceptedAgain = fixture.service.confirmSubmission(submission).await()
                assertEquals(ChatSubmissionOutcome.Accepted(delivered.consumedTurnId!!), acceptedAgain.outcome)
                assertEquals(2, wire.requestBodies.size)
            } finally {
                wire.releaseFirstRequest.complete(Unit)
                settleAndClose(fixture)
            }
        }

    @Test
    fun immediateProviderObservationSeesAnInitializedDraftOwner() {
        val failures = mutableListOf<Throwable>()
        val job = kotlinx.coroutines.SupervisorJob()
        val scope =
            kotlinx.coroutines.CoroutineScope(
                job + kotlinx.coroutines.Dispatchers.Unconfined +
                    kotlinx.coroutines.CoroutineExceptionHandler { _, error -> failures.add(error) },
            )
        val fixture = newFixture(ApplicationProvider.getApplicationContext(), scope)
        try {
            assertTrue("constructor observers must not see uninitialized state: $failures", failures.isEmpty())
            fixture.service.newUnassignedDraft()
            assertTrue(fixture.service.screen.value.isDraft)
            assertTrue(failures.isEmpty())
        } finally {
            job.cancel()
            settleAndClose(fixture)
        }
    }

    @Test
    fun retryIsBlockedFailClosedWhenTheBoundArtifactIsTampered() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = newFixture(context)
        try {
            val artifactFile = openSessionWithStagedAttachment(fixture, "retry re-verification body one\n")
            sendToDisclosure(fixture)
            confirmUntilTurnFails(fixture)
            val turnsBeforeRetry =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size

            artifactFile.appendText("tampered\n")
            fixture.service.retry()
            await(fixture, "the tampered retry is blocked fail-closed") {
                fixture.service.screen.value.blockedReason != null
            }

            val blocked = fixture.service.screen.value.blockedReason
            assertTrue(
                "the retry must be blocked fail-closed, was: $blocked",
                blocked != null && blocked.contains("附件快照复核未通过"),
            )
            assertEquals(
                "a blocked retry must not start a new turn",
                turnsBeforeRetry,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size,
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun retryIsBlockedFailClosedWhenTheBoundArtifactIsDeleted() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = newFixture(context)
        try {
            val artifactFile = openSessionWithStagedAttachment(fixture, "retry re-verification body two\n")
            sendToDisclosure(fixture)
            confirmUntilTurnFails(fixture)
            val turnsBeforeRetry =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size

            assertTrue("the artifact file must exist to delete", artifactFile.delete())
            fixture.service.retry()
            await(fixture, "the deleted retry is blocked fail-closed") {
                fixture.service.screen.value.blockedReason != null
            }

            val blocked = fixture.service.screen.value.blockedReason
            assertTrue(
                "the retry must be blocked fail-closed, was: $blocked",
                blocked != null && blocked.contains("附件快照复核未通过"),
            )
            assertEquals(
                "a blocked retry must not start a new turn",
                turnsBeforeRetry,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size,
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun retryProceedsWhenTheBoundArtifactIsUnchanged() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = newFixture(context)
        try {
            openSessionWithStagedAttachment(fixture, "retry re-verification body three\n")
            sendToDisclosure(fixture)
            confirmUntilTurnFails(fixture)
            val turnsBeforeRetry =
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size
            assertEquals("the confirmed send must have started exactly one turn", 1, turnsBeforeRetry)

            // The turn's job may still be completing when the screen refresh lands (the
            // admission releases on job completion): a retry swallowed by the admission is
            // simply probed again until the new turn row appears.
            var probes = 0
            do {
                fixture.service.retry()
                Thread.sleep(RETRY_PROBE_MILLIS)
                probes++
            } while (
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size <= turnsBeforeRetry &&
                probes < MAX_RETRY_PROBES
            )

            assertEquals(
                "an unchanged retry must start exactly one new turn",
                turnsBeforeRetry + 1,
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .size,
            )
            await(fixture, "the retried turn terminalizes at the wire") {
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .all { it.state == TurnState.FAILED.name }
            }
            assertNull("an unchanged retry must not block", fixture.service.screen.value.blockedReason)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun confirmIsBlockedWhenTheEgressTargetDriftsAfterTheDisclosure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = newFixture(context)
        try {
            openSessionWithStagedAttachment(fixture, "retry re-verification body four\n")
            sendToDisclosure(fixture)

            // Between the dialog and the confirm tap, the provider's endpoint moved to a
            // DIFFERENT origin: the old confirmation must not open the new wire path.
            fixture.storage.providerConfigs.overwrite(fixture.providerSpec.copy(endpoint = "https://two.invalid/v1"))
            fixture.service.confirmSend()
            await(fixture, "the drifted confirmation is blocked") {
                fixture.service.screen.value.blockedReason != null
            }

            assertEquals("出网目标已变化，请重新发送", fixture.service.screen.value.blockedReason)
            assertTrue(
                "no turn may start through a drifted origin",
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .isEmpty(),
            )
            assertNull("the disclosure is NOT re-shown on drift", fixture.service.screen.value.pendingDisclosure)
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun confirmProceedsAndBindsTheAttachmentWhenTheTargetIsUnchanged() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val body = "retry re-verification body five\n"
        val fixture = newFixture(context)
        try {
            openSessionWithStagedAttachment(fixture, body)
            sendToDisclosure(fixture)
            fixture.service.confirmSend()
            await(fixture, "the confirmed send starts its turn") {
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .isNotEmpty()
            }
            await(fixture, "the confirmed turn terminalizes at the wire") {
                fixture.storage.turns
                    .listBySession(SESSION_ID)
                    .all { it.state == TurnState.FAILED.name }
            }

            assertTrue(
                "the staged list must be cleared once the approved send went out",
                fixture.service.screen.value.pendingAttachments
                    .isEmpty(),
            )
            val userMessage =
                fixture.storage
                    .messages
                    .listBySession(SESSION_ID)
                    .single { it.role == ModelRole.USER.name }
            val binding =
                fixture.storage.messageAttachments
                    .listByMessage(userMessage.id)
                    .single()
            val artifact =
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .single()
            assertEquals(artifact.id, binding.artifactId)
            assertEquals("REFERENCE", binding.purpose)
            assertEquals(
                FileContentStore.sha256Hex(body.toByteArray(Charsets.UTF_8)),
                binding.boundSha256,
            )
            val sourceName = sourceFiles[URI_KEY]!!.name
            val content = fixture.storage.messages.readContent(userMessage)
            assertTrue(
                "the model-visible user message must carry the labelled attachment block",
                content != null && content.contains(sourceName),
            )
            assertTrue(
                "the attachment block must carry the UNTRUSTED marker",
                content != null &&
                    content.contains(
                        AttachmentContext.UNTRUSTED_MARKER,
                    ),
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    @Test
    fun submissionReceiptPreservesRejectedDraftAndCannotClearAnotherSession() =
        kotlinx.coroutines.runBlocking {
            val fixture = newFixture(ApplicationProvider.getApplicationContext())
            try {
                fixture.storage.sessions.create(SESSION_ID, "Draft", null, null, 1)
                fixture.service.openSession(SESSION_ID)
                val draft = ChatSubmission(SESSION_ID, 0, "missing-provider", "keep this draft")
                assertTrue(fixture.service.saveComposerDraft(draft))
                val receipt = fixture.service.sendSubmission(draft).await()
                assertTrue(receipt.outcome is ChatSubmissionOutcome.Rejected)
                assertEquals(draft, fixture.service.loadComposerDraft(SESSION_ID))
                assertTrue(!fixture.service.acknowledgeSubmission(receipt))
                fixture.storage.sessions.create("other", "Other", null, null, 2)
                fixture.service.openSession("other")
                assertEquals(
                    "SESSION_CHANGED",
                    (
                        fixture.service
                            .sendSubmission(draft)
                            .await()
                            .outcome as
                            ChatSubmissionOutcome.Rejected
                    ).reason,
                )
                assertTrue(
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .isEmpty(),
                )
            } finally {
                settleAndClose(fixture)
            }
        }

    @Test
    fun submissionAcceptsCurrentInputWithoutSavingItFirst() =
        kotlinx.coroutines.runBlocking {
            val fixture = newFixture(ApplicationProvider.getApplicationContext())
            try {
                fixture.storage.sessions.create(SESSION_ID, "Input", PROVIDER_ID, "model-x", 1)
                fixture.service.openSession(SESSION_ID)
                assertNull(fixture.service.loadComposerDraft(SESSION_ID))
                val request = ChatSubmission(SESSION_ID, 2, "without-cache", "  current input\n")
                val receipt = fixture.service.sendSubmission(request).await()
                assertTrue(receipt.outcome is ChatSubmissionOutcome.Accepted)
                assertEquals(receipt, fixture.service.sendSubmission(request).await())
                assertEquals(
                    1,
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .size,
                )
                assertNull(fixture.service.loadComposerDraft(SESSION_ID))
            } finally {
                settleAndClose(fixture)
            }
        }

    @Test
    fun staleCachedTextDoesNotBlockCurrentSubmission() =
        kotlinx.coroutines.runBlocking {
            val fixture = newFixture(ApplicationProvider.getApplicationContext())
            try {
                fixture.storage.sessions.create(SESSION_ID, "Input", PROVIDER_ID, "model-x", 1)
                fixture.service.openSession(SESSION_ID)
                assertTrue(fixture.service.saveComposerDraft(ChatSubmission(SESSION_ID, 1, "older", "old")))
                val request = ChatSubmission(SESSION_ID, 2, "clicked-now", "current input")
                val receipt = fixture.service.sendSubmission(request).await()
                assertTrue(receipt.outcome is ChatSubmissionOutcome.Accepted)
                assertEquals(receipt, fixture.service.sendSubmission(request).await())
                assertNull(fixture.service.loadComposerDraft(SESSION_ID))
                assertEquals(
                    1,
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .size,
                )
            } finally {
                settleAndClose(fixture)
            }
        }

    @Test
    fun acceptedReceiptIsIdempotentAndOldRevisionCannotClearNewDraft() =
        kotlinx.coroutines.runBlocking {
            val fixture = newFixture(ApplicationProvider.getApplicationContext())
            try {
                fixture.storage.sessions.create(SESSION_ID, "Draft", PROVIDER_ID, "model-x", 1)
                fixture.service.openSession(SESSION_ID)
                val draft = ChatSubmission(SESSION_ID, 0, "same-intent", "hello")
                assertTrue(fixture.service.saveComposerDraft(draft))
                val first = fixture.service.sendSubmission(draft)
                val second = fixture.service.sendSubmission(draft)
                val receipt = first.await()
                assertTrue(receipt.outcome is ChatSubmissionOutcome.Accepted)
                assertEquals(receipt, second.await())
                assertEquals(receipt, fixture.service.acceptedComposerReceipt(draft))
                assertEquals(
                    1,
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .size,
                )
                val newer = draft.copy(revision = 1, clientRequestId = "next-intent", text = "new input")
                assertTrue(fixture.service.saveComposerDraft(newer))
                assertTrue(!fixture.service.acknowledgeSubmission(receipt))
                assertEquals(newer, fixture.service.loadComposerDraft(SESSION_ID))
                assertTrue(
                    fixture.service
                        .sendSubmission(draft.copy(text = "different"))
                        .await()
                        .outcome is
                        ChatSubmissionOutcome.Rejected,
                )
            } finally {
                settleAndClose(fixture)
            }
        }

    @Test
    fun confirmationReceiptBindsDraftAndDoesNotClearUntilCommitted() =
        kotlinx.coroutines.runBlocking {
            val fixture = newFixture(ApplicationProvider.getApplicationContext())
            try {
                openSessionWithStagedAttachment(fixture, "safe local file")
                val ids =
                    fixture.service.screen.value.pendingAttachments
                        .map { it.id }
                val draft = ChatSubmission(SESSION_ID, 0, "confirmed-intent", "summarize file", ids)
                assertTrue(fixture.service.saveComposerDraft(draft))
                val pending = fixture.service.sendSubmission(draft).await()
                assertEquals(ChatSubmissionOutcome.PendingConfirmation, pending.outcome)
                assertTrue(!fixture.service.acknowledgeSubmission(pending))
                assertEquals(draft, fixture.service.loadComposerDraft(SESSION_ID))
                val wrong = fixture.service.confirmSubmission(draft.copy(revision = 1)).await()
                assertTrue(wrong.outcome is ChatSubmissionOutcome.Rejected)
                assertTrue(
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .isEmpty(),
                )
                val staleCancel = fixture.service.cancelSubmission(draft.copy(revision = 1)).await()
                assertEquals("CONFIRMATION_CHANGED", (staleCancel.outcome as ChatSubmissionOutcome.Rejected).reason)
                val cancelled = fixture.service.cancelSubmission(draft).await()
                assertEquals("USER_CANCELLED", (cancelled.outcome as ChatSubmissionOutcome.Rejected).reason)
                assertEquals(draft, fixture.service.loadComposerDraft(SESSION_ID))
                assertEquals(
                    ChatSubmissionOutcome.PendingConfirmation,
                    fixture.service
                        .sendSubmission(draft)
                        .await()
                        .outcome,
                )
                val accepted = fixture.service.confirmSubmission(draft).await()
                assertTrue(accepted.outcome is ChatSubmissionOutcome.Accepted)
                assertEquals(accepted, fixture.service.confirmSubmission(draft).await())
                assertEquals(
                    1,
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .size,
                )
                assertTrue(fixture.service.acknowledgeSubmission(accepted))
                assertNull(fixture.service.loadComposerDraft(SESSION_ID))
            } finally {
                settleAndClose(fixture)
            }
        }

    @Test
    fun stalePickerSessionCannotStageIntoCurrentSession() {
        val fixture = newFixture(ApplicationProvider.getApplicationContext())
        try {
            openSessionWithStagedAttachment(fixture, "current session attachment")
            fixture.service.stageAttachment(URI_KEY, "previous-session")
            Thread.sleep(500)
            assertEquals(1, fixture.service.screen.value.pendingAttachments.size)
            assertEquals(
                1,
                fixture.storage.artifacts
                    .listBySession(SESSION_ID)
                    .size,
            )
        } finally {
            settleAndClose(fixture)
        }
    }

    /** Creates the session, opens it, stages one text attachment and returns the durable artifact file. */
    private fun openSessionWithStagedAttachment(
        fixture: Fixture,
        body: String,
    ): File {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = File(context.cacheDir, "source-${UUID.randomUUID()}.txt")
        source.writeText(body)
        sourceFiles[URI_KEY] = source
        fixture.storage.sessions.create(
            SESSION_ID,
            "attachment retry",
            PROVIDER_ID,
            "model-x",
            System.currentTimeMillis(),
        )
        fixture.service.openSession(SESSION_ID)
        fixture.service.stageAttachment(URI_KEY)
        await(fixture, "the attachment stages") { fixture.service.screen.value.pendingAttachments.size == 1 }
        val artifact =
            fixture.storage.artifacts
                .listBySession(SESSION_ID)
                .single()
        return fixture.workspaceRoot
            .toPath()
            .resolve(FileScopePath.fromModelReference(artifact.relativePath).relativePath)
            .toFile()
    }

    private fun sendToDisclosure(fixture: Fixture) {
        fixture.service.sendTestMessage("帮我总结这个附件")
        await(fixture, "the per-send egress disclosure is shown") {
            fixture.service.screen.value.pendingDisclosure != null
        }
    }

    private fun confirmUntilTurnFails(fixture: Fixture) {
        fixture.service.confirmSend()
        await(fixture, "the confirmed turn reaches the FAILED terminal (the wire fails fast)") {
            val screen = fixture.service.screen.value
            screen.retryTargetTurnId != null && !screen.isSending
        }
    }

    /**
     * Polls [condition] from the test (main) thread with a hard deadline; the failure message
     * carries only the service's screen facts (no real path ever appears in any of them).
     */
    private fun await(
        fixture: Fixture,
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(POLL_MILLIS)
        }
        val screen = fixture.service.screen.value
        error(
            "timed out waiting for: $what (blockedReason=${screen.blockedReason}, " +
                "pendingDisclosure=${screen.pendingDisclosure != null}, " +
                "pendingAttachments=${screen.pendingAttachments.size}, isSending=${screen.isSending})",
        )
    }

    /** Join every fixture-owned service job before closing Room; a fixed sleep cannot settle a Turn. */
    private fun settleAndClose(fixture: Fixture) {
        kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeout(AWAIT_TIMEOUT_MILLIS) { fixture.job.cancelAndJoin() }
        }
        fixture.storage.close()
    }

    @Test
    @Suppress("LongMethod") // Egress cancel, confirm and receipt replay form one journey.
    fun latestRevisionKeepsSessionRechecksAttachmentsAndDeduplicatesConfirm() =
        kotlinx.coroutines.runBlocking {
            val fixture = newFixture(ApplicationProvider.getApplicationContext())
            try {
                openSessionWithStagedAttachment(fixture, "keep attachment")
                sendToDisclosure(fixture)
                confirmUntilTurnFails(fixture)
                Thread.sleep(SETTLE_MILLIS)
                val target =
                    fixture.storage.messages
                        .latestUser(SESSION_ID)!!
                        .id
                assertTrue(
                    fixture.service.saveComposerDraft(
                        ChatSubmission(SESSION_ID, ComposerEditClock.next(0), "empty-composer", ""),
                    ),
                )
                val attachmentIds =
                    fixture.storage.messageAttachments
                        .listByMessage(target)
                        .map { it.artifactId }
                assertTrue(fixture.service.restoreDraftAttachments(SESSION_ID, attachmentIds).isEmpty())
                val draft =
                    ChatSubmission(
                        SESSION_ID,
                        ComposerEditClock.next(0),
                        "explicit-revision-request",
                        "帮我总结这个附件",
                        attachmentIds,
                        target,
                    )
                assertTrue(fixture.service.saveComposerDraft(draft))
                assertEquals("帮我总结这个附件", draft.text)
                val replacementInput =
                    draft.copy(
                        revision = draft.revision + 1,
                        clientRequestId = "plain-overwrite",
                        revisedMessageId = null,
                    )
                assertTrue(fixture.service.saveComposerDraftAsync(replacementInput).await())
                assertEquals(replacementInput, fixture.service.loadComposerDraft(SESSION_ID))
                val changed =
                    draft.copy(
                        text = "corrected request",
                        revision = ComposerEditClock.next(replacementInput.revision),
                        clientRequestId = "explicit-revision-changed",
                    )
                assertTrue(fixture.service.saveComposerDraft(changed))
                assertEquals(
                    ChatSubmissionOutcome.PendingConfirmation,
                    fixture.service
                        .sendSubmission(changed)
                        .await()
                        .outcome,
                )
                fixture.service.cancelSubmission(changed).await()
                assertEquals(
                    target,
                    fixture.storage.messages
                        .latestUser(SESSION_ID)!!
                        .id,
                )
                assertEquals(
                    ChatSubmissionOutcome.PendingConfirmation,
                    fixture.service
                        .sendSubmission(changed)
                        .await()
                        .outcome,
                )
                val receipt = fixture.service.confirmSubmission(changed).await()
                assertTrue(receipt.outcome is ChatSubmissionOutcome.Accepted)
                assertEquals(receipt, fixture.service.confirmSubmission(changed).await())
                assertEquals(SESSION_ID, fixture.service.screen.value.openSessionId)
                assertEquals(
                    2,
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .size,
                )
                assertEquals(
                    changed.clientRequestId,
                    fixture.storage.messages
                        .resolve(target)
                        .supersededBy,
                )
                val replacement = fixture.storage.messages.latestUser(SESSION_ID)!!
                assertEquals(
                    1,
                    fixture.storage.messageAttachments
                        .listByMessage(replacement.id)
                        .size,
                )
                assertTrue(fixture.service.acknowledgeSubmission(receipt))
                assertNull(fixture.service.loadComposerDraft(SESSION_ID))
                assertEquals(receipt, fixture.service.confirmSubmission(changed).await())
            } finally {
                settleAndClose(fixture)
            }
        }

    @Test
    fun obsoleteUnsentRevisionRestoresAsDraftWithoutExecutingOrLosingAttachments() =
        kotlinx.coroutines.runBlocking {
            val fixture = newFixture(ApplicationProvider.getApplicationContext())
            try {
                openSessionWithStagedAttachment(fixture, "preserved attachment")
                val original =
                    ChatSubmission(
                        SESSION_ID,
                        ComposerEditClock.next(0),
                        "obsolete-unsent-revision",
                        "preserved unsent text",
                        fixture.service.currentStagedAttachmentIds(SESSION_ID),
                        revisedMessageId = "old-message-identity",
                    )
                assertTrue(fixture.service.saveComposerDraft(original))
                val restored = requireNotNull(fixture.service.loadComposerInput(SESSION_ID))
                assertNull(restored.revisedMessageId)
                assertEquals(original.text, restored.text)
                assertEquals(original.attachmentIds, restored.attachmentIds)
                assertTrue(restored.revision > original.revision)
                assertTrue(restored.clientRequestId != original.clientRequestId)
                assertEquals(restored, fixture.service.loadComposerInput(SESSION_ID))
                assertTrue(
                    fixture.storage.turns
                        .listBySession(SESSION_ID)
                        .isEmpty(),
                )
                assertTrue(
                    fixture.storage.messages
                        .listBySession(SESSION_ID)
                        .isEmpty(),
                )
                assertTrue(
                    fixture.storage.sessionInputs
                        .listPending(SESSION_ID)
                        .isEmpty(),
                )
            } finally {
                settleAndClose(fixture)
            }
        }

    @Test
    fun draftAttachmentRestoreIsBoundToItsSessionAndRechecksBytes() =
        kotlinx.coroutines.runBlocking {
            val fixture = newFixture(ApplicationProvider.getApplicationContext())
            try {
                openSessionWithStagedAttachment(fixture, "restore original bytes")
                val ids = fixture.service.currentStagedAttachmentIds(SESSION_ID)
                assertEquals(1, ids.size)
                assertEquals(ids, fixture.service.restoreDraftAttachments("another-session", ids))
                assertEquals(ids, fixture.service.currentStagedAttachmentIds(SESSION_ID))
                assertTrue(fixture.service.restoreDraftAttachments(SESSION_ID, ids).isEmpty())
                val entry = fixture.storage.artifacts.resolve(ids.single())
                val file =
                    File(fixture.workspaceRoot, FileScopePath.fromModelReference(entry.relativePath).relativePath)
                file.writeText("changed bytes")
                assertEquals(ids, fixture.service.restoreDraftAttachments(SESSION_ID, ids))
                assertTrue(fixture.service.currentStagedAttachmentIds(SESSION_ID).isEmpty())
            } finally {
                settleAndClose(fixture)
            }
        }

    /** One isolated service stack per test: real Room + real files, fake SAF + fake wire. */
    private data class Fixture(
        val storage: HelixStorage,
        val service: ChatService,
        val providerSpec: ProviderConfigSpec,
        val workspaceRoot: File,
        val job: kotlinx.coroutines.Job,
    )

    private fun newFixture(
        context: Context,
        scope: kotlinx.coroutines.CoroutineScope =
            kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
            ),
        observeRequest: (WireRequest) -> Unit = {},
        wireClient: WireClient? = null,
    ): Fixture {
        val suffix = UUID.randomUUID().toString()
        val storage =
            HelixStorage.open(context, "attach-retry-$suffix.db", File(context.filesDir, "attach-retry-$suffix"))
        val workspaceRoot = File(context.filesDir, "attach-retry-ws-$suffix").apply { mkdirs() }
        val staging = stagingFor(workspaceRoot)
        val lineStore = InMemoryLineStore()
        val statusStore = ProviderTestStatusStore(lineStore)
        val providerWire = wireClient ?: disabledWire(observeRequest)
        val providerService = providerService(storage, statusStore, suffix, providerWire)
        val providerSpec = seedProvider(storage, statusStore)
        val app = context.applicationContext as HelixApplication
        // HXA-069: ChatService is pure JVM and resolves its emitted string-resource IDs through the
        // injected `strings` seam (production wires it to the app context). Inject a zh-CN resolver
        // so the canonical Chinese copy the assertions below check for is produced deterministically,
        // independent of the run's app-context locale.
        val zh =
            AppLanguageStore.wrapForLocale(
                context.applicationContext,
                AppLanguageStore.localeListFor(AppLanguage.ZH_CN),
            )
        val service =
            ConversationComposition(
                storage = storage,
                providerService = providerService,
                profileStore = FixedStandardProfileStore,
                toolPipeline = app.appContainer.toolPipeline,
                idGenerator = { "id-${UUID.randomUUID()}" },
                attachmentStaging = staging,
                scope = scope,
                strings = { resId, args -> zh.getString(resId, *args) },
            ).also { it.start() }.chatService
        return Fixture(
            storage,
            service,
            providerSpec,
            workspaceRoot,
            requireNotNull(scope.coroutineContext[kotlinx.coroutines.Job]),
        )
    }

    /** The one-shot SAF import pipeline + workspace staging rooted at [workspaceRoot] (no real path). */
    private fun stagingFor(workspaceRoot: File): AttachmentStagingSupport =
        AttachmentStagingSupport(
            importer =
                AttachmentImporter(
                    SafImportPipeline(
                        scopeRoots = ScopeRootResolver { _ -> workspaceRoot.toPath() },
                        opener = SafSourceOpener { uri -> requireNotNull(sourceFiles[uri]).inputStream() },
                    ),
                ),
            workspaceScopeId = SCOPE_ID,
            sourceMetadata = { uri ->
                val file = requireNotNull(sourceFiles[uri])
                SafSourceMetadata(file.length(), "text/plain", file.name)
            },
            resolveWorkspacePath = { scopePath -> workspaceRoot.toPath().resolve(scopePath.relativePath) },
        )

    /** The keyless, offline provider service: the model never runs in these tests. */
    private fun providerService(
        storage: HelixStorage,
        statusStore: ProviderTestStatusStore,
        suffix: String,
        wireClient: WireClient,
    ): ProviderService =
        ProviderService(
            storage = storage,
            factory =
                ProviderFactory(
                    credentials = CredentialLookup { ProviderFactory.NO_KEY_PLACEHOLDER },
                    wire = wireClient,
                    imageSource = {
                        com.hilex.app.provider.VisionImageSource { _, _ ->
                            throw IllegalArgumentException("device test: image resolution is disabled — no artifacts")
                        }
                    },
                ),
            testStatus = statusStore,
            idGenerator = { "prov-$suffix" },
        )

    private fun disabledWire(observeRequest: (WireRequest) -> Unit): WireClient =
        object : WireClient {
            override suspend fun open(request: WireRequest): WireResponse {
                observeRequest(request)
                throw IOException("device test: the wire is disabled — no network")
            }
        }

    private class QueueCompletionWire : WireClient {
        val firstRequestOpened = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseFirstRequest = kotlinx.coroutines.CompletableDeferred<Unit>()
        val requestBodies = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val calls =
            java.util.concurrent.atomic
                .AtomicInteger()

        override suspend fun open(request: WireRequest): WireResponse {
            requestBodies += request.body?.toString(Charsets.UTF_8).orEmpty()
            val call = calls.incrementAndGet()
            if (call == 1) {
                firstRequestOpened.complete(Unit)
                releaseFirstRequest.await()
            }
            return sseResponse(textAnswerStream("completed response $call"))
        }
    }

    /** Seeds the keyless HTTPS provider row and records a passed connection test for it. */
    private fun seedProvider(
        storage: HelixStorage,
        statusStore: ProviderTestStatusStore,
    ): ProviderConfigSpec {
        val spec =
            ProviderConfigSpec(
                id = PROVIDER_ID,
                displayName = "Retry Test Provider",
                protocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                endpoint = "https://one.invalid/v1",
                model = "model-x",
                headersJson = "{}",
                secretAlias = ProviderFactory.NO_KEY_ALIAS,
                capabilitySnapshot = "untested",
            )
        storage.providerConfigs.save(spec)
        statusStore.recordPassed(
            PROVIDER_ID,
            System.currentTimeMillis(),
            passedCapabilities(),
        )
        return spec
    }

    /** The PROBED capability snapshot a passed connection test records. */
    private fun passedCapabilities(): ProviderCapabilities =
        ProviderCapabilities(
            streaming = true,
            toolCalls = false,
            parallelToolCalls = false,
            vision = false,
            reasoning = false,
            jsonSchemaOutput = false,
            maxContextTokens = null,
            source = CapabilitySource.PROBED,
        )

    /** The service only observes the profile flow; the tests pin STANDARD. */
    private object FixedStandardProfileStore : SafetyProfileStore {
        override val profile: SafetyProfile = SafetyProfile.STANDARD
        override val flow: StateFlow<SafetyProfile> = MutableStateFlow(SafetyProfile.STANDARD)
    }

    private companion object {
        const val SESSION_ID = "attach-retry-session"
        const val PROVIDER_ID = "prov-attach-retry"
        const val SCOPE_ID = "retry-scope"
        const val URI_KEY = "content://helix.test/attachment"
        const val FIRST_ACTIVE_TEXT = "FIRST-ACTIVE-REQUEST"
        const val QUEUED_ATTACHMENT_TEXT = "QUEUED-ATTACHMENT-REQUEST"
        const val QUEUED_ATTACHMENT_BODY = "QUEUED-ATTACHMENT-BODY"
        const val AWAIT_TIMEOUT_MILLIS = 20_000L
        const val POLL_MILLIS = 50L
        const val SETTLE_MILLIS = 500L
        const val RETRY_PROBE_MILLIS = 500L
        const val MAX_RETRY_PROBES = 40
    }
}
