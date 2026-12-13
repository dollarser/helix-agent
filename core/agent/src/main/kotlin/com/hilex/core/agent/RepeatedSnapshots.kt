package com.hilex.core.agent

import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ToolTextDelivery
import com.hilex.core.model.ToolTextPreview

/** Run after inline admission. Each run ends with a full observation and its fresh action handles. */
internal object RepeatedSnapshots {
    fun project(messages: MutableList<ModelMessage>): Boolean {
        var changed = false
        var previous: Int? = null
        messages.forEachIndexed { index, message ->
            when {
                message.role == ModelRole.USER || message.role == ModelRole.SYSTEM -> {
                    previous = null
                }

                message.role == ModelRole.TOOL && message.toolName?.value == "mobile_screen" -> {
                    val current =
                        message.toolTextDelivery?.takeIf {
                            it.observation != null &&
                                message.toolTextPreview == null
                        }
                    if (current != null && previous != null) {
                        val earlier = requireNotNull(previous)
                        val original = messages[earlier]
                        val shortened = shorten(original, current)
                        if (shortened !== original) {
                            messages[earlier] = shortened
                            changed = true
                        }
                    }
                    previous = current?.let { index }
                }
            }
        }
        return changed
    }

    private fun shorten(
        earlier: ModelMessage,
        current: ToolTextDelivery,
    ): ModelMessage {
        val delivery = requireNotNull(earlier.toolTextDelivery)
        val old = requireNotNull(delivery.observation)
        val next = requireNotNull(current.observation)
        val sameTurn = delivery.readReference?.substringBefore('/') == current.readReference?.substringBefore('/')
        val repeated = old.fingerprint == next.fingerprint && old.observedAtMillis <= next.observedAtMillis
        return if (sameTurn && repeated && old.repeatedText.length < earlier.text.length) {
            earlier.copy(text = old.repeatedText, toolTextPreview = ToolTextPreview.REPEATED_SNAPSHOT)
        } else {
            earlier
        }
    }
}
