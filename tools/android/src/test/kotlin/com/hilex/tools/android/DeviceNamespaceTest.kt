package com.hilex.tools.android

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolOperationClass
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DeviceNamespaceTest {
    @Test fun registrationExposesOnlyNewSystemNames() {
        val registry = ToolRegistry()
        AndroidSystemTools.registerAll(registry, Bridge())
        assertEquals(
            setOf(
                "device_info",
                "device_open_url",
                "device_open_settings",
                "device_clipboard_read",
                "device_clipboard_write",
            ),
            registry.all().map { it.name.value }.toSet(),
        )
        listOf(
            "android.open_uri",
            "android.open_settings",
            "clipboard.read",
            "clipboard.write",
        ).forEach {
            assertFalse(registry.all().any { tool -> tool.name.value == it })
        }
    }

    @Test fun deviceInfoAcceptsOnlyEmptyArgumentsAndHonorsCancellation() {
        val descriptor = DeviceInfoTool.descriptor()
        assertEquals(ToolOperationClass.READ_ONLY, descriptor.operationClass)
        val empty = buildJsonObject {}
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, empty))
        val extra = buildJsonObject { put("property", JsonPrimitive("serial")) }
        assertTrue(ToolSchemaValidator.validate(descriptor.inputSchema, extra) is ToolSchemaValidation.Invalid)
        val call =
            ExecutableToolCall(
                "call",
                "device_info",
                "1",
                buildJsonObject {},
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(5),
                object : CancelSignal {
                    override fun isCancelled() = true
                },
            )
        assertEquals(ToolExecutorResult.Cancelled, DeviceInfoTool.execute(call))
    }

    private class Bridge : AndroidSystemBridge {
        override fun openUri(url: String): OpenUriOutcome = error("unused")

        override fun openSettings(
            target: AndroidSettingsTarget,
            packageName: String,
        ): OpenSettingsOutcome = error("unused")

        override fun clipboardRead(): ClipboardReadOutcome = error("unused")

        override fun clipboardWrite(text: String): ClipboardWriteOutcome = error("unused")
    }
}
