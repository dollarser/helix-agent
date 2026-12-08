package com.hilex.app.scheduled

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import com.hilex.app.R
import com.hilex.app.reminder.ReminderDelivery
import com.hilex.app.reminder.ReminderScreen
import com.hilex.app.reminder.ReminderService
import com.hilex.core.storage.reminder.LocalReminder
import com.hilex.core.storage.reminder.ReminderEvent
import com.hilex.core.storage.reminder.ReminderStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class ScheduledAgentUiDeviceTest {
    @get:Rule val compose = createComposeRule()

    private fun openHistory(id: String) {
        val history = hasTestTag("scheduled-history-$id")
        compose.onNodeWithTag("scheduled-list").performScrollToNode(history)
        compose.onNode(history).performClick()
    }

    private fun openAdvanced() {
        compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-advanced"))
        compose.onNodeWithTag("scheduled-advanced").performClick()
    }

    @Test fun busyOccurrenceOpensItsOwnDetailsWithoutOpeningChat() {
        ScheduledFixture().use { f ->
            f.execution.externalBusy = true
            val rule = runBlocking { f.save().also { f.fire(it) } }
            val other = runBlocking { f.save(f.draft().copy(title = "Different rule")).also { f.fire(it) } }
            val tag = "scheduled-result-${rule.id}:${rule.revision}:${rule.nextAt}"
            val visible = mutableStateOf(true)
            compose.setContent {
                if (visible.value) MaterialTheme { ScheduledAgentScreen(f.service, {}, { error("No turn to open") }) }
            }
            try {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val busy = context.getString(R.string.scheduled_busy)
                compose.waitUntil(5000) { compose.onAllNodes(hasText(other.title)).fetchSemanticsNodes().isNotEmpty() }
                openHistory(rule.id)
                compose.waitUntil(5000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("scheduled-list").performScrollToNode(hasTestTag(tag))
                compose
                    .onNodeWithTag(
                        "scheduled-result-${other.id}:${other.revision}:${other.nextAt}",
                    ).assertDoesNotExist()
                compose.onNodeWithTag(tag).performClick()
                compose.waitUntil(5000) {
                    compose.onAllNodes(hasTestTag("scheduled-occurrence-details")).fetchSemanticsNodes().isNotEmpty()
                }
                val details =
                    androidx.compose.ui.test
                        .hasAnyAncestor(hasTestTag("scheduled-occurrence-details"))
                compose.onNode(details and hasText(busy)).assertIsDisplayed()
                compose.onNode(details and hasText(rule.prompt)).assertIsDisplayed()
                assertTrue(f.execution.submitted.isEmpty())
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
            }
        }
    }

    @Test fun waitingActionOpensExactTurnWithoutApprovingOrRerunning() {
        ScheduledFixture().use { f ->
            val rule = runBlocking { f.save().also { f.fire(it) } }
            val id =
                f.execution.submitted
                    .single()
                    .second.id
            val waiting = requireNotNull(f.execution.facts[id]).copy(live = true, waitingApproval = true)
            f.execution.facts[id] = waiting
            runBlocking {
                val attempt = requireNotNull(f.store.dao.attempt(id))
                val occurrence =
                    requireNotNull(f.store.dao.occurrence(rule.id, rule.revision, requireNotNull(rule.nextAt)))
                f.store.transaction {
                    f.store.dao.save(attempt.copy(state = "WAITING"))
                    f.store.dao.save(occurrence.copy(outcome = "WAITING"))
                }
            }
            val opened =
                java.util.concurrent.atomic
                    .AtomicReference<String>()
            val visible = mutableStateOf(true)
            compose.setContent {
                if (visible.value) MaterialTheme { ScheduledAgentScreen(f.service, {}, { opened.set(it.turnId) }) }
            }
            try {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val action = context.getString(R.string.scheduled_open_approval)
                compose.waitUntil(5000) { compose.onAllNodes(hasText(action)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("scheduled-list").performScrollToNode(hasText(action))
                compose.onNodeWithText(action).performClick()
                compose.waitUntil(5000) { opened.get() == waiting.turnId }
                assertEquals(
                    "WAITING",
                    runBlocking {
                        f.store.dao
                            .attempt(id)
                            ?.state
                    },
                )
                assertEquals(1, f.execution.submitted.size)
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
            }
        }
    }

    @Test fun externalReviewWaitsForRulesBeforeReportingMissing() {
        ScheduledFixture().use { f ->
            val rule = runBlocking { f.save() }
            val request = ScheduledOpenRequest(rule.id, "review")
            f.service.openRequest.value = request
            val owner =
                object : LifecycleOwner {
                    override val lifecycle = LifecycleRegistry.createUnsafe(this)
                }
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            val visible = mutableStateOf(true)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val missing = context.getString(R.string.scheduled_external_missing)
            compose.setContent {
                if (visible.value) {
                    CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                        MaterialTheme { ScheduledAgentScreen(f.service, {}, {}) }
                    }
                }
            }
            try {
                compose.onNodeWithTag("scheduled-external-open").assertIsNotEnabled()
                compose.onNodeWithText(missing).assertDoesNotExist()
                compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
                val open = hasTestTag("scheduled-external-open") and isEnabled()
                compose.waitUntil(5000) { compose.onAllNodes(open).fetchSemanticsNodes().isNotEmpty() }
                compose.runOnIdle { f.service.openRequest.value = request.copy(ruleId = "absent") }
                compose.onNodeWithText(missing).assertIsDisplayed()
                compose.onNodeWithTag("scheduled-external-open").assertIsNotEnabled()
                assertTrue(f.execution.submitted.isEmpty())
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
            }
        }
    }

    @Test fun explicitSessionAndReviewAreRequiredBeforeEnabling() {
        ScheduledFixture().use { f ->
            val saved = AtomicInteger()
            compose.setContent { MaterialTheme { ScheduledAgentEditor(f.service, null) { saved.incrementAndGet() } } }
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-review"))
            compose.onNodeWithTag("scheduled-review").performClick()
            compose.onNodeWithTag("scheduled-confirm").assertDoesNotExist()
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-name"))
            compose.onNodeWithTag("scheduled-name").performTextReplacement("Synthetic scheduled task")
            compose.onNodeWithTag("scheduled-prompt").performTextReplacement("Summarize synthetic facts only.")
            compose.onNodeWithTag("scheduled-session-picker").performScrollTo().performClick()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("scheduled-session-bound")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("scheduled-session-bound").performClick()
            compose.onNodeWithTag("scheduled-runtime").assertDoesNotExist()
            openAdvanced()
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-runtime"))
            compose
                .onNodeWithTag(
                    "scheduled-runtime",
                ).assert(
                    SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("120")),
                ).performTextReplacement("600")
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-enabled"))
            compose.onNodeWithTag("scheduled-enabled").performClick()
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-review"))
            compose.onNodeWithTag("scheduled-review").performClick()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("scheduled-confirm")).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(
                runBlocking {
                    f.store.dao
                        .rules()
                        .isEmpty()
                },
            )
            assertTrue(f.execution.submitted.isEmpty())
            assertTrue(f.wake.scheduled.isEmpty())
            compose.onNodeWithTag("scheduled-confirm").performClick()
            compose.waitUntil(5000) { saved.get() == 1 }
            val rule =
                runBlocking {
                    f.store.dao
                        .rules()
                        .single()
                }
            assertEquals("bound", rule.sessionId)
            assertTrue(rule.enabled)
            assertEquals(600_000L, rule.runtimeBudgetMillis)
            assertEquals(1, f.wake.scheduled.size)
            assertTrue(f.execution.submitted.isEmpty())
        }
    }

    @Test fun conversationCreationUsesBoundSessionAndValidatesEditedZone() {
        ScheduledFixture().use { f ->
            val closed = AtomicInteger()
            val visible = mutableStateOf(true)
            compose.setContent {
                if (visible.value) {
                    MaterialTheme {
                        ScheduledAgentScreen(f.service, {
                            closed.incrementAndGet()
                            visible.value = false
                        }, {}, initialSessionId = "bound")
                    }
                }
            }
            compose.onNodeWithTag("scheduled-name").performTextReplacement("Weekly report")
            compose.onNodeWithTag("scheduled-prompt").performTextReplacement("Read synthetic notes")
            compose.onNodeWithTag("scheduled-session-picker").assertTextEquals("Synthetic result session")
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-date"))
            compose.onNodeWithTag("scheduled-date").performClick()
            Espresso.onView(isAssignableFrom(android.widget.DatePicker::class.java)).check(matches(isDisplayed()))
            Espresso.pressBack()
            compose.onNodeWithTag("scheduled-time").performClick()
            Espresso.onView(isAssignableFrom(android.widget.TimePicker::class.java)).check(matches(isDisplayed()))
            Espresso.pressBack()
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-repeat-WEEKLY"))
            compose.onNodeWithTag("scheduled-repeat-WEEKLY").performClick().assertIsSelected()
            openAdvanced()
            compose.onNodeWithTag("scheduled-zone").performTextReplacement("unknown/timezone")
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-review"))
            compose.onNodeWithTag("scheduled-review").performClick()
            compose.onNodeWithTag("scheduled-confirm").assertDoesNotExist()
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-zone"))
            compose.onNodeWithTag("scheduled-field-error-${R.string.scheduled_zone_error}").assertExists()
            compose.onNodeWithTag("scheduled-zone").performTextReplacement("Asia/Tokyo")
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-review"))
            compose.onNodeWithTag("scheduled-review").performClick()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("scheduled-confirm")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("scheduled-confirm").performClick()
            compose.waitUntil(5000) { closed.get() == 1 }
            val rule =
                runBlocking {
                    f.store.dao
                        .rules()
                        .single()
                }
            assertEquals("bound", rule.sessionId)
            assertEquals("Asia/Tokyo", rule.zone)
            assertEquals("WEEKLY", rule.repeat)
            assertTrue(!rule.enabled && f.execution.submitted.isEmpty())
        }
    }

    @Test fun pausedRuleRunsOnlyAfterConfirmationWithoutEnablingSchedule() {
        ScheduledFixture().use { f ->
            val rule = runBlocking { f.save(f.draft(enabled = false)) }
            val opened =
                java.util.concurrent.atomic
                    .AtomicReference<String>()
            val visible = mutableStateOf(true)
            compose.setContent {
                if (visible.value) MaterialTheme { ScheduledAgentScreen(f.service, {}, { opened.set(it.turnId) }) }
            }
            try {
                val run = hasTestTag("scheduled-run-now-${rule.id}")
                compose.waitUntil(5000) { compose.onAllNodes(run).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("scheduled-list").performScrollToNode(run)
                compose.onNode(run).performClick()
                compose.onNodeWithTag("scheduled-run-now-confirm").assertExists()
                assertTrue(f.execution.submitted.isEmpty())
                compose.onNodeWithTag("scheduled-run-now-confirm").performClick()
                val context = ApplicationProvider.getApplicationContext<Context>()
                val result = context.getString(R.string.scheduled_result)
                compose.waitUntil(5000) { compose.onAllNodes(hasText(result)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("scheduled-list").performScrollToNode(hasText(result))
                compose.onNodeWithText(result).performClick()
                compose.waitUntil(5000) { opened.get() != null }
                assertEquals("turn-${f.execution.submitted.single().second.id}", opened.get())
                val persisted = runBlocking { requireNotNull(f.store.dao.rule(rule.id)) }
                assertTrue(!persisted.enabled && persisted.nextAt == null)
                assertTrue(f.wake.scheduled.isEmpty())
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
            }
        }
    }

    @Test fun monthlyRuleShowsAdvancedExecutionInListAndReviewAndNoneAfterPause() {
        ScheduledFixture().use { f ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            f.now.set(Instant.parse("2027-01-01T00:00:00Z").toEpochMilli())
            val rule =
                runBlocking {
                    f.save(f.draft(repeat = "MONTHLY").copy(localTime = "2027-01-31T09:00", zone = "Asia/Shanghai"))
                }
            runBlocking { f.fire(rule) }
            val cadence = context.getString(R.string.scheduled_monthly, 31, "09:00") + " · Asia/Shanghai"
            val next = context.getString(R.string.scheduled_next, "2027-02-28 09:00 +08:00")
            val none = context.getString(R.string.scheduled_no_next)
            val edit = context.getString(R.string.scheduled_edit_task)
            val visible = mutableStateOf(true)
            compose.setContent { if (visible.value) MaterialTheme { ScheduledAgentScreen(f.service, {}, {}) } }

            fun review(
                expectedNext: String,
                button: Int,
            ) {
                compose.onNodeWithTag("scheduled-list").performScrollToNode(hasText(edit))
                compose.onNodeWithText(edit).performClick()
                compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-review"))
                compose.onNodeWithTag("scheduled-review").performClick()
                compose.waitUntil(5000) {
                    compose.onAllNodes(hasTestTag("scheduled-confirm")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(cadence).assertExists()
                compose.onNodeWithText(expectedNext).assertExists()
                compose.onNodeWithTag("scheduled-confirm").assertTextEquals(context.getString(button)).performClick()
                compose.waitUntil(5000) {
                    compose.onAllNodes(hasTestTag("scheduled-list")).fetchSemanticsNodes().isNotEmpty()
                }
            }
            try {
                compose.waitUntil(5000) { compose.onAllNodes(hasText(cadence)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(next).assertExists()
                review(next, R.string.scheduled_save_enabled)
                val pause = "scheduled-pause-${rule.id}"
                compose.onNodeWithTag("scheduled-list").performScrollToNode(hasTestTag(pause))
                compose.onNodeWithTag(pause).performClick()
                compose.waitUntil(5000) { compose.onAllNodes(hasText(none)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(next).assertDoesNotExist()
                review(none, R.string.scheduled_save_only)
                val saved = runBlocking { requireNotNull(f.store.dao.rule(rule.id)) }
                assertTrue(!saved.enabled && saved.nextAt == null)
                assertEquals(1, f.execution.submitted.size)
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
            }
        }
    }

    @Test fun scopeDriftAfterPreviewCannotSaveOrExecute() {
        ScheduledFixture().use { f ->
            val draft = f.draft(enabled = true)
            compose.setContent { MaterialTheme { ScheduledAgentEditor(f.service, draft) {} } }
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-review"))
            compose.onNodeWithTag("scheduled-review").performClick()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("scheduled-confirm")).fetchSemanticsNodes().isNotEmpty() }
            f.execution.hash = "changed-after-confirmation"
            compose.onNodeWithTag("scheduled-confirm").performClick()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("scheduled-confirm")).fetchSemanticsNodes().isEmpty() }
            assertTrue(
                runBlocking {
                    f.store.dao
                        .rules()
                        .isEmpty()
                },
            )
            assertTrue(f.execution.submitted.isEmpty())
            assertTrue(f.wake.scheduled.isEmpty())
        }
    }

    @Test fun openingReminderFromScheduledPageShowsTheRequestedItem() {
        ScheduledFixture().use { f ->
            val context =
                androidx.test.platform.app.InstrumentationRegistry
                    .getInstrumentation()
                    .targetContext
            val name = "scheduled-reminder-ui-${java.util.UUID.randomUUID()}.db"
            val store = ReminderStore(context, name)
            val delivery =
                object : ReminderDelivery {
                    override fun schedule(item: LocalReminder) = error("No alarm allowed")

                    override fun cancel(item: LocalReminder) = Unit

                    override fun post(item: LocalReminder) = error("No notification allowed")

                    override fun posted(event: ReminderEvent) = false

                    override fun dismiss(id: String) = Unit
                }
            val reminders = ReminderService(store, delivery)
            val memo =
                LocalReminder(
                    "synthetic-memo",
                    "Synthetic memo",
                    "Text",
                    "",
                    "UTC",
                    "ONCE",
                    false,
                    null,
                )
            runBlocking { reminders.save(memo) }
            val visible = androidx.compose.runtime.mutableStateOf(true)
            compose.setContent {
                if (visible.value) {
                    MaterialTheme {
                        ReminderScreen(reminders, scheduled = f.service)
                    }
                }
            }
            try {
                compose.onNodeWithTag("scheduled-entry").performClick()
                compose.onNodeWithTag("scheduled-list").assertExists()
                reminders.openRequest.value = memo.id
                compose.waitUntil(5000) {
                    compose.onAllNodes(hasTestTag("reminder-editor")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("reminder-title").assertExists()
                assertTrue(f.execution.submitted.isEmpty())
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                reminders.close()
                store.close()
                context.deleteDatabase(name)
            }
        }
    }

    @Test fun longRetryPromptCanScrollToOriginalModelTargetAndCancel() {
        ScheduledFixture().use { f ->
            f.execution.completion = "FAILED"
            val prompt = (1..150).joinToString("\n") { "Synthetic long task line $it" }
            val rule =
                runBlocking {
                    val saved = f.save(f.draft().copy(prompt = prompt))
                    f.fire(saved)
                    saved
                }
            val visible = androidx.compose.runtime.mutableStateOf(true)
            compose.setContent {
                if (visible.value) MaterialTheme { ScheduledAgentScreen(f.service, {}, {}) }
            }
            try {
                val tag = "scheduled-retry-${rule.id}:${rule.revision}:${rule.nextAt}"
                compose.waitUntil(5000) { compose.onAllNodes(hasText(rule.title)).fetchSemanticsNodes().isNotEmpty() }
                openHistory(rule.id)
                compose.waitUntil(5000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("scheduled-list").performScrollToNode(hasTestTag(tag))
                compose.onNodeWithTag(tag).performClick()
                compose.onNodeWithTag("scheduled-retry-preview").assertExists()
                compose.onNodeWithTag("scheduled-scope-target").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("scheduled-retry-cancel").performClick()
                assertEquals(1, f.execution.submitted.size)
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
            }
        }
    }

    @Test fun budgetEditingRequiresReviewAndRejectsNonPositiveValues() {
        ScheduledFixture().use { fixture ->
            val draft = fixture.draft()
            val original =
                runBlocking {
                    fixture.service.save(fixture.service.prepare(draft, 300_000))
                    requireNotNull(fixture.store.dao.rule(draft.id))
                }
            val saved = AtomicInteger()
            compose.setContent {
                MaterialTheme {
                    ScheduledAgentEditor(
                        fixture.service,
                        original,
                    ) { saved.incrementAndGet() }
                }
            }
            openAdvanced()
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-runtime"))
            compose
                .onNodeWithTag(
                    "scheduled-runtime",
                ).assert(
                    SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("300")),
                ).performTextReplacement("0")
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-review"))
            compose.onNodeWithTag("scheduled-review").performClick()
            compose.waitUntil(
                5000,
            ) {
                compose
                    .onAllNodes(
                        hasTestTag("scheduled-field-error-${R.string.scheduled_budget_error}"),
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
            assertEquals(300_000L, runBlocking { requireNotNull(fixture.store.dao.rule(draft.id)).runtimeBudgetMillis })
            assertEquals(0, saved.get())
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-runtime"))
            compose.onNodeWithTag("scheduled-runtime").performTextReplacement("900")
            compose.onNodeWithTag("scheduled-editor").performScrollToNode(hasTestTag("scheduled-review"))
            compose.onNodeWithTag("scheduled-review").performClick()
            compose.waitUntil(5000) {
                compose.onAllNodes(hasTestTag("scheduled-runtime-preview")).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(300_000L, runBlocking { requireNotNull(fixture.store.dao.rule(draft.id)).runtimeBudgetMillis })
            compose.onNodeWithTag("scheduled-confirm").performClick()
            compose.waitUntil(5000) { saved.get() == 1 }
            assertEquals(900_000L, runBlocking { requireNotNull(fixture.store.dao.rule(draft.id)).runtimeBudgetMillis })
            assertTrue(fixture.execution.submitted.isEmpty())
        }
    }
}
