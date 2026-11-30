package com.helix.runtime.quickjs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class JsAsyncToolCallsTest {
    @Test
    fun outOfOrderRepliesKeepTheirTicketsAndFailuresAreNotReplayed() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val attempted = AtomicInteger()
        JsAsyncToolCalls { body ->
            if (body == "A") {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            if (body == "failed") {
                attempted.incrementAndGet()
                error("disconnected")
            }
            body
        }.use { calls ->
            val a = calls.submit("A")
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val b = calls.submit("B")
            assertEquals(JsAsyncToolCalls.Delivery(b, "B"), calls.next(5000))
            assertTrue(calls.hasPending)
            assertNull(calls.next(0))
            release.countDown()
            assertEquals(JsAsyncToolCalls.Delivery(a, "A"), calls.next(5000))
            val failed = calls.submit("failed")
            assertEquals(JsAsyncToolCalls.Delivery(failed, null), calls.next(5000))
            assertEquals(1, attempted.get())
            assertFalse(calls.hasPending)
        }
    }

    @Test
    fun closingInterruptsWorkersAndRejectsFurtherDelivery() {
        val started = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls =
            JsAsyncToolCalls {
                started.countDown()
                try {
                    check(release.await(5, TimeUnit.SECONDS))
                } catch (e: InterruptedException) {
                    interrupted.countDown()
                    throw e
                }
                "completed"
            }
        calls.use {
            calls.submit("waiting")
            assertTrue(started.await(5, TimeUnit.SECONDS))
        }
        assertTrue(interrupted.await(5, TimeUnit.SECONDS))
        assertThrows(IllegalStateException::class.java) { calls.next(0) }
    }

    @Test
    fun boundsOutstandingRepliesAndStopsAdmissionOnClose() {
        val release = CountDownLatch(1)
        val calls =
            JsAsyncToolCalls { body ->
                check(release.await(5, TimeUnit.SECONDS))
                body
            }
        calls.use {
            repeat(JsAsyncToolCalls.CAPACITY) { assertTrue(calls.submit("call-$it") > 0) }
            assertEquals(0L, calls.submit("overflow"))
            release.countDown()
            repeat(JsAsyncToolCalls.CAPACITY) { assertTrue(calls.next(5000)?.reply != null) }
        }
        assertThrows(IllegalStateException::class.java) { calls.submit("closed") }
    }
}
