package com.hilex.tools.root

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.topjohnwu.superuser.Shell
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import com.hilex.core.model.SystemClock as HelixSystemClock

/** HXA-095 rooted physical-device matrix. It is skipped unless the harness explicitly opts in. */
@RunWith(AndroidJUnit4::class)
class RootHighLevelToolsDeviceTest : RootDeviceTestHost() {
    private val clock = HelixSystemClock()
    private val access = LibsuRootAccess(ApplicationProvider.getApplicationContext())
    private val sessions = RootSessionManager(clock, access::status, access::disconnect)
    private val tools = RootTools(access, sessions)

    @After
    fun tearDown() {
        sessions.close()
        // Only this instrumentation owns the whole process and may close its host shell.
        Shell.getCachedShell()?.close()
    }

    @Test
    fun boundedReadsHonorScopeAndStopAfterRootServiceCrash() {
        assumeTrue(
            "requires the dedicated HXA-095 rooted physical-device harness",
            InstrumentationRegistry.getArguments().getString(EXPECTED_ROOT_ARGUMENT) == "granted",
        )
        assertEquals(RootRequestStatus.STARTED, access.requestRoot())
        awaitAccess { it == RootAccessStatus(RootGrantState.GRANTED, RootServiceState.CONNECTED) }
        sessions.start(mapOf(SYSTEM_ETC_SCOPE to "/system/etc"))

        val status = completed(RootTools.STATUS)
        assertEquals("granted", status.getValue("grant").jsonPrimitive.content)
        assertEquals("active", status.getValue("session").jsonPrimitive.content)

        val file =
            completed(
                RootTools.FILE_READ,
                "scopeId" to JsonPrimitive(SYSTEM_ETC_SCOPE),
                "relativePath" to JsonPrimitive("hosts"),
                "maxBytes" to JsonPrimitive(1024),
            )
        assertEquals("hosts", file.getValue("relativePath").jsonPrimitive.content)
        assertTrue(
            file
                .getValue("windowLength")
                .jsonPrimitive.content
                .toInt() > 0,
        )

        val targetPackage = ApplicationProvider.getApplicationContext<android.content.Context>().packageName
        val pkg = completed(RootTools.PACKAGE_INFO, "packageName" to JsonPrimitive(targetPackage))
        assertEquals(targetPackage, pkg.getValue("packageName").jsonPrimitive.content)

        val processes = completed(RootTools.PROCESS_LIST, "limit" to JsonPrimitive(20))
        assertTrue(processes.getValue("processes").jsonArray.isNotEmpty())

        val logs =
            completed(
                RootTools.LOG_READ,
                "maxLines" to JsonPrimitive(20),
                "minPriority" to JsonPrimitive("I"),
            )
        assertTrue(logs.getValue("lines").jsonArray.size <= 20)
        assertRealLogcatRedaction(logs)
        assertLatestMatchingLog()

        val escaped =
            execute(
                RootTools.FILE_READ,
                "scopeId" to JsonPrimitive(SYSTEM_ETC_SCOPE),
                "relativePath" to JsonPrimitive("../../data/system/locksettings.db"),
            )
        assertTrue(escaped is ToolExecutorResult.Failed)

        val rootProcessId = requireNotNull(access.rootServiceProcessIdForTest())
        assertTrue(Shell.cmd("kill -9 $rootProcessId").exec().isSuccess)
        awaitAccess { it.grant == RootGrantState.LOST }
        val afterCrash = execute(RootTools.PROCESS_LIST)
        assertTrue(afterCrash is ToolExecutorResult.Failed)
        assertEquals(RootSessionState.LOST, sessions.status().state)
        assertStaleCallsAndUserCloseAfterLoss()
    }

    /** HXA-095: stale calls and a user close after loss stay fail-closed without a new Root request. */
    private fun assertStaleCallsAndUserCloseAfterLoss() {
        // A stale call after loss must not trigger a new Root request. The loss already
        // expired the session (expire -> onClose -> access.disconnect), so the grant is reset
        // to UNAVAILABLE: never REQUESTING/GRANTED and no RootService. The host authorization
        // shell is shared across consumers and must remain unchanged by this session's loss.
        val sharedShell = Shell.getCachedShell()
        assertTrue(sharedShell?.isRoot == true)
        val staleAfterLoss =
            execute(
                RootTools.FILE_READ,
                "scopeId" to JsonPrimitive(SYSTEM_ETC_SCOPE),
                "relativePath" to JsonPrimitive("hosts"),
            )
        assertTrue(staleAfterLoss is ToolExecutorResult.Failed)
        assertEquals(RootGrantState.UNAVAILABLE, access.status().grant)
        assertNull(access.rootServiceProcessIdForTest())
        assertSame(sharedShell, Shell.getCachedShell())

        // The user disconnect closes the session and the underlying access; the stale scope is
        // rejected with a stable code and no Root request follows.
        sessions.close()
        assertEquals(RootSessionState.INACTIVE, sessions.status().state)
        assertEquals(RootGrantState.UNAVAILABLE, access.status().grant)
        val afterUserClose =
            execute(
                RootTools.FILE_READ,
                "scopeId" to JsonPrimitive(SYSTEM_ETC_SCOPE),
                "relativePath" to JsonPrimitive("hosts"),
            )
        assertEquals("ROOT_SESSION_INACTIVE", (afterUserClose as ToolExecutorResult.Failed).detail)
        assertSame(sharedShell, Shell.getCachedShell())
    }

    private fun assertLatestMatchingLog() {
        val marker = "fixture-${SystemClock.elapsedRealtimeNanos()}"
        android.util.Log.println(android.util.Log.ASSERT, "RootFixture", marker)
        android.util.Log.i("RootFixture", "Newer low-priority entry")
        val result = completed(RootTools.LOG_READ, "maxLines" to JsonPrimitive(1), "minPriority" to JsonPrimitive("F"))
        assertTrue(
            marker in
                result
                    .getValue("lines")
                    .jsonArray
                    .single()
                    .jsonPrimitive.content,
        )
    }

    /** HXA-095: redaction applies to real device logcat, not only fixtures. */
    private fun assertRealLogcatRedaction(logs: JsonObject) {
        // A credential-shaped assignment may only survive as the redaction placeholder, and a
        // raw Bearer token must never cross the tool output boundary.
        logs.getValue("lines").jsonArray.forEach { line ->
            val text = line.jsonPrimitive.content
            assertFalse("raw Bearer token crossed the tool output boundary", rawBearer.containsMatchIn(text))
            credentialValue.findAll(text).forEach { match ->
                assertEquals("<redacted>", match.groupValues[1])
            }
        }
    }

    private fun completed(
        name: String,
        vararg args: Pair<String, JsonPrimitive>,
    ): JsonObject = (execute(name, *args) as ToolExecutorResult.Completed).output.jsonObject

    private fun execute(
        name: String,
        vararg args: Pair<String, JsonPrimitive>,
    ): ToolExecutorResult =
        tools.executor(name).execute(
            ExecutableToolCall(
                "hxa095-$name",
                name,
                "1",
                buildJsonObject { args.forEach { (key, value) -> put(key, value) } },
                ExecutionTargetType.LOCAL_ROOT,
                clock.now().plusSeconds(30),
                NoCancellation,
            ),
        )

    private fun awaitAccess(condition: (RootAccessStatus) -> Boolean): RootAccessStatus {
        val deadline = SystemClock.elapsedRealtime() + WAIT_TIMEOUT_MS
        var status = access.status()
        while (!condition(status) && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(POLL_INTERVAL_MS)
            status = access.status()
        }
        assertTrue("timed out with $status", condition(status))
        return status
    }

    private companion object {
        const val EXPECTED_ROOT_ARGUMENT = "hxa095ExpectedRoot"
        const val SYSTEM_ETC_SCOPE = "system-etc"
        const val WAIT_TIMEOUT_MS = 30_000L
        const val POLL_INTERVAL_MS = 50L

        /** Mirrors RootTools.redactLog: the value half of a credential-shaped assignment. */
        val credentialValue = Regex("(?i)(?:api[_-]?key|token|password|secret)\\s*[:=]\\s*([^\\s,;]+)")
        val rawBearer = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+")
    }
}
