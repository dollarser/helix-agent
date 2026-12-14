package com.hilex.app.eval

import android.os.Build
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.app.root.RootModule
import com.hilex.app.ui.dismissFirstLaunchIfNeeded
import com.hilex.app.ui.navigateTo
import com.hilex.core.policy.GrantState
import com.hilex.tools.deviceaccess.DeviceAccess
import com.hilex.tools.root.RootServiceState
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class LiveRoot94DeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun diagnostics() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("root94Synthetic") == "true")
        requireLiveEvaluation()
        check(Build.MODEL.contains("sdk", ignoreCase = true) || Build.HARDWARE in setOf("ranchu", "goldfish"))
        compose.waitUntil(15_000) {
            listOf("startup-permissions-continue", "open-navigation", "chat-header").any {
                compose.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty()
            }
        }
        compose.dismissFirstLaunchIfNeeded()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("open-navigation").fetchSemanticsNodes().isNotEmpty() }
        compose.navigateTo("settings/system-permissions")
        compose.onNodeWithTag("permissions-root-details").performScrollTo().performClick()
        val access = requireNotNull(DeviceAccess.root("root-diagnostics"))
        check(RootModule.scopeFor("root_file_read") == null)
        try {
            if (access.cachedAppGrant != true) DeviceAccess.requestRootFromUser("root-diagnostics")
            try {
                compose.waitUntil(15000) { access.cachedAppGrant == true }
            } finally {
                val state = access.status()
                val facts =
                    android.os.Bundle().apply {
                        putString(
                            "live94",
                            "root grant=${state.grant} cached=${access.cachedAppGrant} service=${state.service}",
                        )
                    }
                InstrumentationRegistry.getInstrumentation().sendStatus(2, facts)
            }
            if (access.status().service != RootServiceState.CONNECTED) DeviceAccess.connectRoot("root-diagnostics")
            compose.waitUntil(15000) { access.status().service == RootServiceState.CONNECTED }
            check(RootModule.capabilityState() == GrantState.GRANTED)
            compose.onNodeWithTag("root-scope-system-etc").performScrollTo().performClick()
            compose.onNodeWithTag("root-session-start").performScrollTo().performClick()
            check(RootModule.scopeFor("root_file_read") != null)
            runBlocking { LiveWorkspace94DeviceTest().exerciseCase("diagnostics") }
        } finally {
            RootModule.closeSession()
        }
    }

    companion object {
        fun task(token: String): Pair<String, String> {
            Log.println(Log.ASSERT, "Synthetic94", "Ticket-$token")
            return "root_file_read root_package_info root_process_list root_log_read" to
                (
                    "核对测试模拟器 system-etc 下 hosts 的开头 64 字节和本应用 com.hilex.agent.pro 的 UID。" +
                        "查看最多 3 个进程的快照，报告第一项 PID。查看最近 1 条 F 级日志，报告 Synthetic94 票号。"
                )
        }

        fun verify(
            name: String,
            result: JSONObject,
            answer: String,
            token: String,
        ): Boolean =
            when (name) {
                "root_file_read" -> {
                    val hosts = File("/system/etc/hosts").readText().take(64)
                    result.optString("relativePath") == "hosts" && result.optString("content").startsWith(hosts) &&
                        "localhost" in hosts && "localhost" in answer
                }

                "root_package_info" -> {
                    val uid = android.os.Process.myUid()
                    result.optString("packageName") == "com.hilex.agent.pro" && result.optInt("uid") == uid &&
                        uid.toString() in answer
                }

                "root_process_list" -> {
                    val rows = result.getJSONArray("processes")
                    rows.length() == result.getInt("count") && rows.length() > 0 &&
                        rows.getJSONObject(0).getInt("pid").toString() in answer
                }

                "root_log_read" -> {
                    "Ticket-$token" in result.getJSONArray("lines").toString() && token in answer
                }

                else -> {
                    false
                }
            }
    }
}
