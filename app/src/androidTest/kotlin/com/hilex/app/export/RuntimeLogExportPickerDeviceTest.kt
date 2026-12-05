package com.hilex.app.export

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.R
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticKind
import com.hilex.app.files.SystemSafPickerControls
import com.hilex.app.ui.RuntimeLogExportAction
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class RuntimeLogExportPickerDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    @Suppress("LongMethod") // One picker journey retains the same request, document and filter across steps.
    @Test
    fun pickerCancellationThenFrozenScopeWrittenAndReadBackFromRealProvider() {
        val id = "export-${UUID.randomUUID()}"
        val now = System.currentTimeMillis()
        val selected =
            DiagnosticFilter(source = "fixture", owner = id, from = now, through = now + 1, keyword = "selected")
        val current = mutableStateOf(selected)
        val logcat = "logcat-only-$id"
        val returned = AtomicReference<Uri?>()
        val deliveries = AtomicInteger()
        val controls = SystemSafPickerControls()
        val application = context.applicationContext as HelixApplication
        runBlocking { withTimeout(30_000) { application.awaitAppContainer() } }
        try {
            Log.i("RuntimeExportFixture", logcat)

            fun record(
                event: String,
                time: Long,
                body: String,
            ) = DiagnosticArchives.record(DiagnosticKind.NORMAL, event, body, id, time)
            record("fixture.selected", now, "保留事件甲")
            record("fixture.selected", now + 1, "保留事件乙")
            record("fixture.selected", now - 1, "outside-time")
            record("other.selected", now, "outside-source")
            record("fixture.other", now, "outside-keyword")
            val bridge = PickerBridge("$id.jsonl")
            compose.setContent {
                val actual =
                    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                        returned.set(result.data?.data)
                        deliveries.incrementAndGet()
                        bridge.registry.dispatchResult(bridge.request, result.resultCode, result.data)
                    }
                bridge.launch = { actual.launch(it) }
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides bridge,
                ) { RuntimeLogExportAction(current.value) }
            }
            compose.onNodeWithTag("runtime-export").performClick()
            awaitPickerNode { it.isEditable }
            controls.closeOwnedPicker()
            compose.waitUntil(15_000) { deliveries.get() == 1 }
            assertEquals(null, returned.get())
            compose.onNodeWithTag("runtime-export").assertIsEnabled().performClick()
            val nameField = awaitPickerNode { it.isEditable }
            assertTrue(
                nameField.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "$id.jsonl")
                    },
                ),
            )
            instrumentation.runOnMainSync { current.value = selected.copy(source = "other", keyword = "") }
            val save =
                awaitPickerNode {
                    it.isClickable && it.isEnabled &&
                        it.text?.toString()?.lowercase() in setOf("save", "保存")
                }
            assertTrue(save.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            compose.waitUntil(20_000) { deliveries.get() == 2 }
            val target = requireNotNull(returned.get())
            assertTrue(
                target.authority in
                    setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents"),
            )

            fun read() =
                requireNotNull(context.contentResolver.openInputStream(target)).bufferedReader(Charsets.UTF_8).use {
                    it.readText()
                }
            compose.waitUntil(20_000) {
                read().let {
                    it.endsWith("\n") &&
                        it.lineSequence().any { row -> row.startsWith("{\"type\":\"coverage\"") }
                }
            }
            val delivered = read()
            val rows =
                delivered
                    .lineSequence()
                    .filter(
                        String::isNotBlank,
                    ).map { Json.parseToJsonElement(it).jsonObject }
                    .toList()
            assertEquals(selected.exportScope(), rows.first().getValue("scope"))
            assertEquals(
                listOf("保留事件甲", "保留事件乙"),
                rows
                    .filter {
                        it["event"] != null
                    }.sortedBy {
                        it
                            .getValue("createdAt")
                            .jsonPrimitive.content
                            .toLong()
                    }.map { it.getValue("body").jsonPrimitive.content },
            )
            assertEquals(
                "2",
                rows
                    .last()
                    .getValue("events")
                    .jsonPrimitive.content,
            )
            assertFalse(delivered.contains(logcat))
            DiagnosticArchives.clear(DiagnosticFilter(owner = id))
            assertEquals(delivered, read())
            assertFalse(context.contentResolver.persistedUriPermissions.any { it.uri == target })
        } finally {
            controls.closeOwnedPicker()
            returned.get()?.let { DocumentsContract.deleteDocument(context.contentResolver, it) }
            DiagnosticArchives.clear(DiagnosticFilter(owner = id))
        }
    }

    @Test fun cancellingRuntimeExportDuringProviderOpenDoesNotDeleteUserDocument() {
        runBlocking { withTimeout(30_000) { (context.applicationContext as HelixApplication).awaitAppContainer() } }
        SessionExportFixture().use { fixture ->
            val uri = fixture.create("slow-open")
            // Only selection is injected here: the real provider blocks the real cancellable open.
            val bridge = PickerBridge("${fixture.id}.jsonl")
            bridge.launch =
                { bridge.registry.dispatchResult(bridge.request, Activity.RESULT_OK, Intent().setData(uri)) }
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides bridge) {
                    RuntimeLogExportAction(DiagnosticFilter(owner = fixture.id))
                }
            }
            compose.onNodeWithTag("runtime-export").performClick()
            compose.waitUntil(20_000) { fixture.opens(uri) > 0 }
            compose.onNodeWithTag("runtime-export-cancel").performClick()
            compose.waitUntil(10_000) { fixture.cancellations(uri) > 0 }
            compose.waitUntil(10_000) {
                compose
                    .onAllNodesWithText(
                        context.getString(R.string.runtime_export_cancelled),
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.onNodeWithText(context.getString(R.string.runtime_export_cancelled)).assertIsDisplayed()
            assertTrue(fixture.exists(uri))
            assertEquals("", fixture.read(uri))
        }
    }

    @Test fun allSourcesWindowIncludesArchivedControlButNeverLiveLogcat() =
        runBlocking {
            withTimeout(30_000) { (context.applicationContext as HelixApplication).awaitAppContainer() }
            SessionExportFixture().use { fixture ->
                val start = System.currentTimeMillis()
                val marker = "logcat-only-${fixture.id}"
                val control = "retained-${fixture.id}"
                try {
                    assertTrue(Log.i("RuntimeExportFixture", marker) > 0)
                    DiagnosticArchives.record(DiagnosticKind.NORMAL, "fixture.control", control, fixture.id, start)
                    val target = fixture.create("normal")
                    RuntimeLogExportService(
                        context,
                    ).export(DiagnosticFilter(from = start, through = System.currentTimeMillis()), target)
                    val document = fixture.read(target)
                    assertTrue(document.contains(control))
                    assertFalse(document.contains(marker))
                    assertTrue(
                        document
                            .lineSequence()
                            .filter(
                                String::isNotBlank,
                            ).map { Json.parseToJsonElement(it).jsonObject }
                            .none {
                                it["source"]?.jsonPrimitive?.content ==
                                    "logcat"
                            },
                    )
                } finally {
                    DiagnosticArchives.clear(DiagnosticFilter(owner = fixture.id))
                }
            }
        }

    /** Actual DocumentsUI intent/result; observe the URI for independent provider readback. No simulated grant. */
    private inner class PickerBridge(
        private val fileName: String,
    ) : ActivityResultRegistryOwner {
        lateinit var launch: (Intent) -> Unit
        var request = 0
        val registry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    code: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    request = code
                    val intent = contract.createIntent(context, input)
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                    assertEquals("application/x-ndjson", intent.type)
                    assertEquals("hilex-runtime-events.jsonl", intent.getStringExtra(Intent.EXTRA_TITLE))
                    // Constrain this test to an emulator-local destination, independently of last-used provider.
                    intent.putExtra(
                        DocumentsContract.EXTRA_INITIAL_URI,
                        DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"),
                    )
                    intent.putExtra(Intent.EXTRA_TITLE, fileName)
                    launch(intent)
                }
            }
        override val activityResultRegistry: ActivityResultRegistry get() = registry
    }

    private fun awaitPickerNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        var match: AccessibilityNodeInfo? = null

        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            if (predicate(node)) {
                node
            } else {
                (0 until node.childCount).firstNotNullOfOrNull { index -> node.getChild(index)?.let(::find) }
            }
        compose.waitUntil(15_000) {
            val root = automation.rootInActiveWindow
            match = root?.takeIf { it.packageName?.toString()?.endsWith(".documentsui") == true }?.let(::find)
            match != null
        }
        assertNotNull(match)
        return requireNotNull(match)
    }
}
