package com.hilex.app.knowledge

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.R
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.core.storage.knowledge.PostMediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun KnowledgeNavigation(
    service: KnowledgeService,
    navigation: androidx.navigation.NavController,
    departure: com.hilex.app.ui.NavigationDeparture,
) {
    val observedRequest by service.openRequests.collectAsStateWithLifecycle()
    val request = observedRequest
    val entry by navigation.currentBackStackEntryFlow.collectAsStateWithLifecycle(initialValue = null)
    if (entry?.destination?.route != com.hilex.app.ShellDestination.Knowledge.route) {
        com.hilex.app.ui.RequestedPageNavigation(
            request,
            com.hilex.app.ShellDestination.Knowledge.route,
            navigation,
            departure,
            onCancelled = { service.openRequests.compareAndSet(request, null) },
        )
    }
}

// Independent UI jobs must each propagate cancellation rather than turn it into a storage error.
@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod", "TooGenericExceptionCaught", "ThrowsCount")
fun KnowledgeScreen(
    service: KnowledgeService,
    onDistillAgent: suspend (com.hilex.core.model.input.KnowledgeReference) -> Boolean = { false },
    onReference: suspend (List<com.hilex.core.model.input.KnowledgeReference>) -> Boolean,
) {
    val all by service.items.collectAsStateWithLifecycle(emptyList())
    val loadedNotes by service.noteService.notes.collectAsStateWithLifecycle(initialValue = null)
    val notes = loadedNotes.orEmpty()
    val request by service.openRequests.collectAsStateWithLifecycle()
    val error by service.captureError.collectAsStateWithLifecycle()
    val deletionError by service.deletionError.collectAsStateWithLifecycle()
    val storageError by service.storageError.collectAsStateWithLifecycle()
    val pendingSaves by service.pendingSaves.collectAsStateWithLifecycle()
    var showPendingSaves by rememberSaveable { mutableStateOf(false) }
    var recoveryFailed by remember { mutableStateOf(false) }
    var recoveryBusy by remember { mutableStateOf(false) }
    val refreshScope = rememberCoroutineScope()
    androidx.lifecycle.compose.LifecycleResumeEffect(service) {
        val refresh = refreshScope.launch { service.refresh() }
        onPauseOrDispose { refresh.cancel() }
    }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<CollectedSource>>(emptyList()) }
    var noteHits by remember { mutableStateOf(notes) }
    var section by rememberSaveable { mutableStateOf("NOTE") }
    var showQuestions by rememberSaveable { mutableStateOf(false) }
    var selectedNote by rememberSaveable { mutableStateOf<String?>(null) }
    var newNoteId by rememberSaveable { mutableStateOf<String?>(null) }
    var newNoteKind by rememberSaveable { mutableStateOf("NOTE") }
    var newNoteCreatedAt by rememberSaveable { mutableStateOf(0L) }
    var selectedSources by remember { mutableStateOf(emptySet<String>()) }
    var selectingSources by rememberSaveable { mutableStateOf(false) }
    var candidateIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var candidateHashes by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var failed by remember { mutableStateOf(false) }
    var searchFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (showPendingSaves) {
        KnowledgePendingSaves(pendingSaves, recoveryFailed, recoveryBusy, { entry ->
            scope.launch {
                recoveryBusy = true
                try {
                    when (entry) {
                        is KnowledgeStore.PendingSave.Recoverable -> {
                            selectedNote = service.recoverSave(entry.token)
                            showPendingSaves = false
                        }

                        is KnowledgeStore.PendingSave.Conflict -> {
                            if (entry.missing) service.acknowledgeMissingSave(entry.token) else service.refresh()
                        }
                    }
                    recoveryFailed = false
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    recoveryFailed = true
                } finally {
                    recoveryBusy = false
                }
            }
        }, { showPendingSaves = false })
    }

    fun createNote(
        ids: List<String>,
        requestedKind: String = "NOTE",
    ) {
        if (ids.isEmpty()) {
            newNoteId =
                java.util.UUID
                    .randomUUID()
                    .toString()
            newNoteKind = requestedKind
            newNoteCreatedAt = System.currentTimeMillis()
            selectedNote = newNoteId
            selected = null
            return
        }
        candidateIds = ids
        candidateHashes =
            ids.map { id ->
                val source = all.first { it.id == id }
                knowledgeHash(source.readableText)
            }
    }
    if (candidateIds.isNotEmpty()) {
        KnowledgeSourceDraftDialog(
            candidateIds,
            candidateHashes,
            candidateIds.mapNotNull { id -> all.firstOrNull { it.id == id } },
            service.noteService,
            onDismiss = { candidateIds = emptyList() },
            onSaved = { id ->
                candidateIds = emptyList()
                selectedSources = emptySet()
                selectingSources = false
                selected = null
                selectedNote = id
                section = "KNOWLEDGE"
            },
        )
    }
    var editingSourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var openAttempt by remember { mutableStateOf(0) }
    val departure = com.hilex.app.ui.LocalNavigationDeparture.current
    LaunchedEffect(request) {
        val id = request ?: return@LaunchedEffect
        val open = open@{
            if (!service.openRequests.compareAndSet(id, null)) return@open
            selected = id.takeUnless { it == "error" && service.captureError.value }
            editingSourceId = null
            openAttempt++
            selectedNote = null
            showQuestions = false
            section = "SOURCE"
        }
        if (departure == null) {
            open()
        } else {
            departure.request(
                { service.openRequests.value == id },
                cancelled = { service.openRequests.compareAndSet(id, null) },
                navigate = open,
            )
        }
    }
    LaunchedEffect(all) {
        selectedSources =
            selectedSources.intersect(all.filter { it.state != "DELETING" }.map { it.id }.toSet())
    }
    LaunchedEffect(query, all, notes) {
        try {
            if (query.isBlank()) {
                hits = all
                noteHits = notes
            } else {
                kotlinx.coroutines.delay(250)
                val result = service.searchResults(query)
                hits = result.first
                noteHits = result.second
            }
            searchFailed = false
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            searchFailed = true
        }
    }
    val sourceId = editingSourceId ?: selected
    val read =
        sourceId?.let { id ->
            rememberSourceRead(service, id, all.firstOrNull { it.id == id }, openAttempt, editingSourceId != null)
        }
    val item = read?.getOrNull()
    val storedNote = notes.firstOrNull { it.id == selectedNote }
    val isNew = storedNote == null && selectedNote != null && selectedNote == newNoteId
    val note =
        storedNote ?: if (isNew) {
            com.hilex.core.storage.knowledge.KnowledgeNote(
                requireNotNull(newNoteId),
                "",
                "",
                newNoteCreatedAt,
                newNoteCreatedAt,
                kind = newNoteKind,
            )
        } else {
            null
        }
    BackHandler(sourceId != null && note == null) { selected = null }
    BackHandler(sourceId == null && note == null && !showQuestions && (selectingSources || query.isNotBlank())) {
        if (selectingSources) {
            selectingSources = false
            selectedSources = emptySet()
        } else {
            query = ""
        }
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (pendingSaves.isNotEmpty()) {
            TextButton({ showPendingSaves = true }, Modifier.testTag("knowledge-pending-open")) {
                Text(stringResource(R.string.knowledge_pending_title))
            }
        }
        if (storageError) {
            Text(stringResource(R.string.knowledge_storage_unavailable))
            TextButton(
                { refreshScope.launch { service.retryStartup() } },
            ) { Text(stringResource(R.string.knowledge_storage_retry)) }
        }
        if (deletionError) Text(stringResource(R.string.knowledge_management_failed))
        if (error) Text(stringResource(R.string.knowledge_capture_failed))
        if (failed) Text(stringResource(R.string.knowledge_capture_failed))
        if (searchFailed) Text(stringResource(R.string.knowledge_storage_unavailable))
        if (read?.isFailure == true) {
            Text(stringResource(R.string.knowledge_source_read_failed))
            TextButton({ openAttempt++ }, Modifier.testTag("knowledge-source-read-retry")) {
                Text(stringResource(R.string.knowledge_storage_retry))
            }
        }
        val editorId = editingSourceId
        if (editorId != null) {
            when {
                read == null -> androidx.compose.material3.CircularProgressIndicator()
                read.isSuccess && item == null -> Text(stringResource(R.string.knowledge_source_missing))
                item?.state == "DELETING" -> Text(stringResource(R.string.knowledge_deleting))
            }
            KnowledgeSourceEditor(editorId, item, service) { editingSourceId = null }
        } else if (selectedNote != null && loadedNotes == null && !isNew) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.testTag("knowledge-note-loading"))
        } else if (note != null) {
            KnowledgeNoteEditor(
                note,
                service.noteService,
                Modifier.weight(1f),
                isNew = isNew,
                onKnowledgeCreated = { id ->
                    selectedNote = id
                    section = "KNOWLEDGE"
                },
                onReference = onReference,
                referenceService = service.references,
                onOpenSource = { id -> service.openRequests.value = id },
            ) {
                selectedNote = null
                newNoteId = null
                section = note.kind
            }
        } else if (showQuestions) {
            KnowledgeQuestionHistory(service.answerHistory, { showQuestions = false }) { id ->
                selectedNote = id
                showQuestions = false
                section = "NOTE"
            }
        } else if (sourceId != null && item == null) {
            KnowledgeHeader(stringResource(R.string.knowledge_sources_tab), "knowledge-back", { selected = null })
            if (read == null) {
                androidx.compose.material3.CircularProgressIndicator()
            } else if (read.isSuccess) {
                Text(stringResource(R.string.knowledge_source_missing))
            }
        } else if (item == null) {
            KnowledgeLibrary(
                section = section,
                onTab = { section = it },
                onQuestions = { showQuestions = true },
                query = query,
                onQuery = { query = it.take(200) },
                sources = hits,
                notes = noteHits,
                selected = selectedSources,
                onSelect = { id, checked ->
                    selectedSources =
                        if (!checked) {
                            selectedSources - id
                        } else if (selectedSources.size < 8) {
                            selectedSources + id
                        } else {
                            selectedSources
                        }
                },
                onSource = { selected = it },
                onNote = { selectedNote = it },
                selectionMode = selectingSources,
                onQuote = { kind, id ->
                    scope.launch {
                        try {
                            val value = service.references.select(kind, id)
                            if (!onReference(listOf(value))) failed = true
                        } catch (cancel: kotlinx.coroutines.CancellationException) {
                            throw cancel
                        } catch (_: IllegalArgumentException) {
                            failed = true
                        } catch (_: Exception) {
                            failed = true
                        }
                    }
                },
                controls = {
                    KnowledgeImportAction(
                        service,
                        section,
                        { createNote(emptyList()) },
                        onKnowledge = { createNote(emptyList(), "KNOWLEDGE") },
                        onSelectSources = {
                            section = "SOURCE"
                            selectingSources = true
                        },
                    )
                },
                selectionActions = {
                    KnowledgeSelectionActions(
                        selectedSources.size,
                        {
                            selectedSources = emptySet()
                            selectingSources = false
                        },
                        { createNote(selectedSources.toList()) },
                        {
                            scope.launch {
                                val chosen = all.filter { it.id in selectedSources }
                                if (chosen.isNotEmpty()) {
                                    val references =
                                        chosen.map { source ->
                                            service.references.select(
                                                "SOURCE",
                                                source.id,
                                            )
                                        }
                                    if (!onReference(references)) failed = true
                                }
                            }
                        },
                    ) { KnowledgeDeleteSources(service, all.filter { it.id in selectedSources }) }
                },
                modifier = Modifier.weight(1f),
            )
        } else {
            var distillRevision by rememberSaveable(item.id) { mutableStateOf<String?>(null) }
            KnowledgeDetail(item, service, onReference, { selected = null }, { editingSourceId = item.id }) {
                distillRevision = item.documentHash
            }
            distillRevision?.let { revision ->
                KnowledgeDistillOptions(item, revision, service, onDistillAgent, { distillRevision = null }) { id ->
                    distillRevision = null
                    selected = null
                    selectedNote = id
                    section = "KNOWLEDGE"
                }
            }
        }
    }
}

@Composable
@Suppress("TooGenericExceptionCaught")
private fun rememberSourceRead(
    service: KnowledgeService,
    id: String,
    listed: CollectedSource?,
    attempt: Int,
    editing: Boolean,
): Result<CollectedSource?>? {
    val refresh by service.sourceRefresh.collectAsStateWithLifecycle()
    val request = remember(service, id, listed, refresh, attempt) { Any() }
    var completed by remember(service, id, attempt) { mutableStateOf<Pair<Any, Result<CollectedSource?>>?>(null) }
    LaunchedEffect(request) {
        val result =
            try {
                Result.success(service.source(id))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        completed = request to result
    }
    // Keep reader dialogs mounted during refresh. An editor requires the current read to save.
    return completed?.takeIf { !editing || it.first === request }?.second
}

@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod", "TooGenericExceptionCaught")
private fun KnowledgeDetail(
    item: CollectedSource,
    service: KnowledgeService,
    onReference: suspend (List<com.hilex.core.model.input.KnowledgeReference>) -> Boolean,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDistill: () -> Unit,
) {
    if (item.state == "DELETING") {
        Text(stringResource(R.string.knowledge_deleting))
        return
    }
    val scope = rememberCoroutineScope()
    var openFailed by remember { mutableStateOf(false) }

    suspend fun referenceSource() {
        try {
            val reference = service.references.select("SOURCE", item.id)
            if (!onReference(listOf(reference))) openFailed = true
        } catch (
            cancel: kotlinx.coroutines.CancellationException,
        ) {
            throw cancel
        } catch (
            _: IllegalArgumentException,
        ) {
            openFailed = true
        } catch (_: Exception) {
            openFailed = true
        }
    }
    var original by rememberSaveable(item.id) { mutableStateOf(false) }
    var editingNote by rememberSaveable(item.id) { mutableStateOf(false) }
    var menu by remember(item.id) { mutableStateOf(false) }
    val canReference = item.readableText.isNotBlank()
    Column(Modifier.fillMaxSize()) {
        KnowledgeHeader(
            stringResource(R.string.knowledge_sources_tab),
            "knowledge-back",
            onBack,
            onMore = { menu = true },
            moreMenu = {
                DropdownMenu(menu, { menu = false }) {
                    KnowledgeDetailAction(R.string.knowledge_view_original, "knowledge-view-original") {
                        menu = false
                        original = true
                    }
                    if (item.state in setOf("READY", "INCOMPLETE", "FAILED") && item.detail != "import-interrupted") {
                        KnowledgeDetailAction(R.string.knowledge_retry, "knowledge-retry") {
                            menu = false
                            service.retry(item)
                        }
                    }
                    KnowledgeDetailAction(R.string.knowledge_ask_content, "knowledge-reference", canReference) {
                        menu = false
                        scope.launch { referenceSource() }
                    }
                    KnowledgeDetailAction(R.string.knowledge_make_knowledge, "knowledge-distill", canReference) {
                        menu = false
                        onDistill()
                    }
                    KnowledgeDetailAction(R.string.knowledge_edit_source_note, "knowledge-edit-source-note") {
                        menu = false
                        editingNote = true
                    }
                }
            },
        )
        KnowledgeSourceContent(item, service, Modifier.weight(1f))
        KnowledgeEditButton(onEdit, "knowledge-edit-source")
        if (openFailed) Text(stringResource(R.string.knowledge_reference_failed))
    }
    if (original) KnowledgeOriginalSheet(item, service) { original = false }
    if (editingNote) {
        KnowledgeSourceNoteEditor(item, service) { editingNote = false }
    }
}

private fun incompleteReason(detail: String): Int {
    val reasons = detail.split(',')
    return when {
        "page-access-denied" in reasons -> R.string.knowledge_page_access_denied
        "page-not-found" in reasons -> R.string.knowledge_page_not_found
        "page-verification" in reasons -> R.string.knowledge_page_verification
        "page-no-readable-text" in reasons -> R.string.knowledge_page_no_text
        "x-post-unavailable" in reasons -> R.string.knowledge_post_unavailable
        "x-post-unverified" in reasons -> R.string.knowledge_post_unverified
        else -> R.string.knowledge_limits
    }
}

@Composable
@Suppress("FunctionName", "LongMethod")
internal fun KnowledgeSourceContent(
    item: CollectedSource,
    service: KnowledgeService,
    modifier: Modifier,
) {
    val readable = item.extracted
    val incomplete = item.state == "INCOMPLETE" || item.state == "FAILED"
    LazyColumn(
        modifier.padding(horizontal = 8.dp).testTag("knowledge-detail"),
        contentPadding =
            androidx.compose.foundation.layout
                .PaddingValues(top = 24.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Text(item.title, style = MaterialTheme.typography.headlineMedium) }
        item { Text(knowledgeDate(item.receivedAt), style = MaterialTheme.typography.labelMedium) }
        if (item.state != "READY") item { Text(knowledgeStatus(item)) }
        item { KnowledgeExtractionSummary(item) }
        if (incomplete && knowledgeIncompleteStatus(item) == R.string.knowledge_incomplete) {
            item {
                val reason = incompleteReason(item.detail)
                if (reason == R.string.knowledge_limits) {
                    Text(stringResource(reason))
                } else {
                    Text(
                        stringResource(reason),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (item.detail.split(',').any { it == "original-only" || it == "no-readable-text" }) {
            item { Text(stringResource(R.string.knowledge_visual_reading_hint)) }
        }
        if (readable.isNotBlank()) {
            item {
                SelectionContainer {
                    com.hilex.ui.shared
                        .MarkdownText(readable, Modifier.fillMaxWidth().testTag("knowledge-source-body"))
                }
            }
        }
        items(item.postMedia.size) { index ->
            if (item.postMedia[index].omittedFromBackup) {
                Text(stringResource(R.string.knowledge_post_media_omitted, item.postMedia[index].index + 1))
                return@items
            }
            when (item.postMedia[index].kind) {
                PostMediaKind.VIDEO -> {
                    KnowledgePostVideo(service, item, index)
                }

                PostMediaKind.IMAGE -> {
                    androidx.compose.foundation.layout.Box(Modifier.testTag("knowledge-post-image-$index")) {
                        KnowledgePostImage(service, item, index)
                    }
                }
            }
        }
        if (item.detail == "import-interrupted") item { Text(stringResource(R.string.knowledge_reshare)) }
    }
}

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught")
private fun KnowledgeSourceNoteEditor(
    item: CollectedSource,
    service: KnowledgeService,
    onDismiss: () -> Unit,
) {
    var note by rememberSaveable(item.id) { mutableStateOf(item.summary) }
    val expectedHash = rememberSaveable(item.id) { item.documentHash }
    var failed by rememberSaveable(item.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    com.hilex.ui.shared.SharedSheet(
        stringResource(R.string.knowledge_edit_source_note),
        "knowledge-source-note-editor",
        { if (!saving) onDismiss() },
        avoidIme = true,
    ) {
        OutlinedTextField(
            note,
            { note = it.take(MAX_KNOWLEDGE_TEXT) },
            label = { Text(stringResource(R.string.knowledge_source_note)) },
            modifier = Modifier.fillMaxWidth().testTag("knowledge-summary"),
            enabled = !saving,
            maxLines = 6,
        )
        if (failed) Text(stringResource(R.string.knowledge_note_save_failed))
        TextButton(onClick = {
            saving = true
            scope.launch {
                try {
                    service.saveSummary(item.copy(documentHash = expectedHash), note)
                    onDismiss()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failed = true
                } finally {
                    saving = false
                }
            }
        }, enabled = !saving, modifier = Modifier.testTag("knowledge-save-summary")) {
            Text(stringResource(SharedR.string.common_save))
        }
    }
}

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught")
private fun KnowledgeOriginalSheet(
    item: CollectedSource,
    service: KnowledgeService,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val files = remember(item.filesJson) { JSONArray(item.filesJson) }
    var openFailed by remember { mutableStateOf(false) }
    var noViewer by remember { mutableStateOf(false) }
    com.hilex.ui.shared.SharedSheet(
        stringResource(R.string.knowledge_original),
        "knowledge-original-sheet",
        onDismiss,
        scrollContent = false,
    ) {
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            if (item.rawText.isNotBlank()) {
                item {
                    SelectionContainer {
                        Text(
                            item.rawText,
                            Modifier.testTag("knowledge-raw"),
                        )
                    }
                }
            }
            if (files.length() == 0 && item.rawText.isBlank()) {
                item { Text(stringResource(R.string.knowledge_original_unavailable)) }
            }
            items(files.length()) { index ->
                val metadata = files.getJSONObject(index)
                TextButton(onClick = {
                    openFailed = false
                    noViewer = false
                    try {
                        context.startActivity(service.openOriginalIntent(item, index))
                    } catch (_: android.content.ActivityNotFoundException) {
                        noViewer = true
                    } catch (_: Exception) {
                        openFailed = true
                    }
                }) { Text(metadata.getString("name")) }
            }
            if (noViewer) item { Text(stringResource(R.string.knowledge_no_viewer)) }
            if (openFailed) item { Text(stringResource(R.string.knowledge_original_unavailable)) }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun KnowledgeDetailAction(
    label: Int,
    tag: String,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    DropdownMenuItem(text = {
        Text(stringResource(label))
    }, onClick = action, enabled = enabled, modifier = Modifier.testTag(tag))
}
