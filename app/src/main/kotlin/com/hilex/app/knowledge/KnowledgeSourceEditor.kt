package com.hilex.app.knowledge

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import com.hilex.app.R
import com.hilex.app.ui.NavigationLeaveGuard
import com.hilex.core.storage.knowledge.CollectedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught", "LongMethod")
internal fun KnowledgeSourceEditor(
    id: String,
    source: CollectedSource?,
    service: KnowledgeService,
    onDismiss: () -> Unit,
) {
    val availableSource = source?.takeUnless { it.state == "DELETING" }
    val draft = rememberSourceDraft(id, availableSource)
    var failed by rememberSaveable(id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val navigation = remember { SourceEditorNavigation() }
    val expected = draft.expectedSource(availableSource)
    val canSave = expected != null && !saving && draft.title.text.isNotBlank()
    val scope = rememberCoroutineScope()

    fun close() {
        onDismiss()
        navigation.completeLeave()
    }

    fun requestLeave(complete: ((Boolean) -> Unit)? = null) {
        navigation.requestLeave(saving, draft.canLeave(source), complete, ::close)
    }

    NavigationLeaveGuard { complete -> requestLeave(complete) }
    BackHandler { requestLeave() }

    fun save() {
        if (!canSave || saving) return
        navigation.confirming = false
        saving = true
        scope.launch {
            try {
                service.saveSourceContent(expected, draft.title.text, draft.body.text)
                close()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
                navigation.cancelLeave()
            } finally {
                saving = false
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        KnowledgeHeader(
            stringResource(R.string.knowledge_writing_title, stringResource(R.string.knowledge_sources_tab)),
            "knowledge-back",
            { requestLeave() },
            onSave = ::save,
            saveEnabled = canSave,
        )
        if (failed && availableSource != null) Text(stringResource(R.string.knowledge_note_save_failed))
        if (draft.expectedHash != null) {
            KnowledgeWritingCanvas(
                draft.title,
                { draft.title = it },
                draft.body,
                { draft.body = it },
                enabled = !saving,
                modifier = Modifier.weight(1f),
            )
        }
    }
    if (navigation.confirming) KnowledgeLeaveDialog(canSave, ::save, ::close, navigation::cancelLeave)
}

private class SourceDraft(
    hashState: MutableState<String?>,
    titleState: MutableState<TextFieldValue>,
    bodyState: MutableState<TextFieldValue>,
) {
    var expectedHash by hashState
        private set
    var title by titleState
    var body by bodyState

    fun initialize(source: CollectedSource?) {
        if (expectedHash != null || source == null) return
        title = TextFieldValue(source.title)
        body = TextFieldValue(source.readableText)
        expectedHash = source.documentHash
    }

    fun expectedSource(source: CollectedSource?) = expectedHash?.let { source?.copy(documentHash = it) }

    fun canLeave(source: CollectedSource?) =
        expectedHash == null || (source != null && title.text == source.title && body.text == source.readableText)
}

@Composable
private fun rememberSourceDraft(
    id: String,
    source: CollectedSource?,
): SourceDraft {
    val hash = rememberSaveable(id) { mutableStateOf<String?>(null) }
    val title = rememberSaveable(id, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val body = rememberSaveable(id, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val draft = remember(id) { SourceDraft(hash, title, body) }
    LaunchedEffect(id, source) { draft.initialize(source) }
    return draft
}

private class SourceEditorNavigation {
    var confirming by mutableStateOf(false)
    private var departure: ((Boolean) -> Unit)? = null

    fun requestLeave(
        saving: Boolean,
        canLeave: Boolean,
        complete: ((Boolean) -> Unit)?,
        close: () -> Unit,
    ) {
        if (saving) {
            complete?.invoke(false)
            return
        }
        departure = complete
        if (canLeave) close() else confirming = true
    }

    fun completeLeave() = departure?.invoke(true)

    fun cancelLeave() {
        confirming = false
        departure?.invoke(false)
        departure = null
    }
}
