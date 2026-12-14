package com.hilex.app.deviceaccess

import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.tools.deviceaccess.ShizukuGrant
import com.hilex.tools.deviceaccess.readShizukuGrant
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CompletableFuture

class ShizukuRequestDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun noDisplayReturnWaitsForManagerDecision() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("shizukuDeniedFixture") == "true")
        compose.resetDeterministicUiState()
        compose.waitUntil(10_000) { readShizukuGrant() == ShizukuGrant.DENIED }
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val request = CompletableFuture.supplyAsync { requestPermission() }
        compose.waitUntil(10_000) {
            val root = ui.rootInActiveWindow
            if (root?.packageName?.toString() != "moe.shizuku.privileged.api") return@waitUntil false
            val deny = listOf("Deny", "拒绝").flatMap { root.findAccessibilityNodeInfosByText(it) }
            assertFalse(request.isDone)
            deny.any { it.isClickable && it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        }
        compose.waitUntil(10_000) { request.isDone }
        val result = request.get()
        val output = (result as ToolExecutorResult.Completed).output.jsonObject
        assertEquals("request-launched", output.getValue("dispatch").jsonPrimitive.content)
        assertEquals("not-granted", output.getValue("status").jsonPrimitive.content)
        assertEquals(ShizukuGrant.DENIED, readShizukuGrant())
    }

    private fun requestPermission(): ToolExecutorResult {
        val pipeline = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer.toolPipeline
        val name = "hilex_request_permission"
        val descriptor = requireNotNull(pipeline.resolveLatest(name))
        val call =
            ExecutableToolCall(
                "shizuku-${System.nanoTime()}",
                name,
                "1",
                buildJsonObject { put("permission", "shizuku") },
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                object : CancelSignal {
                    override fun isCancelled() = false
                },
            )
        return pipeline.registry.executor(descriptor.name, descriptor.version).execute(call)
    }
}
