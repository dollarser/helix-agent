package com.hilex.tools.framework

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Availability identities, not executable aliases. A background launch requires both switches. */
object BashBackgroundPermission {
    // Keep the existing durable background-launch switch, including user disables at any scope.
    const val AVAILABILITY_KEY = "code_linux_job_start"

    fun isBash(descriptor: ToolDescriptor): Boolean =
        descriptor.name.value == "bash" && descriptor.origin == ToolOrigin.BuiltInOrigin

    fun requested(arguments: JsonObject): Boolean = arguments["run_in_background"] == JsonPrimitive(true)

    fun keys(
        descriptor: ToolDescriptor,
        background: Boolean,
    ): List<String> =
        if (background &&
            isBash(descriptor)
        ) {
            listOf(descriptor.name.value, AVAILABILITY_KEY)
        } else {
            listOf(descriptor.name.value)
        }
}
