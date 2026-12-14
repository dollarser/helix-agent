package com.hilex.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.tool.DevicePermissionStatusTool
import com.hilex.app.tool.PermissionRequestStatus
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

@SdkSuppress(minSdkVersion = 30)
class AllFilesPermissionFlowDeviceTest {
    private val packageName = "com.helix.test"
    private val page get() = allFilesSettingsPage(packageName)

    @Test fun availableAppPageOpensOnceWithPackageUri() {
        val attempts = mutableListOf<Intent>()
        assertEquals(PermissionRequestStatus.REQUESTED, page.launch { attempts.add(it) })
        val opened = attempts.single()
        assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, opened.action)
        assertEquals("package:$packageName", opened.dataString)
    }

    @Test fun missingAppPageOpensGeneralListWithoutPackageUri() {
        val attempts = mutableListOf<Intent>()
        val result =
            page.launch {
                attempts.add(it)
                if (it.action ==
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
                ) {
                    throw ActivityNotFoundException()
                }
            }
        assertEquals(PermissionRequestStatus.REQUESTED, result)
        assertEquals(
            listOf(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION,
            ),
            attempts.map { it.action },
        )
        assertNull(attempts.last().data)
    }

    @Test fun bothPagesUnavailableReturnFailure() {
        var attempts = 0
        val result =
            page.launch {
                attempts++
                throw ActivityNotFoundException()
            }
        assertEquals(2, attempts)
        assertEquals(PermissionRequestStatus.UNAVAILABLE, result)
    }

    @Test fun allFilesStatusToolReportsCurrentSystemGrant() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val granted = android.os.Environment.isExternalStorageManager()
        val phase = InstrumentationRegistry.getArguments().getString("hxaStoragePhase")
        if (phase == "granted" || phase == "revoked") assertEquals(phase == "granted", granted)
        val tool = DevicePermissionStatusTool.executor(SystemPermissionRequest(context)::resolve)
        val call =
            ExecutableToolCall(
                "system-grant",
                DevicePermissionStatusTool.NAME,
                "1",
                buildJsonObject { put("permission", "allFiles") },
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                NoCancellation,
            )
        val result = tool.execute(call) as ToolExecutorResult.Completed
        val status =
            result.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content
        assertEquals(if (granted) "granted" else "not-granted", status)
    }

    @Test fun grantShortCircuitsRequestAndStatusReadsNeedNoLaunch() {
        val granted = allFilesPermissionFlow(packageName, true)
        assertEquals(permissionGranted, granted)
        val call =
            ExecutableToolCall(
                "status",
                DevicePermissionStatusTool.NAME,
                "1",
                buildJsonObject { put("permission", "allFiles") },
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                NoCancellation,
            )
        val host = PermissionRequestHost()
        host.attach { _, _ -> error("An existing grant must not open settings") }
        val existing = host.dispatch(granted, call) { error("no callback") } as ToolExecutorResult.Completed
        assertEquals(buildJsonObject { put("status", "already-granted") }, existing.output)
        val denied = allFilesPermissionFlow(packageName, false)
        for ((flow, expected) in listOf(denied to "not-granted", granted to "granted")) {
            val tool = DevicePermissionStatusTool.executor { flow }
            val result = tool.execute(call) as ToolExecutorResult.Completed
            assertEquals(buildJsonObject { put("status", expected) }, result.output)
        }
    }
}
