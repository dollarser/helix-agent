package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationCapability
import com.hilex.extensions.mobileuse.automation.AutomationCapability.NODE_ACTION
import com.hilex.extensions.mobileuse.automation.AutomationCapability.SNAPSHOT
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Availability is per operation; app discovery does not require a screen-control service. */
object AutomationEnablement {
    val screenViews =
        mapOf(
            "tree" to AutomationCapability.SNAPSHOT,
            "summary" to AutomationCapability.OBSERVE,
            "image" to AutomationCapability.SCREENSHOT,
        )

    fun available(
        tool: String?,
        supports: (AutomationCapability) -> Boolean,
    ): Boolean =
        when (tool) {
            AutomationDeviceTools.SCREEN -> {
                screenViews.values.any(supports)
            }

            AutomationTools.CLICK, AutomationTools.LONG_PRESS -> {
                supports(AutomationCapability.NODE_ACTION) ||
                    supports(AutomationCapability.GESTURE)
            }

            else -> {
                capabilityFor(tool)?.let(supports) == true
            }
        }

    fun admitted(
        tool: String,
        args: JsonObject,
        supports: (AutomationCapability) -> Boolean,
    ): Boolean =
        when (tool) {
            AutomationDeviceTools.SCREEN -> {
                val view = args["view"] ?: JsonPrimitive("tree")
                screenViews.entries.any { (name, capability) -> view == JsonPrimitive(name) && supports(capability) }
            }

            AutomationTools.CLICK, AutomationTools.LONG_PRESS -> {
                when ((args["target"] as? JsonObject)?.keys) {
                    setOf("point") -> supports(AutomationCapability.GESTURE)
                    setOf("selector") -> supports(SNAPSHOT) && supports(NODE_ACTION)
                    setOf("ref") -> supports(AutomationCapability.NODE_ACTION)
                    else -> false
                }
            }

            AutomationTools.SET_TEXT, AutomationTools.SET_VALUE, AutomationTools.IME_ACTION -> {
                fieldAdmitted(args, supports)
            }

            else -> {
                capabilityFor(tool)?.let(supports) == true
            }
        }

    private fun fieldAdmitted(
        args: JsonObject,
        supports: (AutomationCapability) -> Boolean,
    ): Boolean {
        val fields = (args["target"] as? JsonObject)?.keys
        val read = fields == setOf("selector") || args["after"] == JsonPrimitive("snapshot")
        return fields in setOf(setOf("ref"), setOf("selector")) && supports(NODE_ACTION) &&
            (!read || supports(SNAPSHOT))
    }

    private fun capabilityFor(tool: String?): AutomationCapability? =
        when (tool) {
            AutomationDeviceTools.APPS -> AutomationCapability.APPS

            AutomationDeviceTools.LAUNCH -> AutomationCapability.LAUNCH

            AutomationDeviceTools.SYSTEM -> AutomationCapability.GLOBAL

            AutomationTools.FIND, AutomationTools.WAIT -> AutomationCapability.SNAPSHOT

            AutomationTools.TYPE -> AutomationCapability.TEXT_INPUT

            AutomationTools.SET_TEXT,
            AutomationTools.IME_ACTION, AutomationTools.SET_VALUE, AutomationTools.SCROLL,
            -> AutomationCapability.NODE_ACTION

            AutomationDeviceTools.CAPTURE_SERIES -> AutomationCapability.SCREENSHOT

            AutomationDeviceTools.SWIPE, AutomationDeviceTools.GESTURE -> AutomationCapability.GESTURE

            else -> null
        }
}
