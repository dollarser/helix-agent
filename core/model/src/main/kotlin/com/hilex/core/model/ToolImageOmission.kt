package com.hilex.core.model

/** Host-derived request projection, never a rewrite of a persisted tool result. */
enum class ToolImageOmission(
    val explanation: String,
) {
    RESPONSE_REVIEW("RESPONSE_REVIEW: use the recorded tool results; historical tool pixels are not resent"),
    OUTSIDE_RECENT_WINDOW("OUTSIDE_RECENT_WINDOW: pixels from this saved result are omitted from this request"),
    ARTIFACT_UNAVAILABLE("ARTIFACT_UNAVAILABLE: the saved image could not be verified for this request"),
    VISION_UNAVAILABLE("VISION_UNAVAILABLE"),
    IMAGE_BUDGET_EXCEEDED(
        "IMAGE_BUDGET_EXCEEDED: use semantic inspection or a smaller image; do not repeat the preceding action",
    ),
    DISCLOSURE_UNAVAILABLE("PIXELS_NOT_SENT: data disclosure declined or unavailable"),
    ;

    val notice: String
        get() = "\n[TOOL IMAGE NOT PRESENTED: $explanation. Do not claim to have seen these pixels.]"
}

/** One-based ordinals among this result's saved images, in their original order. */
data class ToolImageSelection(
    val included: List<Int>,
    val total: Int,
    val omitted: Set<ToolImageOmission>,
) {
    init {
        require(total > included.size && included.size <= ModelMessage.MAX_IMAGES_PER_MESSAGE)
        require(included == included.distinct().sorted() && included.all { it in 1..total } && omitted.isNotEmpty())
    }

    val notice: String get() =
        "\n[Attached saved image numbers: ${included.joinToString().ifEmpty { "none" }} of $total. " +
            "Other pixels omitted: ${omitted.joinToString { it.name }}.]"
}
