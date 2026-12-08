package com.hilex.app.knowledge

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.R
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun KnowledgeImportAction(
    service: KnowledgeService,
    section: String,
    onNewNote: () -> Unit,
    onKnowledge: () -> Unit,
    onSelectSources: () -> Unit,
) {
    val restore = knowledgeRestoreAction(service)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                service.capture(
                    Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "Document picker",
                )
            }
        }
    var details by androidx.compose.runtime.saveable
        .rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        KnowledgePrimaryAction(section, onNewNote, onKnowledge) { picker.launch(arrayOf("*/*")) }
        androidx.compose.foundation.layout
            .Spacer(Modifier.weight(1f))
        KnowledgeLibraryMenu(section, onSelectSources, { details = true }, restore)
    }
    if (details) {
        KnowledgeAccessDialog(service) { details = false }
    }
}

@Composable
@Suppress("FunctionName")
private fun KnowledgePrimaryAction(
    section: String,
    onNewNote: () -> Unit,
    onKnowledge: () -> Unit,
    onImport: () -> Unit,
) {
    val primary =
        when (section) {
            "KNOWLEDGE" -> onKnowledge
            "SOURCE" -> onImport
            else -> onNewNote
        }
    Button(
        primary,
        modifier =
            Modifier.testTag(
                when (section) {
                    "KNOWLEDGE" -> "knowledge-new-knowledge"
                    "SOURCE" -> "knowledge-import"
                    else -> "knowledge-new-note"
                },
            ),
        shape = KnowledgeActionShape,
    ) {
        Icon(
            androidx.compose.ui.res
                .painterResource(SharedR.drawable.ic_composer_add),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        androidx.compose.foundation.layout
            .Spacer(Modifier.size(8.dp))
        Text(
            stringResource(
                when (section) {
                    "KNOWLEDGE" -> R.string.knowledge_direct_create
                    "SOURCE" -> R.string.knowledge_import_files
                    else -> R.string.knowledge_new_note_action
                },
            ),
        )
    }
}

@Composable
@Suppress("FunctionName")
private fun KnowledgeLibraryMenu(
    section: String,
    onSelectSources: () -> Unit,
    onDetails: () -> Unit,
    onRestore: (Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        IconButton({ menu = true }, Modifier.testTag("knowledge-library-more")) {
            Icon(
                androidx.compose.ui.res
                    .painterResource(SharedR.drawable.ic_more_vertical),
                stringResource(R.string.knowledge_more),
            )
        }
        DropdownMenu(menu, { menu = false }) {
            if (section == "SOURCE") {
                KnowledgeMenuAction(R.string.knowledge_select_sources, "knowledge-select-mode") {
                    menu = false
                    onSelectSources()
                }
            }
            KnowledgeMenuAction(R.string.knowledge_library_settings, "knowledge-library-settings") {
                menu = false
                onDetails()
            }
            KnowledgeMenuAction(R.string.knowledge_restore_library, "knowledge-restore-library") {
                menu = false
                onRestore(false)
            }
            KnowledgeMenuAction(R.string.knowledge_restore_select, "knowledge-restore-other") {
                menu = false
                onRestore(true)
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun KnowledgeAccessDialog(
    service: KnowledgeService,
    onDismiss: () -> Unit,
) {
    val enabled by service.agentAccess.enabled.collectAsStateWithLifecycle()
    val semanticEnabled by service.semantic.enabled.collectAsStateWithLifecycle()
    val semanticStatus by service.semantic.status.collectAsStateWithLifecycle()
    val progress by service.semantic.progress.collectAsStateWithLifecycle()
    var showSemantic by remember { mutableStateOf(false) }
    if (showSemantic) {
        KnowledgeSemanticDialog(service) { showSemantic = false }
        return
    }
    val accessTitle = stringResource(R.string.knowledge_agent_access_title)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.knowledge_library_settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.knowledge_privacy), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(accessTitle, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    androidx.compose.material3.Switch(
                        checked = enabled,
                        onCheckedChange = service.agentAccess::setEnabled,
                        modifier = Modifier.semantics { contentDescription = accessTitle },
                    )
                }
                Text(
                    stringResource(R.string.knowledge_agent_access),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = { showSemantic = true }) { Text(stringResource(R.string.semantic_title)) }
                Text(
                    stringResource(
                        when (semanticStatus) {
                            "INDEXING" -> R.string.semantic_indexing
                            "READY" -> R.string.semantic_ready
                            "PARTIAL" -> R.string.semantic_partial
                            "ERROR", "LEXICAL_FALLBACK" -> R.string.semantic_error
                            else -> R.string.semantic_off
                        },
                    ),
                )
                if (semanticStatus ==
                    "INDEXING"
                ) {
                    Text(stringResource(R.string.semantic_progress, progress.first, progress.second))
                }
                if (semanticEnabled && semanticStatus in setOf("ERROR", "LEXICAL_FALLBACK", "PARTIAL")) {
                    TextButton(onClick = service.semantic::rebuild) { Text(stringResource(SharedR.string.chat_retry)) }
                }
                if (semanticEnabled) {
                    TextButton(
                        onClick = service.semantic::stop,
                    ) { Text(stringResource(R.string.semantic_stop)) }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.knowledge_close)) } },
    )
}

@Composable
@Suppress("FunctionName")
internal fun KnowledgeDeleteSources(
    service: KnowledgeService,
    sources: List<CollectedSource>,
) {
    var pending by remember { mutableStateOf<List<CollectedSource>?>(null) }
    KnowledgeConfirmedAction(
        label = stringResource(R.string.knowledge_delete_sources),
        disclosure = stringResource(R.string.knowledge_delete_sources_warning),
        enabled = sources.isNotEmpty(),
        capture = { pending = sources.toList() },
    ) { pending.orEmpty().forEach { service.remove(it.id, it) } }
}

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught") // Surface deletion failures; never turn them into success.
private fun KnowledgeConfirmedAction(
    label: String,
    disclosure: String,
    enabled: Boolean,
    capture: () -> Unit = {},
    action: suspend () -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    TextButton(onClick = {
        capture()
        confirm = true
    }, enabled = enabled && !busy) { Text(label) }
    if (failed) Text(stringResource(R.string.knowledge_management_failed))
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(label) },
            text = { Text(disclosure) },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    busy = true
                    scope.launch {
                        try {
                            action()
                            failed = false
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(label) }
            },
        )
    }
}

@Composable
// SAF write failures remain visible; cancellation is not success.
@Suppress("FunctionName", "TooGenericExceptionCaught")
internal fun KnowledgeNoteManagement(
    note: KnowledgeNote,
    service: KnowledgeNoteService,
    dirty: Boolean,
) {
    var expected by remember { mutableStateOf(note) }
    KnowledgeConfirmedAction(
        stringResource(R.string.knowledge_delete_note),
        stringResource(R.string.knowledge_delete_note_warning),
        !dirty && note.generationState != "RUNNING",
        { expected = note },
    ) { service.management.remove(expected) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var export by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    val documentContract = remember { ActivityResultContracts.CreateDocument("text/markdown") }
    val destination =
        rememberLauncherForActivityResult(documentContract) { uri ->
            val frozen = export
            export = null
            if (uri != null && frozen == null) failed = true
            if (uri != null && frozen != null) {
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val output = requireNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                            output.bufferedWriter().use { it.write(frozen) }
                        }
                        failed = false
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        failed = true
                    }
                }
            }
        }
    TextButton(onClick = {
        scope.launch {
            try {
                export = service.management.export(note)
                destination.launch("helix-note.md")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            }
        }
    }, enabled = !dirty && note.generationState != "RUNNING") { Text(stringResource(R.string.knowledge_export_note)) }
    if (dirty) Text(stringResource(R.string.knowledge_save_before_manage))
    if (failed) Text(stringResource(R.string.knowledge_management_failed))
}

@Composable
@Suppress("FunctionName")
internal fun KnowledgeReferenceManagement(
    note: KnowledgeNote,
    service: KnowledgeNoteService,
    sources: List<com.hilex.core.storage.knowledge.KnowledgeNoteSource>,
    dirty: Boolean,
) {
    val changes by service.management.sourceChanges.collectAsStateWithLifecycle(emptyList())
    var changed by remember(note.id) { mutableStateOf(false) }
    var expected by remember { mutableStateOf(note) }
    var frozen by remember { mutableStateOf(sources) }
    androidx.compose.runtime.LaunchedEffect(sources, changes) { changed = service.management.changed(sources) }
    if (changed) {
        Text(stringResource(R.string.knowledge_references_changed))
        KnowledgeConfirmedAction(
            stringResource(R.string.knowledge_refresh_references),
            stringResource(R.string.knowledge_refresh_references_warning),
            !dirty && note.generationState != "RUNNING",
            {
                expected = note
                frozen = sources.toList()
            },
        ) { service.management.refresh(expected, frozen) }
    }
}

@Composable
@Suppress("FunctionName")
private fun KnowledgeMenuAction(
    label: Int,
    tag: String,
    action: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        onClick = action,
        modifier = Modifier.testTag(tag),
    )
}
