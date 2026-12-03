package com.hilex.app.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

class DailyUpdateCheckTest {
    @get:Rule val temp = TemporaryFolder()
    private val record get() = File(temp.root, "day")
    private val available = UpdateCheck.Available(AppRelease("1.0.0", 1, "com.hilex.agent", emptyList(), "", "", 10))

    @Test fun onlyNewCompatibleReleasePromptsAndCompletedDaySurvivesRecreation() =
        runBlocking {
            var day = LocalDate.of(2026, 12, 1)
            for (outcome in listOf(UpdateCheck.Current, UpdateCheck.NoCompatibleRelease, null, available)) {
                val result =
                    DailyUpdateCheck(record) { day }.run {
                        outcome
                            ?: throw UpdateCheckException(UpdateFailure.NETWORK)
                    }
                assertEquals(outcome as? UpdateCheck.Available, result)
                assertEquals(day.toString(), record.readText())
                assertNull(DailyUpdateCheck(record) { day }.run { error("Already checked") })
                day = day.plusDays(1)
            }
        }

    @Test fun concurrentInstancesDeliverOneCheckAndOnePrompt() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val first =
                async {
                    DailyUpdateCheck(record).run {
                        started.complete(Unit)
                        finish.await()
                        available
                    }
                }
            started.await()
            val other = async { DailyUpdateCheck(record).run { error("Duplicate check") } }
            finish.complete(Unit)
            assertEquals(available, first.await())
            assertNull(other.await())
        }

    @Test fun cancellingAnUnfinishedCheckLeavesTheDayAvailable() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val first =
                async {
                    DailyUpdateCheck(record).run {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                }
            started.await()
            first.cancelAndJoin()
            assertEquals(available, DailyUpdateCheck(record).run { available })
        }
}
