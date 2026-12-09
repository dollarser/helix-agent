package com.hilex.app.knowledge

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.core.model.input.KnowledgeReference
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.ui.shared.SharedSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
@Suppress("FunctionName", "LongParameterList", "TooGenericExceptionCaught")
internal fun KnowledgeDistillOptions(
    source: CollectedSource,
    revision: String,
    service: KnowledgeService,
    startAgent: suspend (KnowledgeReference) -> Boolean,
    dismiss: () -> Unit,
    saved: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val available = source.availableForDistillation(revision)
    val tooLong = source.readableText.length > MAX_KNOWLEDGE_TEXT

    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                action()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    SharedSheet(source.title, "knowledge-distill-options", { if (!busy) dismiss() }) {
        Text(stringResource(R.string.knowledge_distill_scope))
        TextButton({
            runAction {
                val reference = service.references.select("SOURCE", source.id)
                check(reference.sourceHash == knowledgeSourceRevision(source))
                if (startAgent(reference)) dismiss() else failed = true
            }
        }, Modifier.testTag("knowledge-distill-agent"), enabled = available && !busy) {
            Text(stringResource(R.string.knowledge_distill_agent))
        }
        TextButton({
            runAction {
                val id =
                    service.noteService.createFromSources(
                        listOf(source),
                        source.title.take(160),
                        source.readableText,
                    )
                saved(id)
            }
        }, Modifier.testTag("knowledge-distill-direct"), enabled = available && !busy && !tooLong) {
            Text(stringResource(R.string.knowledge_distill_direct))
        }
        if (tooLong) Text(stringResource(R.string.knowledge_editor_limit, MAX_KNOWLEDGE_TEXT))
        if (!available) Text(stringResource(com.hilex.feature.conversation.R.string.knowledge_reference_changed))
        if (failed) Text(stringResource(R.string.knowledge_management_failed))
    }
}

private fun CollectedSource.availableForDistillation(revision: String): Boolean =
    documentHash == revision && state != "DELETING" && readableText.isNotBlank()
