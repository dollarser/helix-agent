package com.hilex.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.helix.core.workspace.FileScopePath
import com.helix.feature.files.SafTreeSource
import com.hilex.app.files.ConflictPolicy
import com.hilex.app.files.FileManagerService
import com.hilex.app.files.FileManagerService.BatchItem
import com.hilex.app.files.FileManagerService.FileEntry
import com.hilex.app.files.FileManagerService.TrashIdentity
import com.hilex.app.files.FileManagerService.TrashPage
import com.hilex.app.files.FileSource
import com.hilex.app.files.SortKey
import com.hilex.app.files.TransferResult
import java.util.concurrent.atomic.AtomicBoolean

internal data class OverwriteConfirmation(
    val paths: List<String>,
    val execute: () -> Unit,
)

internal data class TrashDeletion(
    val scopeId: String,
    val entries: List<TrashIdentity>,
    val emptyAll: Boolean,
)

/** Composition-owned state; actions and panels share this one instance. */
internal class FilesScreenState(
    fileManager: FileManagerService,
) {
    val localScopeId = fileManager.defaultSource.scopeId
    var homeOpen by mutableStateOf(true)
    var recentOpen by mutableStateOf(false)
    var returnToRecent by mutableStateOf(false)
    var workspacesOpen by mutableStateOf(false)
    var workspaceQuery by mutableStateOf("")
    val locations get() =
        sources.filter {
            it.kind != com.hilex.app.files.FileSourceKind.WORKSPACE ||
                it.scopeId == localScopeId
        }
    val workspaces get() =
        sources.filter {
            it.kind == com.hilex.app.files.FileSourceKind.WORKSPACE &&
                it.scopeId != localScopeId
        }
    var searchOpen by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var controlsOpen by mutableStateOf(false)
    var sourcesOpen by mutableStateOf(false)
    var cleanupTarget by mutableStateOf<FileSource?>(null)
    var cleanupBusy by mutableStateOf(false)

    var sources by mutableStateOf(listOf(fileManager.defaultSource))
    var selectedScopeId by mutableStateOf(sources.first().scopeId)
    var homeEntryPath by mutableStateOf<String?>(null)
    var currentPath by mutableStateOf("")
    var sortKey by mutableStateOf(SortKey.NAME)
    var viewMode by mutableStateOf(ViewMode.LIST)
    var reloadTick by mutableIntStateOf(0)
    var entries by mutableStateOf<List<FileEntry>>(emptyList())
    var listingLoading by mutableStateOf(true)
    var loadError by mutableStateOf<String?>(null)
    var listingTruncated by mutableStateOf(false)
    var selected by mutableStateOf<Set<String>>(emptySet())
    var status by mutableStateOf<String?>(null)
    var batchDestination by mutableStateOf<com.helix.core.workspace.FileScopePath?>(null)
    var batchFailures by mutableStateOf<List<BatchItem>>(emptyList())
    var safPanelOpen by mutableStateOf(false)
    var safLoadFailed by mutableStateOf(false)
    var safSources by mutableStateOf<List<SafTreeSource>>(emptyList())
    var overwriteConfirmation by mutableStateOf<OverwriteConfirmation?>(null)
    var overwriteInspectionBusy by mutableStateOf(false)
    var copyToHelixTarget by mutableStateOf<FileScopePath?>(null)
    var permanentDelete: List<String>? by mutableStateOf(null)
    var trashFromHome by mutableStateOf(false)
    var trashOpen by mutableStateOf(false)
    var trashDeletion by mutableStateOf<TrashDeletion?>(null)
    var trashPageIndex by mutableIntStateOf(0)
    var trashPage by mutableStateOf<TrashPage?>(null)
    var preparingTrashDeletion by mutableStateOf(false)
    var trashRetry by mutableStateOf<TrashDeletion?>(null)
    var trashMutationBusy by mutableStateOf(false)
    private var openedFile by mutableStateOf<FileEntry?>(null)
    var viewerPage by androidx.compose.runtime.mutableLongStateOf(0L)
    var viewerIdentity by mutableStateOf<com.hilex.app.files.FileManagerService.FileMeta?>(null)
    var openFile: FileEntry?
        get() = openedFile
        set(value) {
            if (value != openedFile) {
                viewerPage = 0
                viewerIdentity = null
                preview = FilePreviewState.Loading
            }
            openedFile = value
        }
    var preview by mutableStateOf<FilePreviewState>(FilePreviewState.Loading)
    val fileInfo get() = (preview as? FilePreviewState.Ready)?.info
    var renameTarget by mutableStateOf<FileEntry?>(null)
    var copyMove by mutableStateOf<CopyMoveTarget?>(null)
    var syncOpen by mutableStateOf(false)
    var newFileOpen by mutableStateOf(false)
    var newFolderOpen by mutableStateOf(false)
    var conflictTarget by mutableStateOf<Pair<String, String>?>(null)
    var suggestedName by mutableStateOf<String?>(null)
    var batchBusy by mutableStateOf(false)
    var batchLabel by mutableStateOf<String?>(null)
    val cancelFlag = AtomicBoolean(false)
    var exportOpen by mutableStateOf(false)
    var exportMode by mutableStateOf(ExportMode.NEW_DOC)
    var exportScopeId by mutableStateOf<String?>(null)
    var exportParent by mutableStateOf("")
    var exportPolicy by mutableStateOf(ConflictPolicy.ASK)
    var exportBusy by mutableStateOf(false)
    var exportLabel by mutableStateOf<String?>(null)
    var exportResult by mutableStateOf<TransferResult?>(null)
    val exportCancel = AtomicBoolean(false)
    var exportSources by mutableStateOf<List<SafTreeSource>>(emptyList())
    var exportFile by mutableStateOf<FileEntry?>(null)

    fun showViewerPage(page: Long) {
        val info = viewerIdentity ?: return
        val count =
            com.hilex.app.files.viewerPageCount(
                info.sizeBytes,
                com.hilex.app.files.FileManagerService.VIEWER_TEXT_BYTES,
            )
        if (page in 0 until count && page != viewerPage && preview !is FilePreviewState.Loading) {
            preview = FilePreviewState.Loading
            viewerPage = page
        }
    }

    fun replaceSources(updated: List<FileSource>) {
        require(updated.isNotEmpty())
        if (updated.none { it.scopeId == selectedScopeId }) {
            openLocation(updated.first().scopeId)
            entries = emptyList()
            openFile = null
            renameTarget = null
            copyMove = null
            copyToHelixTarget = null
            permanentDelete = null
            conflictTarget = null
            newFolderOpen = false
            newFileOpen = false
            exportFile = null
            exportOpen = false
            goHome()
        }
        sources = updated
    }

    fun openLocation(
        scopeId: String,
        path: String = "",
        fromHome: Boolean = false,
    ) {
        batchDestination = null
        overwriteConfirmation = null
        resetTrashPanel()
        selectedScopeId = scopeId
        navigateDirectory(path)
        homeEntryPath = path.takeIf { fromHome }
        recentOpen = false
        returnToRecent = false
        trashOpen = false
        trashFromHome = false
        homeOpen = false
        workspacesOpen = false
        sourcesOpen = false
    }

    fun navigateDirectory(path: String) {
        currentPath = path
        selected = emptySet()
        searchOpen = false
        searchQuery = ""
    }

    fun openWorkspaces() {
        workspacesOpen = true
        homeOpen = false
        sourcesOpen = false
        workspaceQuery = ""
    }

    fun openRecent() {
        homeOpen = false
        workspacesOpen = false
        recentOpen = true
        returnToRecent = false
        status = null
    }

    private fun resetTrashPanel() {
        trashPageIndex = 0
        trashPage = null
        trashDeletion = null
        trashRetry = null
        preparingTrashDeletion = false
    }

    fun goHome() {
        trashOpen = false
        resetTrashPanel()
        recentOpen = false
        returnToRecent = false
        homeOpen = true
        workspacesOpen = false
    }

    fun goBack() {
        when {
            recentOpen -> {
                goHome()
            }

            workspacesOpen -> {
                workspacesOpen = false
                homeOpen = true
            }

            selected.isNotEmpty() -> {
                selected = emptySet()
            }

            searchOpen -> {
                searchOpen = false
                searchQuery = ""
            }

            trashOpen -> {
                resetTrashPanel()
                trashOpen = false
                if (trashFromHome) {
                    trashFromHome = false
                    goHome()
                }
            }

            currentPath == homeEntryPath -> {
                if (returnToRecent) openRecent() else goHome()
            }

            currentPath.isNotEmpty() -> {
                navigateDirectory(currentPath.substringBeforeLast('/', ""))
            }

            else -> {
                workspacesOpen = workspaces.any { it.scopeId == selectedScopeId }
                homeOpen = !workspacesOpen
            }
        }
    }

    val hasSelectedSource: Boolean get() = sources.any { it.scopeId == selectedScopeId }
    val currentSource: FileSource get() = sources.first { it.scopeId == selectedScopeId }
    val canMutateTrash: Boolean get() = trashOpen && canMutate && !fileMutationBusy
    private val fileMutationBusy: Boolean get() = batchBusy || trashMutationBusy
    val canMutate: Boolean get() = currentSource.available && currentSource.supportsMutation
}
