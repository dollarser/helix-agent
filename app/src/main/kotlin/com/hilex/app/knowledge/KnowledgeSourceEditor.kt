package com.hilex.app.knowledge

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.ui.shared.SharedSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught")
internal fun KnowledgeSourceEditor(
    id: String,
    source: CollectedSource?,
    service: KnowledgeService,
    onDismiss: () -> Unit,
) {
    val expectedHash = rememberSaveable(id) { source?.documentHash.orEmpty() }
    var title by rememberSaveable(id) { mutableStateOf(source?.title.orEmpty()) }
    var body by rememberSaveable(id) { mutableStateOf(source?.readableText.orEmpty()) }
    var failed by rememberSaveable(id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    SharedSheet(
        stringResource(R.string.knowledge_edit_source),
        "knowledge-source-editor",
        { if (!saving) onDismiss() },
        avoidIme = true,
        footer = {
            TextButton(onClick = {
                saving = true
                scope.launch {
                    try {
                        val expected = requireNotNull(source).copy(documentHash = expectedHash)
                        service.saveSourceContent(expected, title, body)
                        onDismiss()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        saving = false
                    }
                }
            }, enabled = !saving && title.isNotBlank(), modifier = Modifier.testTag("knowledge-source-editor-save")) {
                Text(stringResource(SharedR.string.common_save))
            }
        },
    ) {
        OutlinedTextField(
            title,
            { title = knowledgeTextPrefix(it, 160) },
            Modifier.fillMaxWidth().testTag("knowledge-source-editor-title"),
            label = { Text(stringResource(R.string.knowledge_editor_title_hint)) },
            singleLine = true,
            enabled = !saving,
        )
        OutlinedTextField(
            body,
            { body = knowledgeTextPrefix(it, MAX_KNOWLEDGE_TEXT) },
            Modifier.fillMaxWidth().testTag("knowledge-source-editor-body"),
            label = { Text(stringResource(R.string.knowledge_markdown_body)) },
            enabled = !saving,
            minLines = 3,
            maxLines = 12,
        )
        if (failed) Text(stringResource(R.string.knowledge_note_save_failed))
    }
}
