package com.hilex.app.eval

import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.AutomationServiceState
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A crowded real DocumentsUI folder must expose the selected item's menu, not its hidden directory menu. */
class MobileSelectionMenuDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val fixture = MobileInteractionFixture()

    @Test fun selectedFileExposesItsVisibleContextMenu() {
        require(InstrumentationRegistry.getArguments().getString("helixSelectionMenu") == "true")
        if (MobilePilotHostFixture.requested()) MobilePilotHostFixture().prepare()
        val center = AutomationPermissionCenter(app)
        fixture.await("Helix accessibility connection (scripts/run-mobile-pilot.py documents)") {
            center.serviceState() == AutomationServiceState.CONNECTED
        }
        val report = JSONObject()
        try {
            MobileInteractionSession(app).use { session ->
                prepareFolder()
                session.output("mobile_screen", buildJsonObject { put("view", "summary") })
                SystemClock.sleep(1000)
                val snapshot = session.output("mobile_screen")
                report.put("before", JSONObject(snapshot.toString()))
                val nodes = snapshot.getValue("nodes").jsonArray.map { it.jsonObject }
                val label =
                    nodes.first {
                        it["text"]?.jsonPrimitive?.content?.startsWith("helix_menu_") == true &&
                            it["actions"]?.jsonArray?.any { action ->
                                action.jsonPrimitive.content ==
                                    "mobile_long_press"
                            } ==
                            true
                    }
                val ref = label.getValue("ref").jsonPrimitive.content
                val action =
                    session.output(
                        "mobile_long_press",
                        fixture.json("""{"target":{"ref":"$ref"}}"""),
                    )
                assertEquals("sent", action.getValue("dispatch").jsonPrimitive.content)
                report.put("longClick", JSONObject(action.toString()))
                SystemClock.sleep(1000)
                report.put("rawSelected", inspect())
                val selected = session.output("mobile_screen")
                report.put("selected", JSONObject(selected.toString()))
                assertTrue(
                    selected
                        .getValue("capturedNodeCount")
                        .jsonPrimitive.content
                        .toInt() > 200,
                )
                openContextMenu(session, report)
            }
        } finally {
            val directory = File(app.filesDir, "mobile-selection-evidence").apply { mkdirs() }
            File(directory, "menu.json").writeText(report.toString(2))
        }
    }

    private fun openContextMenu(
        session: MobileInteractionSession,
        report: JSONObject,
    ) {
        val query = """{"selector":{"description":"More options","state":{"clickable":true},"match":"exact"}}"""
        val found = session.output("mobile_find", fixture.json(query))
        report.put("menuTarget", JSONObject(found.toString()))
        assertTrue(
            found
                .getValue("observedMatches")
                .jsonPrimitive.content
                .toInt() > 1,
        )
        val menu =
            found.getValue("nodes").jsonArray.map { it.jsonObject }.single { node ->
                node["ancestorContexts"]?.jsonArray?.any { context ->
                    context.jsonObject
                        .getValue("labels")
                        .jsonArray
                        .any { it.jsonPrimitive.content == "1 selected" }
                } == true
            }
        val ref = menu.getValue("ref").jsonPrimitive.content
        val action = session.output("mobile_click", fixture.json("""{"target":{"ref":"$ref"}}"""))
        assertEquals("sent", action.getValue("dispatch").jsonPrimitive.content)
        report.put("menuClick", JSONObject(action.toString()))
        val expected = """{"condition":"present","selector":{"text":"Move to","match":"contains"},"timeoutMs":3000}"""
        val wait = session.output("mobile_wait", fixture.json(expected))
        report.put("menu", JSONObject(session.output("mobile_screen").toString()))
        report.put("wait", JSONObject(wait.toString()))
        assertEquals("present", wait.getValue("condition").jsonPrimitive.content)
        assertEquals("FOUND", wait.getValue("status").jsonPrimitive.content)
        assertTrue(
            report
                .getJSONObject("menu")
                .getJSONArray("nodes")
                .toString()
                .contains("Move to"),
        )
    }

    private fun prepareFolder() {
        app.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(
                    Uri.parse("content://com.android.externalstorage.documents/document/primary%3APodcasts"),
                    "vnd.android.document/directory",
                ).setPackage("com.google.android.documentsui")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        fixture.await("scrollable Podcasts fixture directory", ::scrollFolderOnce)
        SystemClock.sleep(1000)
    }

    private fun scrollFolderOnce(): Boolean {
        val root = fixtureAccessibilityService().rootInActiveWindow ?: return false
        return try {
            val lists = root.findAccessibilityNodeInfosByViewId("com.google.android.documentsui:id/dir_list")
            try {
                lists.singleOrNull()?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
            } finally {
                lists.forEach { it.recycle() }
            }
        } finally {
            root.recycle()
        }
    }

    private fun inspect(): JSONArray {
        val output = JSONArray()

        fun visit(
            node: AccessibilityNodeInfo,
            path: List<Int>,
        ) {
            try {
                check(path.size <= 64 && output.length() < 4000)
                val bounds = Rect().also(node::getBoundsInScreen)
                output.put(
                    JSONObject()
                        .put("path", JSONArray(path))
                        .put("text", node.text?.toString())
                        .put("description", node.contentDescription?.toString())
                        .put("viewId", node.viewIdResourceName)
                        .put("visible", node.isVisibleToUser)
                        .put("bounds", bounds.toShortString())
                        .put("actions", JSONArray(node.actionList.map { it.id })),
                )
                for (index in 0 until node.childCount) node.getChild(index)?.let { visit(it, path + index) }
            } finally {
                node.recycle()
            }
        }
        visit(checkNotNull(fixtureAccessibilityService().rootInActiveWindow), emptyList())
        return output
    }
}
