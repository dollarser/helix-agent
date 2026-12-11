package com.hilex.feature.conversation.presentation

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.core.agent.TurnInterruptionNotice
import com.hilex.feature.conversation.R

/** A fact about the original turn, not a new action or a result receipt. */
@Composable
@Suppress("FunctionName")
fun InterruptionNoticeLine(
    notice: TurnInterruptionNotice,
    originalTurnId: String,
) {
    Text(
        stringResource(
            when (notice) {
                TurnInterruptionNotice.INTERRUPTED -> R.string.turn_notice_interrupted
                TurnInterruptionNotice.UNKNOWN_EFFECTS -> R.string.turn_notice_unknown
                TurnInterruptionNotice.INSPECTION_UNAVAILABLE -> R.string.turn_notice_inspection_unavailable
            },
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("turn-interruption-$originalTurnId"),
    )
}

@Composable
@Suppress("FunctionName")
internal fun AssistantRecoveryNotice(message: MessageUi) {
    val notice = message.interruptionNotice
    val original = message.turnId
    if (message.role == "assistant" && notice != null && original != null) {
        InterruptionNoticeLine(notice, original)
    }
}
