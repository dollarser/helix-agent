package com.helix.core.model

/** Host-derived request projection, never a rewrite of a persisted tool result. */
enum class ToolImageOmission(
    val explanation: String,
) {
    RESPONSE_REVIEW("RESPONSE_REVIEW: use the recorded tool results; historical tool pixels are not resent"),
    OUTSIDE_RECENT_WINDOW("OUTSIDE_RECENT_WINDOW: use view_image again"),
    VISION_UNAVAILABLE("VISION_UNAVAILABLE"),
    IMAGE_BUDGET_EXCEEDED(
        "IMAGE_BUDGET_EXCEEDED: use semantic inspection or a smaller image; do not repeat the preceding action",
    ),
    DISCLOSURE_UNAVAILABLE("PIXELS_NOT_SENT: data disclosure declined or unavailable"),
    ;

    val notice: String
        get() = "\n[TOOL IMAGE NOT PRESENTED: $explanation. Do not claim to have seen these pixels.]"
}
