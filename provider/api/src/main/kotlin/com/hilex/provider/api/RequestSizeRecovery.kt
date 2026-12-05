package com.hilex.provider.api

import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ToolImageOmission
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

private const val HISTORY_OMISSION =
    "\n[Middle of historical tool output omitted for the deployment byte limit. " +
        "Consult the tool log or observe current state before relying on omitted details. Do not replay effects.]\n"

public fun historicalToolPreview(
    message: ModelMessage,
    previewChars: Int,
): ModelMessage? {
    require(previewChars in 1..512)
    val text = message.text
    val delivery = text.lastIndexOf("\nDelivery facts: ").takeIf { it >= 0 } ?: text.length
    val fitsPreview = delivery <= previewChars * 2 + HISTORY_OMISSION.length
    if (message.role != ModelRole.TOOL || message.isToolError || fitsPreview) return null
    val prefix = text.take(previewChars).dropLastWhile { it.isHighSurrogate() }
    val suffix = text.substring(delivery - previewChars, delivery).dropWhile { it.isLowSurrogate() }
    return message.copy(
        text = prefix + HISTORY_OMISSION + suffix + text.substring(delivery),
        toolTextPreview = com.hilex.core.model.ToolTextPreview.REQUEST_BUDGET,
    )
}

/** A single smaller inference projection. The original call/result transcript remains authoritative. */
internal fun ModelRequest.reducedAfterSizeRejection(): ModelRequest? {
    val protectedFrom =
        maxOf(
            messages.indexOfLast { it.toolCalls.isNotEmpty() },
            messages.indexOfLast { it.role == ModelRole.USER },
        )
    val reduced =
        messages.mapIndexed { index, message ->
            val preview = if (index < protectedFrom) historicalToolPreview(message, 128) ?: message else message
            omitToolPixelsForSize(preview) ?: preview
        }
    return if (reduced == messages) null else copy(messages = reduced)
}

/** Leave the local size rejection intact when even the required omission notice cannot fit. */
public fun omitToolPixelsForSize(message: ModelMessage): ModelMessage? {
    val omission = ToolImageOmission.IMAGE_BUDGET_EXCEEDED
    if (message.role != ModelRole.TOOL || message.images.isEmpty() ||
        message.text.length + omission.notice.length > 262_144
    ) {
        return null
    }
    return message.copy(
        images = emptyList(),
        imageOmission = omission,
        toolImageSelection =
            message.toolImageSelection?.let {
                it.copy(
                    included = emptyList(),
                    omitted =
                        it.omitted + omission,
                )
            },
    )
}

/** Re-enter the host's bound-target checks before a second network submission in the same stream. */
public class SizeRetryAuthorization(
    public val rejection: suspend () -> ModelEvent.Error?,
) : AbstractCoroutineContextElement(Key) {
    public companion object Key : CoroutineContext.Key<SizeRetryAuthorization>
}
