package com.hilex.app.knowledge

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.R
import com.hilex.core.storage.knowledge.KnowledgeNote
import com.hilex.core.storage.knowledge.KnowledgeNoteSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod", "LongParameterList", "TooGenericExceptionCaught")
internal fun KnowledgeNoteEditor(
    note: KnowledgeNote,
    service: KnowledgeNoteService,
    modifier: Modifier,
    isNew: Boolean = false,
    onKnowledgeCreated: ((String) -> Unit)? = null,
    onReference: (suspend (List<com.hilex.core.model.input.KnowledgeReference>) -> Boolean)? = null,
    referenceService: KnowledgeReferenceService? = null,
    onOpenSource: ((String) -> Unit)? = null,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var titleValue by rememberSaveable(note.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(note.title))
    }
    var bodyValue by rememberSaveable(note.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(note.body))
    }
    val title = titleValue.text
    val body = bodyValue.text
    val untitled =
        stringResource(
            if (note.kind == "KNOWLEDGE") R.string.knowledge_untitled_knowledge else R.string.knowledge_untitled_note,
        )
    var baseHash by rememberSaveable(note.id) { mutableStateOf(note.documentHash) }
    var editing by rememberSaveable(note.id) { mutableStateOf(note.body.isBlank()) }
    var management by rememberSaveable(note.id) { mutableStateOf(false) }
    var sources by remember(note.id) { mutableStateOf(emptyList<KnowledgeNoteSource>()) }
    var failed by remember(note.id) { mutableStateOf(false) }
    var rejectedLimit by remember(note.id) { mutableIntStateOf(0) }
    var sourcesFailed by remember(note.id) { mutableStateOf(false) }
    var knowledgeDraft by remember(note.id) { mutableStateOf(false) }
    var leave by remember(note.id) { mutableStateOf(false) }
    var departure by remember(note.id) { mutableStateOf<((Boolean) -> Unit)?>(null) }
    var saving by remember(note.id) { mutableStateOf(false) }
    var tools by rememberSaveable(note.id) { mutableStateOf(false) }
    var showSources by rememberSaveable(note.id) { mutableStateOf(false) }
    val busy = note.generationState == "RUNNING" || saving
    LaunchedEffect(note.id, note.documentHash) {
        try {
            sources = service.sources(note.id)
            sourcesFailed = false
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            sourcesFailed = true
        }
    }
    val dirty = title != note.title || body != note.body

    com.hilex.app.ui.NavigationLeaveGuard { complete ->
        if (saving) {
            complete(false)
        } else if (dirty) {
            departure = complete
            leave = true
        } else {
            complete(true)
        }
    }

    fun cancelLeave() {
        leave = false
        departure?.invoke(false)
        departure = null
    }

    fun completeLeave() {
        val complete = departure
        departure = null
        if (complete != null) {
            complete(true)
        } else if (isNew) {
            onBack()
        } else {
            editing = false
        }
    }

    fun goBack() {
        if (saving) return
        if (dirty) {
            leave = true
        } else if (editing && !isNew) {
            editing = false
        } else {
            onBack()
        }
    }

    fun save(
        reviewed: Boolean,
        exit: Boolean = false,
    ) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                if (isNew) {
                    service.saveNew(
                        note,
                        title.ifBlank { untitled },
                        body,
                        reviewed,
                    )
                } else {
                    service.save(note.copy(documentHash = baseHash), title.ifBlank { untitled }, body, reviewed)
                }
                val saved = requireNotNull(service.get(note.id))
                baseHash = saved.documentHash
                if (title.isBlank()) titleValue = TextFieldValue(saved.title)
                failed = false
                editing = false
                if (exit) completeLeave()
            } catch (
                cancel: CancellationException,
            ) {
                throw cancel
            } catch (
                _: IllegalArgumentException,
            ) {
                failed = true
            } catch (
                _: IllegalStateException,
            ) {
                failed = true
            } catch (_: Exception) {
                failed = true
            } finally {
                saving = false
                if (failed && exit) cancelLeave()
            }
        }
    }
    if (knowledgeDraft) {
        KnowledgeDraftDialog(
            note,
            service,
            onDismiss = { knowledgeDraft = false },
            onSaved = { id ->
                knowledgeDraft = false
                if (onKnowledgeCreated !=
                    null
                ) {
                    onKnowledgeCreated(id)
                } else {
                    onBack()
                }
            },
        )
    }
    BackHandler { goBack() }
    if (leave) {
        AlertDialog(
            onDismissRequest = { if (!saving) cancelLeave() },
            title = { Text(stringResource(R.string.knowledge_unsaved)) },
            confirmButton = {
                TextButton(onClick = {
                    leave = false
                    save(false, true)
                }, enabled = !busy && (title.isNotBlank() || body.isNotBlank())) {
                    Text(stringResource(R.string.knowledge_save_draft_back))
                }
            },
            dismissButton = {
                androidx.compose.foundation.layout.FlowRow {
                    TextButton(onClick = {
                        leave = false
                        titleValue = TextFieldValue(note.title)
                        bodyValue = TextFieldValue(note.body)
                        completeLeave()
                    }) {
                        Text(stringResource(SharedR.string.common_discard_edit))
                    }
                    TextButton(
                        onClick = { cancelLeave() },
                    ) { Text(stringResource(R.string.knowledge_keep_editing)) }
                }
            },
        )
    }

    fun reference() {
        scope.launch {
            try {
                val selected =
                    requireNotNull(referenceService).select(
                        note.kind,
                        note.id,
                    )
                if (onReference?.invoke(listOf(selected)) != true) failed = true
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    if (management) {
        com.hilex.ui.shared.SharedSheet(stringResource(R.string.knowledge_more), "knowledge-note-more", {
            management = false
        }) {
            KnowledgeNoteManagement(note, service, dirty)
            KnowledgeReferenceManagement(note, service, sources, dirty)
            if (note.kind == "KNOWLEDGE") {
                TextButton(onClick = {
                    save(note.state != "REVIEWED")
                    management = false
                }, enabled = !busy && !dirty) {
                    Text(stringResource(R.string.knowledge_review_toggle))
                }
            }
            if (note.generatedDraft.isNotBlank()) {
                TextButton(onClick = {
                    management = false
                    tools = true
                }) {
                    Text(stringResource(R.string.knowledge_model_tools))
                }
            }
        }
    }
    if (tools) {
        com.hilex.ui.shared.SharedSheet(
            stringResource(
                R.string.knowledge_model_tools,
            ),
            "knowledge-saved-suggestion",
            {
                tools = false
            },
        ) {
            Text(stringResource(R.string.knowledge_generated_unreviewed))
            SelectionContainer {
                com.hilex.ui.shared
                    .MarkdownText(note.generatedDraft)
            }
            TextButton(onClick = {
                bodyValue = TextFieldValue(note.generatedDraft)
                editing = true
                tools = false
            }, enabled = note.generatedDraft.isNotBlank(), modifier = Modifier.testTag("knowledge-load-draft")) {
                Text(stringResource(R.string.knowledge_load_draft))
            }
        }
    }
    if (showSources) {
        com.hilex.ui.shared.SharedSheet(
            stringResource(
                R.string.knowledge_source_details,
            ),
            "knowledge-note-sources",
            {
                showSources = false
            },
        ) {
            val origins =
                com.hilex.core.storage.repository.KnowledgeOrigins
                    .decode(note.originReferencesJson)
            if (note.originMessageId.isNotBlank()) Text(stringResource(R.string.knowledge_reply_provenance))
            if (origins.isNotEmpty()) KnowledgeOriginChips(origins, onOpenSource)
            sources.forEach { source ->
                Text(source.title, style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
                if (onOpenSource != null) {
                    TextButton(
                        { onOpenSource(source.sourceId) },
                    ) { Text(stringResource(R.string.knowledge_distill_open_source)) }
                }
                SelectionContainer { Text(source.excerpt) }
                Text(source.url, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            }
        }
    }
    Column(modifier.imePadding()) {
        KnowledgeHeader(
            if (editing) {
                stringResource(R.string.knowledge_writing_title, stringResource(referenceKindLabel(note.kind)))
            } else {
                stringResource(referenceKindLabel(note.kind))
            },
            "knowledge-note-back",
            ::goBack,
            onMore = if (!editing) ({ management = true }) else null,
            onSave = if (editing) ({ save(false) }) else null,
            saveEnabled = !busy && (title.isNotBlank() || body.isNotBlank()),
        )
        if (failed) Text(stringResource(R.string.knowledge_note_save_failed))
        if (rejectedLimit > 0) {
            Text(
                stringResource(R.string.knowledge_editor_limit, rejectedLimit),
                color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("knowledge-editor-limit"),
            )
        }
        if (sourcesFailed) Text(stringResource(R.string.knowledge_reference_failed))
        if (editing) {
            KnowledgeWritingCanvas(
                titleValue,
                {
                    if (it.text.length <= 160) {
                        titleValue = it
                        rejectedLimit = 0
                    } else {
                        rejectedLimit = 160
                    }
                },
                bodyValue,
                {
                    if (it.text.length <= MAX_KNOWLEDGE_TEXT) {
                        bodyValue = it
                        rejectedLimit = 0
                    } else {
                        rejectedLimit = MAX_KNOWLEDGE_TEXT
                    }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            )
        } else {
            LazyColumn(
                Modifier.weight(1f).padding(horizontal = 8.dp).testTag("knowledge-note-editor"),
                contentPadding =
                    androidx.compose.foundation.layout
                        .PaddingValues(top = 24.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item { Text(title, style = androidx.compose.material3.MaterialTheme.typography.headlineMedium) }
                item {
                    androidx.compose.foundation.layout.Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Text(
                            knowledgeDate(note.updatedAt),
                            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        )
                        Text(
                            stringResource(
                                if (note.kind == "NOTE") {
                                    R.string.knowledge_note_saved
                                } else {
                                    if (note.state ==
                                        "REVIEWED"
                                    ) {
                                        R.string.knowledge_note_reviewed
                                    } else {
                                        R.string.knowledge_note_unreviewed
                                    }
                                },
                            ),
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                item {
                    SelectionContainer {
                        com.hilex.ui.shared.MarkdownText(
                            body.ifBlank { stringResource(R.string.knowledge_note_blank) },
                            Modifier.fillMaxWidth().testTag("knowledge-note-preview"),
                        )
                    }
                }
                if (sources.isNotEmpty() || note.originReferencesJson != "[]" || note.originMessageId.isNotBlank()) {
                    item {
                        TextButton(
                            onClick = { showSources = true },
                            modifier = Modifier.testTag("knowledge-note-sources"),
                        ) {
                            Text(stringResource(R.string.knowledge_source_details))
                        }
                    }
                }
                if (note.generatedDraft.isNotBlank()) {
                    item {
                        TextButton(onClick = { tools = true }) {
                            Text(stringResource(R.string.knowledge_model_tools))
                        }
                    }
                }
            }
        }
        if (!editing) {
            androidx.compose.material3.HorizontalDivider(
                color = androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant,
            )
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onReference != null && referenceService != null) {
                    Button(
                        ::reference,
                        shape = KnowledgeActionShape,
                        enabled = !busy && note.body.isNotBlank(),
                        modifier = Modifier.testTag("knowledge-note-reference"),
                    ) {
                        Text(stringResource(R.string.knowledge_ask_content))
                    }
                }
                androidx.compose.material3.FilledTonalButton(
                    onClick = { editing = true },
                    shape = KnowledgeActionShape,
                    modifier = Modifier.testTag("knowledge-note-toggle-mode"),
                ) {
                    Text(stringResource(R.string.knowledge_edit_mode))
                }
                if (note.kind == "NOTE") {
                    TextButton(
                        onClick = { knowledgeDraft = true },
                        enabled = !busy && body.isNotBlank(),
                        modifier = Modifier.testTag("knowledge-create-knowledge"),
                    ) {
                        Text(stringResource(R.string.knowledge_make_knowledge))
                    }
                }
            }
        }
    }
}
