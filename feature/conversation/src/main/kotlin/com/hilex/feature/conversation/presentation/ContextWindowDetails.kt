@file:Suppress("FunctionName")

package com.hilex.feature.conversation.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hilex.feature.conversation.R

@Composable
internal fun ContextWindowDetails(
    usage: ChatContextUsage,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_context_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                UsageSummary(usage)
                UsageBreakdown(usage)
                WindowSource(usage)
            }
        },
        confirmButton = {
            TextButton(onDismiss, modifier = Modifier.testTag("chat-context-details-close")) {
                Text(stringResource(R.string.chat_context_close))
            }
        },
    )
}

@Composable
private fun UsageSummary(usage: ChatContextUsage) {
    val unknown = stringResource(R.string.chat_context_unknown)
    val used = usage.usedTokens?.takeIf { it >= 0 }
    val window = usage.windowTokens?.takeIf { it > 0 }
    val usedLabel =
        when {
            used == null -> unknown
            usage.estimatedAfterCompaction || usage.projectedTokens != null -> "≈$used"
            used == 0L -> "0"
            else -> "≥$used"
        }
    val percentage = usage.percentage
    val headline =
        if (percentage != null) {
            stringResource(R.string.chat_context_percent_used, "$percentage%")
        } else {
            stringResource(R.string.chat_context_usage_unknown)
        }
    Text(headline, style = MaterialTheme.typography.titleLarge)
    Text(
        stringResource(
            R.string.chat_context_usage,
            usedLabel,
            window?.let { if (usage.estimatedWindow) "≈$it" else "$it" } ?: unknown,
        ),
        modifier = Modifier.testTag("chat-context-usage-details"),
    )
}

private data class Portion(
    val label: Int,
    val tokens: Long,
    val color: Color,
    val upperBound: Boolean = false,
)

@Composable
private fun ChatContextBreakdown.portions(): List<Portion> {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return listOf(
        Portion(R.string.chat_context_history, history, if (dark) Color(0xFF338CED) else Color(0xFF257DE0)),
        Portion(R.string.chat_context_instructions, instructions, if (dark) Color(0xFFE76624) else Color(0xFFF47230)),
        Portion(R.string.chat_context_tools, tools, if (dark) Color(0xFF00A888) else Color(0xFF00B894)),
        Portion(R.string.chat_context_images, images, if (dark) Color(0xFFD28E05) else Color(0xFFF2A600)),
    )
}

@Composable
private fun UsageBreakdown(usage: ChatContextUsage) {
    val used = usage.usedTokens?.takeIf { it >= 0 }
    val measured = usage.inputTokens?.takeIf { it >= 0 && !usage.estimatedAfterCompaction }
    val window = usage.windowTokens?.takeIf { it > 0 }
    val estimates = usage.breakdown?.portions().orEmpty()
    val difference = unattributed(measured, estimates)
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val gap =
        difference?.takeIf { it > 0 }?.let {
            Portion(R.string.chat_context_gap, it, if (dark) Color(0xFFE24D8B) else Color(0xFFEE7FAC))
        }
    val growth =
        usage.projectedTokens?.takeIf { measured != null && it >= measured }?.let {
            Portion(
                R.string.chat_context_growth,
                it - requireNotNull(measured),
                if (dark) Color(0xFF9887EF) else Color(0xFF6A4CE2),
            )
        }
    val remaining =
        if (window != null && used != null) {
            remainingCapacity(usage, used, window, estimates + listOfNotNull(gap, growth), difference)
        } else {
            null
        }
    InputDetails(usage, measured)
    HorizontalDivider()
    Text(
        stringResource(R.string.chat_context_estimate),
        Modifier.semantics {
            heading()
        },
        style = MaterialTheme.typography.titleSmall,
    )
    if (estimates.isEmpty()) Text(stringResource(R.string.chat_context_missing))
    estimates.forEach { PortionRow(it, window) }
    if (difference != null && difference < 0) Text(stringResource(R.string.chat_context_excess))
    listOfNotNull(gap, growth, remaining).forEach { PortionRow(it, window) }
}

@Composable
private fun remainingCapacity(
    usage: ChatContextUsage,
    used: Long,
    window: Long,
    categories: List<Portion>,
    difference: Long?,
): Portion {
    val upperBound = !usage.estimatedAfterCompaction && usage.projectedTokens == null && used in 1 until window
    val colors = MaterialTheme.colorScheme
    val free =
        Portion(R.string.chat_context_remaining, (window - used).coerceAtLeast(0), colors.outlineVariant, upperBound)
    if (!upperBound) {
        val occupied =
            if (difference != null && difference >= 0 && used <= window) {
                categories
            } else {
                listOf(Portion(R.string.chat_context_used, used.coerceAtMost(window), colors.primary))
            }
        WindowBar(occupied + free, window)
    }
    return free
}

// A negative remainder means the estimates exceed the measurement. Subtraction avoids sum overflow.
private fun unattributed(
    measured: Long?,
    estimates: List<Portion>,
): Long? =
    measured?.takeIf { estimates.isNotEmpty() }?.let { input ->
        estimates.fold(input) { left, item -> if (item.tokens > left) -1L else left - item.tokens }
    }

@Composable
private fun InputDetails(
    usage: ChatContextUsage,
    measured: Long?,
) {
    when {
        usage.estimatedAfterCompaction -> {
            Text(stringResource(R.string.chat_context_compacted))
        }

        measured == 0L && usage.breakdown == null && usage.projectedTokens == null -> {
            Text(stringResource(R.string.chat_context_empty))
        }

        measured != null -> {
            Text(stringResource(R.string.chat_context_measured, measured.toString()))
            usage.cachedInputTokens?.takeIf { it in 0..measured }?.let {
                Text(stringResource(R.string.chat_context_cached, it.toString()))
            }
        }
    }
}

@Composable
private fun WindowBar(
    portions: List<Portion>,
    window: Long,
) {
    Row(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape)) {
        portions.filter { it.tokens > 0 }.forEachIndexed { index, item ->
            Box(
                Modifier
                    .weight((item.tokens.toDouble() / window).toFloat())
                    .height(12.dp)
                    .padding(start = if (index == 0) 0.dp else 1.dp)
                    .background(item.color),
            )
        }
    }
}

@Composable
private fun PortionRow(
    item: Portion,
    window: Long?,
) {
    val amount = if (item.upperBound) "≤${item.tokens}" else item.tokens.toString()
    val value =
        if (window == null) {
            stringResource(R.string.chat_context_count, amount)
        } else {
            val percent = item.tokens.toDouble() / window * 100
            val label =
                when {
                    item.upperBound -> "≤${kotlin.math.ceil(percent).toLong()}%"
                    item.tokens > 0 && percent < 1 -> "<1%"
                    else -> "${percent.toLong()}%"
                }
            stringResource(R.string.chat_context_portion, amount, label)
        }
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).background(item.color, CircleShape))
        Text(stringResource(item.label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End)
    }
}

@Composable
private fun WindowSource(usage: ChatContextUsage) {
    val label =
        when (usage.windowSource) {
            "provider" -> R.string.chat_context_provider
            "manual" -> R.string.chat_context_manual
            "fallback" -> R.string.chat_context_fallback
            else -> if (usage.estimatedWindow) R.string.chat_context_fallback else return
        }
    Text(
        stringResource(label),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
