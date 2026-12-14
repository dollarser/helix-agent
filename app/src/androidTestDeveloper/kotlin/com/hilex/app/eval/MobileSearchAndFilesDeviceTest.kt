package com.hilex.app.eval

import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.core.model.ToolDispatchOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline Dispatcher journeys. The query comes from the saved screenshot and the file identity from nodes. */
class MobileSearchAndFilesDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val fixture = MobileInteractionFixture()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun visibleButtonSearch() = search("button")

    @Test fun keyboardOnlySearch() = search("ime")

    private fun search(page: String) =
        exercise(page) { session ->
            val query = swatch(session)
            val initial = session.nodes().single { it.value("editableValue") == "old query" }
            val ref = initial.getValue("ref")
            val set = session.output("mobile_set_text", fixture.json("""{"target":{"ref":$ref},"value":"$query"}"""))
            assertEquals("sent", set.value("dispatch"))
            idle()
            val nodes = session.nodes()
            val field = nodes.single { it.value("editableValue") == query }
            val buttons = nodes.filter { it.value("text").equals("Search", ignoreCase = true) }
            assertEquals(if (page == "button") 1 else 0, buttons.size)
            val target = buttons.singleOrNull() ?: field
            val tool = if (buttons.isEmpty()) "mobile_ime_action" else "mobile_click"
            session.activate(tool, target)
            val item = if (query == "cyan") "cyan vase" else "magenta scarf"
            session.awaitText("$page 1 $item")
        }

    private fun swatch(session: MobileInteractionSession): String {
        val image = session.output("mobile_screen", fixture.json("""{"view":"image"}"""))
        assertEquals("SAVED", image.value("status"))
        assertEquals("true", image.value("pixelsAttached"))
        val reference = image.getValue("reference").jsonPrimitive.content
        require(reference.startsWith("scope:app:output/"))
        val source = app.filesDir.resolve("workspaces/app/${reference.removePrefix("scope:app:")}")
        val bitmap = requireNotNull(BitmapFactory.decodeFile(source.path))
        try {
            // Scan the centre column for the solid band, independent of system bars and screenshot scaling.
            val pixels = IntArray(bitmap.height)
            bitmap.getPixels(pixels, 0, 1, bitmap.width / 2, 0, 1, bitmap.height)
            val colors = mapOf(Color.CYAN to "cyan", Color.MAGENTA to "magenta")
            return colors.entries.single { entry -> pixels.count { it == entry.key } > bitmap.height / 30 }.value
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun enterReplacesSelectionAndOldTargetCannotSubmitAnotherField() =
        exercise("multiline") { session ->
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER)
            idle()
            val fields = session.nodes()
            val editor = fields.single { it.value("editableValue") == "ab\nxy" }
            val other = fields.single { it.value("editableValue") == "other" }
            session.activate("mobile_click", other)
            idle()
            val ui = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            assertEquals(
                "other",
                ui.rootInActiveWindow
                    .findFocus(
                        android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT,
                    ).text
                    .toString(),
            )
            val args = fixture.json("""{"target":{"ref":${editor.getValue("ref")}}}""")
            val failure = session.dispatch("mobile_ime_action", args) as ToolDispatchOutcome.ExecutionFailed
            assertTrue(failure.sideEffectFree)
            assertTrue(failure.detail.contains("STALE_REF") || failure.result?.payload?.contains("STALE_REF") == true)
            idle()
            val after = session.nodes()
            assertTrue(after.any { it.value("text")?.startsWith("Ready ") == true })
            assertTrue(after.any { it.value("editableValue") == "ab\nxy" })
        }

    @Test fun selectDownloadDespiteVisibleArchiveDuplicate() =
        exercise("files") { session ->
            val first = session.output("mobile_scroll", scroll())
            assertEquals("step_completed", first.value("stopReason"))
            assertEquals("1", first.value("steps"))
            session.awaitText("file-6.pdf")
            idle()
            val found = session.output("mobile_scroll", scroll("report.pdf"))
            assertEquals(found.toString(), "target_found", found.value("stopReason"))
            assertTrue(found.getValue("steps").jsonPrimitive.int > 0)
            idle()
            val visible = session.output("mobile_scroll", scroll("report.pdf"))
            assertEquals("target_found", visible.value("stopReason"))
            assertEquals("0", visible.value("steps"))
            assertEquals("none", visible.value("dispatch"))
            session.activate(
                "mobile_long_press",
                visible
                    .getValue("candidates")
                    .jsonArray
                    .single()
                    .jsonObject,
            )
            session.awaitText("Downloads/report.pdf 1")
            assertEquals(2, session.nodes().count { it.value("text") == "report.pdf" })
        }

    @Test fun missingDownloadStopsAtEdge() =
        exercise("files") { session ->
            val result = session.output("mobile_scroll", scroll("absent.pdf"))
            assertEquals(result.toString(), "edge_reached", result.value("stopReason"))
            assertTrue(result.getValue("steps").jsonPrimitive.int > 0)
            session.awaitText("file-11.pdf")
            session.awaitText("report.pdf")
        }

    @Test fun removedDownloadsDoesNotRetargetArchive() =
        exercise("remove") { session ->
            val failure = session.dispatch("mobile_scroll", scroll("report.pdf")) as ToolDispatchOutcome.ExecutionFailed
            val result = fixture.json(requireNotNull(failure.result) { failure.detail }.payload)
            assertEquals(result.toString(), "TARGET_CHANGED", result.value("status"))
            assertEquals("partial", result.value("effect"))
            assertEquals("1", result.value("steps"))
            session.awaitText("report.pdf")
        }

    private fun scroll(filename: String? = null): JsonObject {
        val until = filename?.let { ""","until":{"text":"$it","match":"exact"}""" }.orEmpty()
        return fixture.json("""{"container":{"selector":{"description":"Downloads"}},"direction":"forward"$until}""")
    }

    private fun MobileInteractionSession.activate(
        tool: String,
        node: JsonObject,
    ) {
        val action = output(tool, fixture.json("""{"target":{"ref":${node.getValue("ref")}}}"""))
        assertEquals("sent", action.value("dispatch"))
    }

    private fun MobileInteractionSession.nodes() =
        output("mobile_screen")
            .getValue("nodes")
            .jsonArray
            .map { it.jsonObject }
            .filter { it.value("offscreen") != "true" }

    private fun MobileInteractionSession.awaitText(text: String) {
        val ui = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fixture.await(text) {
            ui.rootInActiveWindow
                ?.findAccessibilityNodeInfosByText(
                    text,
                )?.any { it.isVisibleToUser && it.text == text } ==
                true
        }
        idle()
        fixture.await(text) { nodes().any { it.value("text") == text } }
    }

    private fun JsonObject.value(name: String) = get(name)?.jsonPrimitive?.content

    private fun idle() {
        val observer = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        observer.waitForIdle(500, 5000)
    }

    private fun exercise(
        page: String,
        verify: (MobileInteractionSession) -> Unit,
    ) {
        require(InstrumentationRegistry.getArguments().getString("helixSearchAndFiles") == "true")
        OwnedAccessibilityBackend(app).use { backend ->
            runBlocking { backend.connectAccessibilityOnly() }
            MobileInteractionSession(app).use { session ->
                val launch = "Ready ${System.nanoTime()}"
                app.startActivity(
                    Intent()
                        .setComponent(ComponentName(fixture.packageName, SearchAndFilesActivity::class.java.name))
                        .putExtra("page", page)
                        .putExtra("launch", launch)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
                session.awaitText(launch)
                verify(session)
            }
        }
    }
}
