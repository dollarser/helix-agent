package com.hilex.app.tool

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.content.IntentCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.ui.receiveSharedFixture
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class ChooserDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = app.cacheDir.resolve("chooser-test")
    private val store = WorkspaceArtifactStore(ScopeRootResolver { root.toPath() })
    private var cancelled = false

    private fun execute(
        args: String,
        open: Boolean = false,
        launch: (Intent) -> Unit,
    ): ToolExecutorResult {
        val context =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) = launch(intent)
            }
        val call =
            ExecutableToolCall(
                "call",
                if (open) DeviceFileTools.OPEN else DeviceFileTools.SHARE,
                "1",
                Json.parseToJsonElement(args).jsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(5),
                object : CancelSignal {
                    override fun isCancelled() = cancelled
                },
            )
        return DeviceFileTools.executor(open, DeviceFileHandoff(context, store)).execute(call)
    }

    private fun target(intent: Intent): Intent {
        assertEquals(Intent.ACTION_CHOOSER, intent.action)
        return requireNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java))
    }

    private fun sender(intent: Intent) =
        requireNotNull(
            IntentCompat.getParcelableExtra(
                intent,
                if (android.os.Build.VERSION.SDK_INT >= 35 &&
                    intent.hasExtra(Intent.EXTRA_CHOOSER_RESULT_INTENT_SENDER)
                ) {
                    Intent.EXTRA_CHOOSER_RESULT_INTENT_SENDER
                } else {
                    Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER
                },
                IntentSender::class.java,
            ),
        )

    private fun select(intent: Intent) {
        val result = Intent().putExtra(Intent.EXTRA_CHOSEN_COMPONENT, ComponentName("fixture", "Receiver"))
        sender(intent).sendIntent(app, 0, result, null, null)
    }

    @Test fun textWaitsForSelectionAndRetiresCancelledSender() {
        lateinit var old: IntentSender
        val cancelledResult =
            execute("""{"text":"body","title":" "}""") {
                assertFalse(target(it).hasExtra(Intent.EXTRA_SUBJECT))
                old = sender(it)
                cancelled = true
            }
        assertTrue((cancelledResult as ToolExecutorResult.CancelledWithEffectTruth).requiresReview)
        cancelled = false
        val result =
            execute("""{"text":"body","title":"subject"}""") {
                val payload = target(it)
                assertEquals(Intent.ACTION_SEND, payload.action)
                assertEquals("text/plain", payload.type)
                assertEquals("body", payload.getStringExtra(Intent.EXTRA_TEXT))
                assertEquals("subject", payload.getStringExtra(Intent.EXTRA_SUBJECT))
                try {
                    old.sendIntent(app, 0, Intent(), null, null)
                    error("Retired sender accepted a late result")
                } catch (_: IntentSender.SendIntentException) {
                    select(it)
                }
            }
        val receipt = (result as ToolExecutorResult.Completed).output.jsonObject
        assertEquals("selected", receipt.getValue("status").jsonPrimitive.content)
        assertEquals("fixture/Receiver", receipt.getValue("component").jsonPrimitive.content)
    }

    @Test fun callbackWithoutActionDoesNotImplySelection() {
        val result = execute("""{"text":"probe"}""") { sender(it).sendIntent(app, 0, Intent(), null, null) }
        verifyAction(result, "unknown-action")
    }

    private fun verifyAction(
        result: ToolExecutorResult,
        expected: String,
    ) {
        assertTrue(result.toString(), result is ToolExecutorResult.Completed)
        val receipt = (result as ToolExecutorResult.Completed).output.jsonObject
        assertEquals("sent", receipt.getValue("dispatch").jsonPrimitive.content)
        assertEquals(expected, receipt.getValue("status").jsonPrimitive.content)
        assertFalse(receipt.containsKey("component"))
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 35)
    @Test
    fun systemCopyReportsCopy() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("nativeChooser") == "true")
        verifyAction(execute("""{"text":"Synthetic share probe"}""") { choose(it, "copy") }, "copied")
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 35)
    @Test
    fun systemEditReportsEdit() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("nativeChooser") == "true")
        root.mkdirs()
        val file = root.resolve("probe.png")
        try {
            val bitmap = android.graphics.Bitmap.createBitmap(240, 240, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.BLUE)
            file.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
            verifyAction(execute("""{"paths":["scope:app:probe.png"]}""") { choose(it, "edit") }, "edited")
        } finally {
            file.delete()
            root.delete()
        }
    }

    private fun choose(
        intent: Intent,
        action: String,
    ) {
        app.startActivity(intent)
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        compose.waitUntil(4000) {
            val panel = ui.rootInActiveWindow
            val owner = panel?.packageName?.toString()
            owner in setOf("android", "com.android.intentresolver") &&
                panel?.findAccessibilityNodeInfosByViewId("$owner:id/$action").orEmpty().any {
                    it.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                }
        }
    }

    @Test fun openUsesReadOnlySnapshot() {
        root.mkdirs()
        val file = root.resolve("sample.txt")
        try {
            file.writeText("original")
            val result =
                execute("""{"path":"scope:app:sample.txt"}""", true) {
                    val payload = target(it)
                    assertEquals(Intent.ACTION_VIEW, payload.action)
                    assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, payload.flags and 3)
                    assertEquals(payload.data, payload.clipData!!.getItemAt(0).uri)
                    file.writeText("changed")
                    val stream = requireNotNull(app.contentResolver.openInputStream(requireNotNull(payload.data)))
                    assertEquals("original", stream.bufferedReader().use { reader -> reader.readText() })
                    select(it)
                }
            assertTrue(result is ToolExecutorResult.Completed)
        } finally {
            file.delete()
            root.delete()
        }
    }

    @Test fun sharedSnapshotIsReadOnlyForAnotherUid() {
        root.mkdirs()
        val file = root.resolve("report.txt")
        try {
            file.writeText("before")
            val result =
                execute("""{"paths":["scope:app:report.txt"]}""") {
                    val send = target(it)
                    assertEquals(Intent.ACTION_SEND, send.action)
                    file.writeText("after")
                    val receipt = receiveSharedFixture(send)
                    assertEquals("before", receipt.getStringExtra("body"))
                    assertEquals(PackageManager.PERMISSION_GRANTED, receipt.getIntExtra("readPermission", -2))
                    assertEquals(PackageManager.PERMISSION_DENIED, receipt.getIntExtra("writePermission", -2))
                    select(it)
                }
            assertTrue(result is ToolExecutorResult.Completed)
        } finally {
            file.delete()
            root.delete()
        }
    }

    @Test fun noCallbackLeavesSelectionUnknownAndRetiresSender() {
        lateinit var old: IntentSender
        val result = execute("""{"text":"body"}""") { old = sender(it) } as ToolExecutorResult.TimedOutWithEffectTruth
        assertFalse(result.sideEffectFree)
        assertTrue(result.requiresReview)
        org.junit.Assert.assertThrows(IntentSender.SendIntentException::class.java) {
            old.sendIntent(app, 0, Intent(), null, null)
        }
    }

    @Test fun missingChooserAndUncertainLaunchAreDistinct() {
        val args = """{"text":"body"}"""
        val missing = execute(args) { throw ActivityNotFoundException() } as ToolExecutorResult.Completed
        assertEquals(
            "no-handler",
            missing.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
        val uncertain = execute(args) { throw IllegalStateException() } as ToolExecutorResult.Failed
        assertTrue(uncertain.requiresReview)
    }
}
