package com.hilex.tools.android

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive

data class NavigationReceipt(
    val requestedDisplayId: Int? = null,
    val observedDisplayId: Int? = null,
    val handlerPackage: String? = null,
) {
    init {
        require(requestedDisplayId == null || requestedDisplayId >= 0)
        require(
            observedDisplayId == null ||
                (
                    requestedDisplayId != null && handlerPackage != null &&
                        observedDisplayId in setOf(0, requestedDisplayId)
                ),
        )
    }

    val awaitingObservation get() = requestedDisplayId != null && observedDisplayId == null
    val handoff get() = observedDisplayId == 0 && requestedDisplayId != null && requestedDisplayId > 0
}

internal fun JsonObjectBuilder.navigationSchema() {
    put("requestedDisplayId", integerSchema("Display explicitly requested for this launch."))
    put("observedDisplayId", integerSchema("Display on which the resolved handler was newly observed."))
    put("handlerPackage", stringSchema(255, "Resolved Android activity handler."))
    put("placement", enumSchema(listOf("unknown", "requested_display", "main_display"), "Observed launch placement."))
}

internal fun JsonObjectBuilder.navigationFields(receipt: NavigationReceipt) {
    receipt.requestedDisplayId?.let { put("requestedDisplayId", JsonPrimitive(it)) }
    receipt.observedDisplayId?.let { put("observedDisplayId", JsonPrimitive(it)) }
    receipt.handlerPackage?.let { put("handlerPackage", JsonPrimitive(it)) }
    val placement =
        when {
            receipt.handoff -> "main_display"
            receipt.observedDisplayId != null -> "requested_display"
            else -> "unknown"
        }
    put("placement", JsonPrimitive(placement))
}
