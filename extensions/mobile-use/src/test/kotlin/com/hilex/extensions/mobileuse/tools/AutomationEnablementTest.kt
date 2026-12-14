package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationCapability
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AutomationEnablementTest {
    @Test fun semanticAndCoordinateToolsRequestTheirOwnOperation() {
        val groups =
            mapOf(
                AutomationCapability.APPS to listOf(AutomationDeviceTools.APPS),
                AutomationCapability.LAUNCH to listOf(AutomationDeviceTools.LAUNCH),
                AutomationCapability.GLOBAL to
                    listOf(AutomationDeviceTools.SYSTEM),
                AutomationCapability.SNAPSHOT to
                    listOf(AutomationTools.FIND, AutomationTools.WAIT),
                AutomationCapability.TEXT_INPUT to listOf(AutomationTools.TYPE),
                AutomationCapability.NODE_ACTION to
                    listOf(
                        AutomationTools.SET_TEXT,
                        AutomationTools.IME_ACTION,
                        AutomationTools.SET_VALUE,
                        AutomationTools.SCROLL,
                    ),
                AutomationCapability.SCREENSHOT to listOf(AutomationDeviceTools.CAPTURE_SERIES),
                AutomationCapability.GESTURE to listOf(AutomationDeviceTools.GESTURE),
            )
        groups.forEach { (capability, tools) ->
            for (tool in tools) {
                for (granted in AutomationCapability.entries) {
                    assertEquals(tool, granted == capability, AutomationEnablement.available(tool) { it == granted })
                    assertEquals(
                        tool,
                        granted == capability,
                        AutomationEnablement.admitted(tool, json("""{"target":{"ref":"r1"}}""")) {
                            it ==
                                granted
                        },
                    )
                }
            }
        }
    }

    @Test fun discoveryDoesNotGrantAllOperationsOfACombinedTool() {
        val inputs =
            mapOf(
                "{}" to AutomationCapability.SNAPSHOT,
                """{"view":"tree"}""" to AutomationCapability.SNAPSHOT,
                """{"view":"image"}""" to AutomationCapability.SCREENSHOT,
                """{"view":"summary"}""" to AutomationCapability.OBSERVE,
            )
        for ((input, needed) in inputs) {
            for (granted in AutomationCapability.entries) {
                assertEquals(
                    granted in inputs.values,
                    AutomationEnablement.available(AutomationDeviceTools.SCREEN) {
                        it ==
                            granted
                    },
                )
                assertEquals(
                    needed == granted,
                    AutomationEnablement.admitted(AutomationDeviceTools.SCREEN, json(input)) {
                        it ==
                            granted
                    },
                )
            }
        }
        val node = AutomationCapability.NODE_ACTION
        val snapshot = AutomationCapability.SNAPSHOT
        val observe = AutomationCapability.OBSERVE
        val gesture = AutomationCapability.GESTURE
        for (tool in listOf(AutomationTools.CLICK, AutomationTools.LONG_PRESS)) {
            for (grants in listOf(
                emptySet(),
                setOf(node),
                setOf(snapshot),
                setOf(node, snapshot),
                setOf(gesture),
                setOf(observe),
                setOf(gesture, observe),
            )) {
                val visual = gesture in grants
                assertEquals(node in grants || visual, AutomationEnablement.available(tool, grants::contains))
                for ((target, expected) in mapOf(
                    """{"ref":"n"}""" to (node in grants),
                    """{"selector":{"text":"x"}}""" to (node in grants && snapshot in grants),
                    """{"point":{"x":1,"y":2}}""" to visual,
                )) {
                    assertEquals(
                        expected,
                        AutomationEnablement.admitted(tool, json("""{"target":$target}"""), grants::contains),
                    )
                }
            }
        }
    }

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
}
