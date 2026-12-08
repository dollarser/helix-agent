package com.hilex.app.provider.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.provider.ConnectionTestMapping
import com.hilex.app.provider.ProviderModelSelection
import com.hilex.app.provider.ProviderRowUi
import com.hilex.provider.api.CapabilitySource
import com.hilex.feature.conversation.R as ConversationR

@Composable
@Suppress("FunctionName")
internal fun ModelVerificationSummary(
    row: ProviderRowUi,
    model: String,
) {
    val generation = row.modelGenerations[model]
    Text(
        stringResource(
            when {
                generation == null -> R.string.provider_model_generation_unknown
                generation.failure != null -> R.string.provider_model_generation_failed
                else -> R.string.provider_model_generation_passed
            },
        ),
        style = MaterialTheme.typography.bodySmall,
        color =
            if (generation?.failure != null) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
    )
    val failure = generation?.failure ?: row.modelVerifications[model]?.failure
    val caps = row.capabilitiesForModel(model)
    when {
        failure != null -> {
            Text(
                stringResource(ConnectionTestMapping.codeLabel(failure)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        caps == null || caps.source == CapabilitySource.CONNECTION_ONLY -> {
            Text(
                stringResource(R.string.provider_capabilities_unverified),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        else -> {
            Text(
                stringResource(
                    R.string.provider_models_capabilities,
                    if (caps.toolCalls) "✓" else "—",
                    if (caps.vision) "✓" else "—",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    val window = row.modelMetadata[model]?.contextWindow ?: caps?.maxContextTokens
    Text(
        if (window == null) {
            stringResource(R.string.context_server_window_unreported)
        } else {
            stringResource(R.string.context_server_window, window.toString())
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
@Suppress("FunctionName", "LongParameterList", "LongMethod", "CyclomaticComplexMethod") // Declarative model states.
internal fun ProviderModelChoiceRow(
    row: ProviderRowUi?,
    model: String,
    selection: ProviderModelSelection,
    busy: Boolean,
    expanded: Boolean,
    onToggle: (Boolean) -> Unit,
    onExpand: () -> Unit,
    onContext: () -> Unit,
    onTest: () -> Unit,
    onProbe: () -> Unit,
    onMove: () -> Unit,
    connectionReady: Boolean = true,
    onDeclareVision: ((Boolean) -> Unit)? = null,
) {
    val label = selection.displayNames[model] ?: row?.modelLabel(model) ?: model
    val purposes = row?.purposesFor(model).orEmpty()
    val canChoose = row?.conversationProhibited(model) != true
    Surface(
        shape = MaterialTheme.shapes.large,
        color =
            if (model in selection.models) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surface
            },
    ) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp)
                            .testTag("provider-model-choice-$model")
                            .toggleable(
                                model in selection.models,
                                enabled = !busy && (canChoose || model in selection.models),
                                role = Role.Checkbox,
                                onValueChange = onToggle,
                            ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        model in selection.models,
                        null,
                        enabled = !busy && (canChoose || model in selection.models),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.titleSmall)
                        if (!canChoose) {
                            Text(stringResource(purposeLabel(purposes)), style = MaterialTheme.typography.labelSmall)
                        }
                        if (row?.usesServerModelIds != false && label != model) {
                            Text(model, style = MaterialTheme.typography.labelSmall)
                        }
                        if (row?.backendModels != null && model !in row.backendModels) {
                            Text(
                                stringResource(R.string.provider_models_not_listed),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
                IconButton(onClick = onExpand, modifier = Modifier.testTag("provider-model-details-$model")) {
                    Icon(
                        painterResource(R.drawable.ic_drawer_chevron),
                        stringResource(
                            if (expanded) R.string.provider_model_collapse else R.string.provider_models_details,
                        ),
                        Modifier.rotate(if (expanded) 270f else 90f),
                    )
                }
            }
            if (expanded) {
                ProviderModelDetails(
                    row,
                    model,
                    selection,
                    busy,
                    connectionReady,
                    canChoose,
                    onTest,
                    onProbe,
                    onContext,
                    onMove,
                    onDeclareVision,
                )
            }
        }
    }
}

private fun purposeLabel(purposes: Set<com.hilex.provider.api.ModelPurpose>): Int =
    when {
        purposes.isEmpty() -> R.string.provider_model_purpose_unknown
        com.hilex.provider.api.ModelPurpose.CHAT in purposes -> R.string.provider_model_purpose_chat
        else -> R.string.provider_model_purpose_other
    }

@Composable
@Suppress("FunctionName", "LongParameterList")
private fun ProviderModelDetails(
    row: ProviderRowUi?,
    model: String,
    selection: ProviderModelSelection,
    busy: Boolean,
    connectionReady: Boolean,
    canChoose: Boolean,
    onTest: () -> Unit,
    onProbe: () -> Unit,
    onContext: () -> Unit,
    onMove: () -> Unit,
    onDeclareVision: ((Boolean) -> Unit)?,
) {
    if (connectionReady && row != null) {
        ModelVerificationSummary(row, model)
    } else {
        Text(
            stringResource(R.string.provider_models_save_connection_first),
            Modifier.testTag("provider-model-connection-unsaved"),
        )
    }
    ProviderModelVerificationActions(row, model, busy, connectionReady, canChoose, onTest, onProbe, onContext)
    ProviderVisionDeclaration(row, model, !busy && connectionReady, onDeclareVision)
    if (model in selection.models) {
        TextButton(onClick = onMove, enabled = !busy) {
            Text(stringResource(R.string.provider_models_move_first))
        }
    }
}

@Composable
@Suppress("FunctionName", "LongParameterList")
internal fun ProviderModelVerificationActions(
    row: ProviderRowUi?,
    model: String,
    busy: Boolean,
    connectionReady: Boolean,
    canChoose: Boolean,
    onTest: () -> Unit,
    onProbe: () -> Unit,
    onContext: () -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(
            onClick = onTest,
            enabled = !busy && connectionReady && row != null && canChoose,
            modifier = Modifier.testTag("provider-model-test-$model"),
        ) { Text(stringResource(R.string.provider_model_generation_test)) }
        TextButton(
            onClick = onProbe,
            enabled =
                !busy && connectionReady && row != null && canChoose &&
                    (!row.managedExternally || row.chatSelectable),
            modifier = Modifier.testTag("provider-model-probe-$model"),
        ) {
            Text(stringResource(R.string.provider_capabilities_test))
        }
        TextButton(
            onClick = onContext,
            modifier = Modifier.testTag("provider-model-context-$model"),
            enabled = !busy && connectionReady && row != null,
        ) { Text(stringResource(ConversationR.string.chat_context_title)) }
    }
}

@Composable
@Suppress("FunctionName")
private fun ProviderVisionDeclaration(
    row: ProviderRowUi?,
    model: String,
    enabled: Boolean,
    onDeclareVision: ((Boolean) -> Unit)?,
) {
    val current = row ?: return
    val isBaseModel =
        current.provisioning == com.hilex.core.model.ProviderProvisioningKind.USER_CONFIGURED &&
            current.model == model
    if (isBaseModel && onDeclareVision != null) {
        val visionEnabled = current.capabilitiesForModel(model)?.vision == true
        TextButton(
            onClick = { onDeclareVision(!visionEnabled) },
            enabled = enabled,
            modifier = Modifier.testTag("provider-vision-declare"),
        ) {
            Text(
                stringResource(
                    if (visionEnabled) {
                        R.string.provider_vision_declare_off
                    } else {
                        R.string.provider_vision_declare_on
                    },
                ),
            )
        }
        Text(
            stringResource(R.string.provider_model_immediate_setting),
            Modifier.testTag("provider-model-immediate-setting"),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
