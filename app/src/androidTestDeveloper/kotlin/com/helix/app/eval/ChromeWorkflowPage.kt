package com.helix.app.eval

import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.UUID

/** Independent observations of the Chrome page, outside the model's tool results. */
internal object ChromeWorkflowPage {
    const val PACKAGE = "com.android.chrome"
    private const val VERSION = "chrome://version"

    fun value(
        round: Int,
        address: Boolean,
    ): String {
        if (address) return VERSION
        return if (round == 1) "主题" else "搜索引擎"
    }

    // A fresh loopback document per round: no network, Chrome internals or prior tab state required.
    fun openBaseline(context: Context): String {
        val marker = "Welcome ${UUID.randomUUID()}"
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val path = "/${UUID.randomUUID()}"
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:${server.localPort}$path"))
                    .setPackage(PACKAGE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            val body = "<!doctype html><title>Start</title><h1>$marker</h1>".toByteArray()
            awaitStartRequest(server, path, body)
        }
        return marker
    }

    private fun awaitStartRequest(
        server: ServerSocket,
        path: String,
        body: ByteArray,
    ) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        server.soTimeout = 1000
        while (SystemClock.elapsedRealtime() < deadline) {
            try {
                if (serveStart(server, path, body)) return
            } catch (_: SocketTimeoutException) {
                // Chrome may speculatively connect without sending a request.
            }
        }
        error("Chrome did not request the owned start document")
    }

    private fun serveStart(
        server: ServerSocket,
        path: String,
        body: ByteArray,
    ): Boolean =
        server.accept().use { socket ->
            socket.soTimeout = 1000
            val reader = socket.getInputStream().bufferedReader()
            if (reader.readLine()?.substringBeforeLast(' ') != "GET $path") return@use false
            while (!reader.readLine().isNullOrEmpty()) Unit
            val headers =
                "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nCache-Control: no-store\r\n" +
                    "Connection: close\r\nContent-Length: ${body.size}\r\n\r\n"
            socket.getOutputStream().apply {
                write(headers.toByteArray())
                write(body)
                flush()
            }
            true
        }

    fun observe(
        value: String,
        startMarker: String? = null,
    ): JSONObject {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
        val root = automation.rootInActiveWindow
        val state = JSONObject().put("package", root?.packageName?.toString().orEmpty())
        if (value == VERSION) {
            @Suppress("DEPRECATION") // The int overload also works on API 29.
            val installedVersion =
                instrumentation.targetContext.packageManager
                    .getPackageInfo(PACKAGE, 0)
                    .versionName
                    .orEmpty()
            state.put("expectedAddress", VERSION).put("installedVersion", installedVersion)
        }
        if (root?.packageName != PACKAGE) return state
        val bar = root.findAccessibilityNodeInfosByViewId("$PACKAGE:id/url_bar").singleOrNull { it.isVisibleToUser }
        val address =
            bar
                ?.text
                ?.toString()
                .orEmpty()
                .trimEnd('/')
        state.put("address", address)
        val page = inspectWebPage(root)
        if (startMarker != null) observeStart(root, state, page, startMarker)
        state
            .put(
                "startDocumentVisible",
                startMarker != null && (startMarker in page.labels || state.optBoolean("startTextFound")),
            ).put("addressEditing", bar?.isFocused == true)
            .put(
                "suggestionsVisible",
                root
                    .findAccessibilityNodeInfosByViewId(
                        "$PACKAGE:id/omnibox_suggestions_dropdown",
                    ).any {
                        it.isVisibleToUser
                    },
            )
        return if (value == VERSION) {
            observeVersion(state, root, page, bar == null)
        } else {
            val labels = if (value == "主题") listOf("深色", "浅色") else listOf("Google", "Bing", "必应", "百度")
            val choices =
                labels.filter { label ->
                    root.findAccessibilityNodeInfosByText(label).any { it.isVisibleToUser }
                }
            val title = root.findAccessibilityNodeInfosByText(value).any { it.isVisibleToUser && it.text == value }
            state.put("pageTitleVisible", title).put("visibleChoices", JSONArray(choices))
        }
    }

    private fun observeStart(
        root: AccessibilityNodeInfo,
        state: JSONObject,
        page: WebPage,
        startMarker: String,
    ) {
        val matching =
            root.findAccessibilityNodeInfosByText(startMarker).any {
                it.isVisibleToUser &&
                    it.text?.toString() == startMarker
            }
        state
            .put(
                "startTextFound",
                matching,
            ).put("webRootVisible", page.visible)
            .put("labelCount", page.labels.size)
            .put(
                "chromeNetworkError",
                page.labels
                    .filter {
                        it.startsWith("ERR_") || it.startsWith("net::ERR_")
                    }.take(2)
                    .joinToString(),
            )
    }

    private fun observeVersion(
        state: JSONObject,
        root: AccessibilityNodeInfo,
        page: WebPage,
        noAddressBar: Boolean,
    ): JSONObject {
        val version = state.getString("installedVersion")
        val pattern = Regex("(?<![0-9.])${Regex.escape(version)}(?![0-9.])")
        val about =
            listOf("关于 Chrome", "About Chrome").any { title ->
                root.findAccessibilityNodeInfosByText(title).any {
                    it.isVisibleToUser &&
                        it.text?.toString() == title
                }
            }
        val nativeVersion =
            version.isNotBlank() &&
                root.findAccessibilityNodeInfosByText(version).any {
                    it.isVisibleToUser && pattern.containsMatchIn(it.text?.toString().orEmpty())
                }
        return state
            .put("nativeAboutTitle", about && noAddressBar && !page.visible)
            .put("nativeVersionVisible", nativeVersion)
            .put("bodyVersionVisible", version.isNotBlank() && page.labels.any(pattern::containsMatchIn))
    }

    private data class WebPage(
        var visible: Boolean = false,
        val labels: MutableList<String> = mutableListOf(),
    )

    private fun inspectWebPage(root: AccessibilityNodeInfo): WebPage {
        val page = WebPage()

        fun visit(
            node: AccessibilityNodeInfo,
            insidePage: Boolean,
        ) {
            val webRoot = node.className == "android.webkit.WebView" && node.isVisibleToUser
            if (webRoot) page.visible = true
            val inPage = insidePage || webRoot
            if (inPage && node.isVisibleToUser) {
                listOfNotNull(node.text, node.contentDescription)
                    .map { it.toString().trim() }
                    .filterTo(page.labels) { it.isNotEmpty() }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, inPage) }
        }
        visit(root, false)
        return page
    }

    fun isBaseline(state: JSONObject): Boolean =
        state.optString("package") == PACKAGE &&
            state.optBoolean("startDocumentVisible") && !state.optBoolean("addressEditing") &&
            !state.optBoolean("suggestionsVisible")

    fun matches(state: JSONObject): Boolean {
        if (state.optString("package") != PACKAGE) return false
        return if (state.has("expectedAddress")) {
            !state.optBoolean("addressEditing") && !state.optBoolean("suggestionsVisible") &&
                (
                    (state.optString("address") == VERSION && state.optBoolean("bodyVersionVisible")) ||
                        (state.optBoolean("nativeAboutTitle") && state.optBoolean("nativeVersionVisible"))
                )
        } else {
            state.optBoolean("pageTitleVisible") && state.getJSONArray("visibleChoices").length() >= 2
        }
    }
}
