package com.hilex.feature.conversation.presentation

import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.feature.conversation.R
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun SaveReplyAction(
    messageId: String,
    save: (String) -> Unit,
) {
    var confirming by rememberSaveable(messageId) { mutableStateOf(false) }
    IconButton(
        onClick = { confirming = true },
        modifier = Modifier.size(48.dp).testTag("chat-save-note-$messageId"),
    ) {
        Icon(painterResource(SharedR.drawable.ic_files_document), stringResource(R.string.knowledge_save_reply))
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.knowledge_confirm_save_reply)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        save(messageId)
                    },
                    modifier = Modifier.testTag("chat-save-note-confirm"),
                ) { Text(stringResource(SharedR.string.common_save)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }, modifier = Modifier.testTag("chat-save-note-cancel")) {
                    Text(stringResource(SharedR.string.common_cancel))
                }
            },
        )
    }
}
