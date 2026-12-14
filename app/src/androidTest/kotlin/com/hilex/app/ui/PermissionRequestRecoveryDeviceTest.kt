package com.hilex.app.ui

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import com.hilex.app.tool.DevicePermissionTool
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PermissionRequestRecoveryDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val launches = CopyOnWriteArrayList<Int>()
    private val owner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        launches.add(requestCode)
                    }
                }
        }

    private fun newHost() = PermissionRequestHost { start -> runBlocking(Dispatchers.Main.immediate) { start() } }

    @Test fun restoredStateWithoutOriginalWorkerCannotCompleteTheNextIdenticalRequest() {
        var host = newHost()
        val restore = StateRestorationTester(compose)
        restore.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                ForegroundPermissionRequests(host)
            }
        }
        compose.waitForIdle()
        val cancelled = AtomicBoolean()
        val first = request(host, "first", cancelled)
        compose.waitUntil(5_000) { launches.size == 1 }
        cancelled.set(true)
        assertTrue(first.get(5, TimeUnit.SECONDS) is ToolExecutorResult.CancelledWithEffectTruth)

        // Restore the saved UI and Android request codes, but not the process-local waiter.
        host = newHost()
        restore.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(1, launches.size)
        val next = request(host, "retry", AtomicBoolean())
        compose.waitUntil(5_000) { launches.size == 2 }
        assertFalse(launches[0] == launches[1])
        compose.runOnIdle { owner.activityResultRegistry.dispatchResult(launches[0], Activity.RESULT_OK, null) }
        assertFalse(next.isDone)

        // Rotate with the second worker still alive. A settings result code is not a grant.
        restore.emulateSavedInstanceStateRestore()
        compose.runOnIdle { owner.activityResultRegistry.dispatchResult(launches[1], Activity.RESULT_OK, null) }
        val result = next.get(5, TimeUnit.SECONDS) as ToolExecutorResult.Completed
        assertEquals(
            "not-granted",
            result.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
        assertEquals(2, launches.size)
    }

    private fun request(
        host: PermissionRequestHost,
        id: String,
        cancelled: AtomicBoolean,
    ) = CompletableFuture.supplyAsync {
        val call =
            ExecutableToolCall(
                id,
                DevicePermissionTool.NAME,
                "1",
                buildJsonObject { put("permission", "overlay") },
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(15),
                object : CancelSignal {
                    override fun isCancelled() = cancelled.get()
                },
            )
        val flow = PermissionFlow.SettingsPage(Intent())
        host.dispatch(flow, call) { flow }
    }
}
