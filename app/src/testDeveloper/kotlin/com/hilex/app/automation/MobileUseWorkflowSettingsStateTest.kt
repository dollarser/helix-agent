package com.hilex.app.automation

import com.hilex.app.R
import com.hilex.extensions.mobileuse.MobileUseWorkflowEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MobileUseWorkflowSettingsStateTest {
    private fun entry(body: String) = MobileUseWorkflowEntry("org.example", "创建笔记", body)

    @Test fun deletingReviewedTitleRemovesItsCurrentContent() =
        runBlocking {
            val original = entry("first")
            val replacement = entry("second")
            var saved: MobileUseWorkflowEntry? = original
            val caller = Thread.currentThread()
            val state =
                MobileUseWorkflowSettingsState({
                    assertNotEquals(caller, Thread.currentThread())
                    listOfNotNull(saved)
                }, {
                    assertNotEquals(caller, Thread.currentThread())
                    assertSame(original, it)
                    assertEquals(it.goal, saved?.goal)
                    saved = null
                    true
                })
            state.reload()
            state.selected = state.entries!!.single()
            saved = replacement
            state.remove(original)
            assertNull(state.selected)
            assertEquals(emptyList<MobileUseWorkflowEntry>(), state.entries)
            assertNull(state.error)
        }

    @Test fun inFlightDeleteCannotRunTwice() =
        runBlocking {
            val item = entry("first")
            val started = CompletableDeferred<Unit>()
            val resume = CountDownLatch(1)
            var calls = 0
            val state =
                MobileUseWorkflowSettingsState({ if (calls == 0) listOf(item) else emptyList() }, {
                    calls++
                    started.complete(Unit)
                    check(resume.await(5, TimeUnit.SECONDS))
                    true
                })
            state.reload()
            state.selected = item
            val job = launch { state.remove(item) }
            started.await()
            try {
                assertTrue(state.busy)
                state.remove(item)
            } finally {
                resume.countDown()
            }
            job.join()
            assertEquals(1, calls)
            assertTrue(state.entries!!.isEmpty())
            assertNull(state.error)
        }

    @Test fun failuresAreNotReportedAsEmptyOrDeleted() =
        runBlocking {
            val item = entry("first")
            var readable = false
            val state =
                MobileUseWorkflowSettingsState({
                    if (!readable) throw IOException()
                    listOf(item)
                }, { throw IOException() })
            state.reload()
            assertNull(state.entries)
            assertEquals(R.string.mobile_use_workflow_list_failed, state.error)
            readable = true
            state.reload()
            state.selected = item
            state.remove(item)
            assertNull(state.entries)
            assertNull(state.selected)
            assertEquals(R.string.mobile_use_workflow_delete_failed, state.error)
            assertFalse(state.busy)
        }

    @Test(expected = CancellationException::class)
    fun cancellationPropagates() =
        runBlocking {
            MobileUseWorkflowSettingsState({ throw CancellationException() }, { false }).reload()
        }
}
