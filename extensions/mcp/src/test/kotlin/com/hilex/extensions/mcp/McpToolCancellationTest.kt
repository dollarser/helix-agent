package com.hilex.extensions.mcp

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.tools.framework.ExecutableToolCall
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class McpToolCancellationTest {
    @Test
    fun interruptedExecutorReleasesInFlightToolStream() = verifyCancellation(interrupt = true)

    @Test
    fun deadlineReleasesInFlightToolStream() = verifyCancellation(interrupt = false)

    @Test fun remoteWriteRepliesAfterCallerHasSettledCancellation() {
        val writes =
            java.util.concurrent.atomic
                .AtomicInteger()
        val written = CountDownLatch(1)
        val releaseReply = CountDownLatch(1)
        val attemptedReply = CountDownLatch(1)
        McpFixture(
            beforeToolReply = {
                writes.incrementAndGet()
                written.countDown()
                check(releaseReply.await(15, TimeUnit.SECONDS))
            },
            afterToolReplyAttempt = attemptedReply::countDown,
        ).use { fixture ->
            val executor = Executors.newSingleThreadExecutor()
            val settled = CountDownLatch(1)
            val failure = AtomicReference<Exception?>()
            try {
                val worker =
                    executor.submit {
                        try {
                            caller(fixture).call(call(30), "write")
                        } catch (error: Exception) {
                            failure.set(error)
                        } finally {
                            settled.countDown()
                        }
                    }
                assertTrue(written.await(5, TimeUnit.SECONDS))
                assertTrue(worker.cancel(true))
                assertTrue(settled.await(5, TimeUnit.SECONDS))
                releaseReply.countDown()
                assertTrue(attemptedReply.await(5, TimeUnit.SECONDS))
                val interrupted = failure.get() as McpCallInterruption
                assertTrue(interrupted.requestSent)
                assertEquals(1, interrupted.connectionAttempts)
                assertEquals(1, fixture.toolRequestBodies.size)
                assertEquals(1, writes.get())
            } finally {
                releaseReply.countDown()
                executor.shutdownNow()
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
            }
        }
    }

    private fun verifyCancellation(interrupt: Boolean) {
        McpFixture(holdToolStream = true).use { fixture ->
            val executor = Executors.newSingleThreadExecutor()
            val finished = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            try {
                val future =
                    executor.submit {
                        try {
                            caller(fixture).call(call(if (interrupt) 30 else 3), "echo")
                        } catch (error: Exception) {
                            failure.set(error)
                        } finally {
                            finished.countDown()
                        }
                    }
                assertTrue("tools/call did not reach server", fixture.toolStarted.await(5, TimeUnit.SECONDS))
                if (interrupt) assertTrue(future.cancel(true))
                assertTrue("runtime stayed blocked after cancellation", finished.await(5, TimeUnit.SECONDS))
                assertTrue(
                    "unexpected runtime outcome: ${failure.get()}",
                    failure.get() is InterruptedException || failure.get() is CancellationException,
                )
                assertTrue("HTTP stream remained connected", fixture.toolDisconnected.await(3, TimeUnit.SECONDS))
                assertEquals("cancelled tool must not be replayed", 1, fixture.toolRequestBodies.size)
            } finally {
                executor.shutdownNow()
                assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
            }
        }
    }

    private fun caller(fixture: McpFixture): McpToolCaller =
        McpToolRuntime(
            credentials = McpCredentialLookup { error("keyless fixture must not request credentials") },
            endpointGate =
                McpEndpointGate { endpoint ->
                    McpNetworkPermit(endpoint.host, listOf(byteArrayOf(127, 0, 0, 1)))
                },
            clientName = "helix-test",
            clientVersion = "1",
        ).caller(McpServerConfig.disabled("cancel-fixture", fixture.endpoint).copy(enabled = true))

    private fun call(timeoutSeconds: Long) =
        ExecutableToolCall(
            toolCallId = "cancel-fixture-call",
            toolName = "echo",
            toolVersion = "1",
            args = buildJsonObject {},
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            deadline = Instant.now().plusSeconds(timeoutSeconds),
            cancel = NoCancellation,
        )
}
