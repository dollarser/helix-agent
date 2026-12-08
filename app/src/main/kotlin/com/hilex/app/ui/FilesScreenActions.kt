package com.hilex.app.ui

import android.content.Intent
import androidx.core.content.FileProvider
import com.hilex.app.FeatureFiles
import com.hilex.app.R
import com.hilex.app.files.ConflictPolicy
import com.hilex.app.files.ExportOverwrite
import com.hilex.app.files.ExportTarget
import com.hilex.app.files.FileManagerService
import com.hilex.app.files.FileManagerService.BatchResult
import com.hilex.app.files.FileManagerService.FileEntry
import com.hilex.app.files.FileManagerService.FileOpResult
import com.hilex.app.files.FileManagerService.TrashEntryView
import com.hilex.app.files.TransferExpectation
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.files.SafTreeScopeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hilex.ui.shared.R as SharedR

/** Event handlers share state, but do not own composition or ActivityResult launchers. */
@Suppress("TooManyFunctions")
internal class FilesScreenActions(
    val state: FilesScreenState,
    val fileManager: FileManagerService,
    val safTree: SafTreeScopeService,
    val featureFiles: FeatureFiles,
    val scope: kotlinx.coroutines.CoroutineScope,
    val context: android.content.Context,
    private val resources: android.content.res.Resources,
) {
    fun str(
        resId: Int,
        vararg args: Any,
    ): String = resources.getString(resId, *args)

    @JvmName("strWithArgs")
    @Suppress("SpreadOperator") // Resources is the localization boundary.
    fun str(
        resId: Int,
        args: Array<out Any>,
    ): String = resources.getString(resId, *args)

    fun requestRoot() {
        scope.launch {
            val granted = withContext(Dispatchers.IO) { fileManager.requestRoot() }
            state.replaceSources(withContext(Dispatchers.IO) { fileManager.sources() })
            if (granted) {
                state.status = str(R.string.files_root_granted)
            } else {
                state.status = str(R.string.files_root_required)
            }
        }
    }

    fun canCopyToHelix(relativePath: String): Boolean =
        !state.batchBusy && fileManager.canCopyToHelix(FileScopePath(state.selectedScopeId, relativePath))

    fun requestCopyToHelix(relativePath: String) {
        if (canCopyToHelix(relativePath)) {
            state.copyToHelixTarget = FileScopePath(state.selectedScopeId, relativePath)
        }
    }

    fun confirmCopyToHelix() {
        val source = state.copyToHelixTarget ?: return
        state.copyToHelixTarget = null
        if (state.batchBusy || source.scopeId != state.selectedScopeId || !fileManager.canCopyToHelix(source)) return
        state.openFile = null
        val cancelled = state.cancelFlag
        cancelled.set(false)
        state.batchBusy = true
        state.batchLabel = str(R.string.files_copy_to_helix_progress)
        state.status = null
        state.batchFailures = emptyList()
        scope.launch {
            try {
                val job = coroutineContext[kotlinx.coroutines.Job]
                val result =
                    withContext(Dispatchers.IO) {
                        fileManager.copyToHelix(source) { cancelled.get() || job?.isActive == false }
                    }
                state.status =
                    when (result) {
                        is FileOpResult.Ok -> {
                            str(R.string.files_copy_to_helix_done, source.name)
                        }

                        FileOpResult.Conflict -> {
                            str(R.string.files_copy_to_helix_conflict, source.name)
                        }

                        is FileOpResult.NotFound -> {
                            result.message
                        }

                        is FileOpResult.Error -> {
                            if (cancelled.get()) str(R.string.files_copy_to_helix_cancelled) else result.message
                        }
                    }
                state.reloadTick++
            } finally {
                state.batchBusy = false
                state.batchLabel = null
            }
        }
    }

    fun runExport(
        fileRel: String,
        target: ExportTarget,
        policy: ConflictPolicy,
    ) {
        if (state.exportBusy || state.overwriteInspectionBusy) return
        if (policy != ConflictPolicy.OVERWRITE || target !is ExportTarget.TreeDestination) {
            executeExport(fileRel, target, policy)
            return
        }
        inspectOverwrite(
            inspect = { fileManager.inspectExportOverwrite(fileRel, target) },
            onFailure = {
                if (state.exportOpen && state.exportFile?.relativePath == fileRel) {
                    executeExport(fileRel, target, ConflictPolicy.ASK)
                }
            },
        ) { found ->
            if (!state.exportOpen || state.exportFile?.relativePath != fileRel) return@inspectOverwrite
            if (found == null) {
                executeExport(fileRel, target, ConflictPolicy.ASK)
            } else {
                state.overwriteConfirmation =
                    OverwriteConfirmation(listOf(found.label)) {
                        executeExport(fileRel, target, ConflictPolicy.ASK, found)
                    }
            }
        }
    }

    private fun executeExport(
        fileRel: String,
        target: ExportTarget,
        policy: ConflictPolicy,
        approved: ExportOverwrite? = null,
    ) {
        with(state) {
            scope.launch {
                exportBusy = true
                exportResult = null
                exportCancel.set(false)
                exportLabel = str(R.string.files_exporting_plain)
                val result =
                    withContext(Dispatchers.IO) {
                        fileManager.exportDocument(
                            fileRel,
                            target,
                            policy,
                            exportCancel::get,
                            approved,
                        ) { done, total ->
                            if (total > 0) {
                                exportLabel =
                                    str(R.string.files_exporting_progress, formatSize(done), formatSize(total))
                            } else {
                                exportLabel = str(R.string.files_exporting_done, formatSize(done))
                            }
                        }
                    }
                exportBusy = false
                exportLabel = null
                exportResult = result
                val (summaryRes, summaryArgs) = transferSummary(str(R.string.files_verb_export), result)
                status = str(summaryRes, summaryArgs)
            }
        }
    }

    fun onEntry(entry: FileEntry) {
        with(state) {
            if (entry.isDirectory) {
                navigateDirectory(entry.relativePath)
            } else {
                openFile = entry
            }
        }
    }

    fun toggleSelect(entry: FileEntry) {
        with(state) {
            selected =
                if (entry.relativePath in selected) {
                    selected - entry.relativePath
                } else {
                    selected + entry.relativePath
                }
        }
    }

    fun doRename(
        srcRel: String,
        dstRel: String,
        overwrite: Boolean,
    ) {
        with(state) {
            scope.launch {
                val result =
                    withContext(Dispatchers.IO) { fileManager.rename(selectedScopeId, srcRel, dstRel, overwrite) }
                when (result) {
                    is FileOpResult.Ok -> {
                        status = str(R.string.files_renamed_status)
                        openFile = null
                        reloadTick++
                    }

                    FileOpResult.Conflict -> {
                        conflictTarget = srcRel to dstRel
                    }

                    is FileOpResult.NotFound -> {
                        status = result.message
                    }

                    is FileOpResult.Error -> {
                        status = result.message
                    }
                }
            }
        }
    }

    fun startBatch(
        total: Int,
        destination: FileScopePath? = null,
        work: (
            progress: (Int, Int) -> Unit,
            cancel: () -> Boolean,
        ) -> BatchResult,
    ) {
        with(state) {
            if (batchBusy) return
            batchBusy = true
            cancelFlag.set(false)
            scope.launch {
                batchLabel = str(R.string.files_batch_progress_zero, total)
                batchFailures = emptyList()
                batchDestination = null
                val result =
                    withContext(Dispatchers.IO) {
                        work(
                            { done, t -> batchLabel = str(R.string.files_batch_progress, done, t) },
                            { cancelFlag.get() },
                        )
                    }
                batchLabel = null
                batchBusy = false
                status =
                    str(
                        R.string.files_batch_complete,
                        result.succeeded.size,
                        result.failures.size,
                    )
                batchFailures = result.failures
                batchDestination = destination?.takeIf { result.succeeded.isNotEmpty() }
                selected = emptySet()
                reloadTick++
            }
        }
    }

    fun startCopyMove(
        request: CopyMoveTarget,
        sourceScope: String,
        destination: com.hilex.app.files.FileSource,
        destDir: String,
        policy: ConflictPolicy,
    ) {
        if (state.batchBusy || state.overwriteInspectionBusy || state.selectedScopeId != sourceScope) return
        val sourceRels = request.sourceRels
        val path = FileScopePath(destination.scopeId, destDir)
        if (destDir.isBlank() && destination.kind == com.hilex.app.files.FileSourceKind.WORKSPACE) {
            state.status = str(R.string.files_dest_dir_required)
            return
        }

        fun execute(confirmed: Map<String, TransferExpectation>) {
            if (state.selectedScopeId != sourceScope) return
            startBatch(sourceRels.size, path) { progress, cancel ->
                fileManager.batchMoveOrCopy(
                    sourceScope,
                    sourceRels,
                    destDir,
                    policy,
                    request.move,
                    progress,
                    cancel,
                    confirmed,
                    destination.scopeId,
                )
            }
        }
        if (policy == ConflictPolicy.OVERWRITE) {
            val location = destination.displayName
            inspectOverwrite({
                fileManager.inspectBatchOverwrites(sourceScope, sourceRels, destDir, destination.scopeId)
            }) { found ->
                if (state.selectedScopeId != sourceScope) return@inspectOverwrite
                val approved = found.mapValues { it.value.expected }
                if (approved.isEmpty()) {
                    execute(approved)
                } else {
                    val paths = found.values.flatMap { item -> item.paths.map { "$location / $it" } }.distinct()
                    state.overwriteConfirmation = OverwriteConfirmation(paths) { execute(approved) }
                }
            }
        } else {
            execute(emptyMap())
        }
    }

    private fun <T> inspectOverwrite(
        inspect: () -> T,
        onFailure: () -> Unit = { state.status = str(R.string.files_access_failed) },
        ready: (T) -> Unit,
    ) {
        state.overwriteInspectionBusy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { runCatching(inspect) }
                result.fold(
                    onSuccess = ready,
                    onFailure = {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        onFailure()
                    },
                )
            } finally {
                state.overwriteInspectionBusy = false
            }
        }
    }

    fun requestDelete(sourceRels: List<String>) {
        if (state.currentSource.kind == com.hilex.app.files.FileSourceKind.WORKSPACE) {
            startTrash(sourceRels)
        } else {
            state.permanentDelete = sourceRels
        }
    }

    fun startTrash(sourceRels: List<String>) {
        with(state) {
            if (!canMutate) {
                status = str(R.string.files_source_read_only)
                return
            }
            startBatch(sourceRels.size) { progress, cancel ->
                fileManager.batchTrash(selectedScopeId, sourceRels, progress, cancel)
            }
        }
    }

    fun restoreTrashEntry(entry: TrashEntryView) {
        with(state) {
            if (!canMutateTrash) return
            val scopeId = selectedScopeId
            trashMutationBusy = true
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { fileManager.restore(scopeId, entry.entryName) }
                    if (selectedScopeId != scopeId || !trashOpen) return@launch
                    when (result) {
                        is FileOpResult.Ok -> status = str(R.string.files_restored_status)
                        FileOpResult.Conflict -> status = str(R.string.files_restore_conflict)
                        is FileOpResult.NotFound -> status = result.message
                        is FileOpResult.Error -> status = result.message
                    }
                    reloadTick++
                } finally {
                    trashMutationBusy = false
                }
            }
        }
    }

    fun requestTrashDeletion(entry: TrashEntryView? = null) {
        if (!state.canMutateTrash || state.preparingTrashDeletion) return
        if (entry == null) {
            state.preparingTrashDeletion = true
        } else {
            state.trashDeletion = TrashDeletion(state.selectedScopeId, listOf(entry.identity), emptyAll = false)
        }
    }

    fun confirmTrashDeletion() {
        val request = state.trashDeletion ?: return
        state.trashDeletion = null
        if (request.scopeId != state.selectedScopeId || !state.canMutateTrash) return
        state.trashMutationBusy = true
        scope.launch {
            try {
                val results =
                    withContext(Dispatchers.IO) {
                        request.entries.map {
                            ensureActive()
                            fileManager.purge(request.scopeId, it.entryName)
                        }
                    }
                if (state.selectedScopeId != request.scopeId || !state.trashOpen) return@launch
                val failed =
                    request.entries.filterIndexed { index, _ ->
                        results[index] is FileOpResult.Error ||
                            results[index] == FileOpResult.Conflict
                    }
                state.trashRetry = request.copy(entries = failed).takeIf { failed.isNotEmpty() }
                state.status =
                    if (request.emptyAll) {
                        val deleted = results.count { it is FileOpResult.Ok }
                        str(R.string.files_trash_delete_count, deleted, results.size)
                    } else {
                        when (val result = results.single()) {
                            is FileOpResult.Ok -> str(R.string.files_purged_status)
                            is FileOpResult.NotFound -> result.message
                            is FileOpResult.Error -> result.message
                            FileOpResult.Conflict -> str(R.string.files_purge_unavailable)
                        }
                    }
                state.reloadTick++
            } finally {
                state.trashMutationBusy = false
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // share maps any I/O or FileProvider failure to a status string
    fun share(file: FileEntry) {
        with(state) {
            scope.launch {
                try {
                    val realFile =
                        withContext(Dispatchers.IO) { fileManager.realFileFor(selectedScopeId, file.relativePath) }
                    val uri =
                        FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            realFile,
                            file.name,
                        )
                    val mime =
                        withContext(Dispatchers.IO) { fileManager.mimeTypeFor(selectedScopeId, file.relativePath) }
                    val send = fileShareIntent(uri, mime)
                    context.startActivity(Intent.createChooser(send, str(R.string.files_share_chooser_title)))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    android.util.Log.w("HelixFiles", "Share preparation failed: ${e.javaClass.simpleName}")
                    status = str(fileFailureMessage(e, R.string.files_share_failed))
                }
            }
        }
    }

    fun createFile(name: String) {
        val targetScope = state.selectedScopeId
        val targetPath = state.currentPath
        scope.launch {
            val result = withContext(Dispatchers.IO) { fileManager.createFile(targetScope, targetPath, name) }
            state.status =
                when (result) {
                    is FileOpResult.Ok -> str(R.string.files_file_created)
                    FileOpResult.Conflict -> str(R.string.files_file_exists)
                    is FileOpResult.NotFound -> result.message
                    is FileOpResult.Error -> result.message
                }
            state.reloadTick++
        }
    }

    fun createDirectory(name: String) {
        with(state) {
            scope.launch {
                val result =
                    withContext(Dispatchers.IO) {
                        fileManager.makeDirectory(selectedScopeId, currentPath, name)
                    }
                when (result) {
                    is FileOpResult.Ok -> {
                        status = str(R.string.files_folder_created_status)
                        reloadTick++
                    }

                    FileOpResult.Conflict -> {
                        status = str(R.string.files_folder_exists_status)
                    }

                    is FileOpResult.NotFound -> {
                        status = result.message
                    }

                    is FileOpResult.Error -> {
                        status = result.message
                    }
                }
            }
        }
    }

    fun grantTree(
        uri: android.net.Uri,
        flags: Int,
    ) {
        scope.launch {
            try {
                val name =
                    withContext(Dispatchers.IO) {
                        featureFiles.persistTreePermission(uri.toString(), flags)
                        val document =
                            android.provider.DocumentsContract.buildDocumentUriUsingTree(
                                uri,
                                android.provider.DocumentsContract.getTreeDocumentId(uri),
                            )
                        val treeName =
                            featureFiles.metadataReader.metadata(document.toString()).displayName
                                ?: str(R.string.files_saf_directory_fallback)
                        safTree.grant(uri.toString(), treeName).displayName
                    }
                state.replaceSources(withContext(Dispatchers.IO) { fileManager.sources() })
                state.status = str(R.string.files_saf_granted, name)
                state.reloadTick++
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.status = str(SharedR.string.common_operation_failed)
            }
        }
    }

    fun revokeScope(source: com.hilex.feature.files.SafTreeSource) {
        with(state) {
            scope.launch {
                try {
                    val updated =
                        withContext(Dispatchers.IO) {
                            safTree.revoke(source.scopeId)
                            fileManager.sources()
                        }
                    replaceSources(updated)
                    status = str(R.string.files_saf_removed, source.displayName)
                    reloadTick++
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = str(SharedR.string.common_operation_failed)
                }
            }
        }
    }
}
