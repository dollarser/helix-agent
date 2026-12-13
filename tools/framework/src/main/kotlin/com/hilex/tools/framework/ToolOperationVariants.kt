package com.hilex.tools.framework

import com.hilex.core.model.ToolOperationClass
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Closed, host-defined policy for tools whose effects depend on validated input. */
enum class ToolOperationVariants(
    val discoveryClass: ToolOperationClass,
) {
    MOBILE_SCREEN(ToolOperationClass.READ_ONLY),
    ;

    internal fun supports(descriptor: ToolDescriptor): Boolean =
        when (this) {
            MOBILE_SCREEN -> {
                descriptor.origin is ToolOrigin.PluginOrigin &&
                    descriptor.origin.pluginId == "mobile-use" &&
                    descriptor.origin.runtimeId == "mobile-use" &&
                    descriptor.name.value == "mobile_screen" &&
                    descriptor.operationClass == ToolOperationClass.LOCAL_MUTATION
            }
        }

    internal fun classify(args: JsonObject): ToolOperationClass =
        when (this) {
            MOBILE_SCREEN -> {
                val view = args["view"]
                if (view in setOf(null, JsonPrimitive("tree"), JsonPrimitive("summary"))) {
                    ToolOperationClass.READ_ONLY
                } else {
                    ToolOperationClass.LOCAL_MUTATION
                }
            }
        }
}
