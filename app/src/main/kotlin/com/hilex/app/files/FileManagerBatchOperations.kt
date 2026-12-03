package com.hilex.app.files

import com.helix.core.workspace.FileScopePath
import com.hilex.app.R
import com.hilex.app.files.FileManagerService.BatchItem
import com.hilex.app.files.FileManagerService.BatchResult
import com.hilex.app.files.FileManagerService.FileOpResult

internal class FileManagerBatchOperations(
    private val files: FileManagerService,
    private val loc: (Int) -> String,
) {
    /**
     * Applies [policy] per item to a multi-select copy/move. [ASK] is the single-item interactive
     * policy (the UI dialog); inside a batch it fails closed to [BatchItem.Outcome.SKIPPED] so the
     * user still gets a 部分失败清单 rather than a silent overwrite (禁止默认覆盖).
     *
     * [progress] is invoked after each item (done, total) so the UI can show a 长操作进度 bar;
     * [shouldCancel] is checked before each item — once it returns true the remaining items are
     * recorded as [BatchItem.Outcome.SKIPPED] ("已取消") and the batch stops, giving a real cancel
     * for a multi-item operation. The completed items are not rolled back (each is an independent
     * atomic store op); the partial-failure list reports exactly what happened.
     */
    @Suppress("LongParameterList") // Existing batch controls and the confirmed destination fingerprints.
    fun batchMoveOrCopy(
        scopeId: String,
        sources: List<String>,
        destinationDir: String,
        policy: ConflictPolicy,
        move: Boolean,
        progress: (Int, Int) -> Unit = { _, _ -> },
        shouldCancel: () -> Boolean = { false },
        confirmedOverwrites: Map<String, TransferExpectation>? = null,
        targetScopeId: String = scopeId,
    ): BatchResult {
        val destination = FileScopePath(targetScopeId, destinationDir)
        val total = sources.size
        val items =
            sources.mapIndexed { index, srcRel ->
                val item =
                    if (shouldCancel()) {
                        BatchItem(srcRel, BatchItem.Outcome.SKIPPED, loc(R.string.files_detail_cancelled))
                    } else {
                        processBatchItem(
                            scopeId,
                            srcRel,
                            destination,
                            policy,
                            move,
                            shouldCancel,
                            confirmedOverwrites,
                        )
                    }
                progress(index + 1, total)
                item
            }
        return BatchResult(items)
    }

    /** One batched item under [policy]: the destination is the folder + the item's own base name. */
    private fun processBatchItem(
        scopeId: String,
        srcRel: String,
        destination: FileScopePath,
        policy: ConflictPolicy,
        move: Boolean,
        shouldCancel: () -> Boolean,
        confirmedOverwrites: Map<String, TransferExpectation>?,
    ): BatchItem {
        val dstRel = joinPath(destination.relativePath, srcRel.substringAfterLast('/'))

        fun transfer(
            path: String,
            overwrite: Boolean = false,
            expected: TransferExpectation? = null,
        ) = files.moveOrCopy(scopeId, srcRel, path, overwrite, move, shouldCancel, expected, destination.scopeId)

        return when (policy) {
            ConflictPolicy.OVERWRITE -> {
                val expected = confirmedOverwrites?.get(srcRel)
                mapItem(srcRel, transfer(dstRel, overwrite = confirmedOverwrites == null || expected != null, expected))
            }

            ConflictPolicy.RENAME -> {
                val first = transfer(dstRel)
                if (first is FileOpResult.Conflict) {
                    val renamed = files.nextAvailableName(destination.scopeId, dstRel)
                    val second = transfer(renamed)
                    if (second is FileOpResult.Ok) {
                        BatchItem(srcRel, BatchItem.Outcome.RENAMED, second.destinationRelativePath)
                    } else {
                        mapItem(srcRel, second)
                    }
                } else {
                    mapItem(srcRel, first)
                }
            }

            ConflictPolicy.ASK, ConflictPolicy.SKIP -> {
                mapItem(srcRel, transfer(dstRel), conflictIsSkipped = true)
            }
        }
    }

    private fun mapItem(
        srcRel: String,
        result: FileOpResult,
        conflictIsSkipped: Boolean = false,
    ): BatchItem =
        when (result) {
            is FileOpResult.Ok -> {
                BatchItem(srcRel, BatchItem.Outcome.SUCCEEDED, result.destinationRelativePath)
            }

            FileOpResult.Conflict -> {
                BatchItem(
                    srcRel,
                    if (conflictIsSkipped) BatchItem.Outcome.SKIPPED else BatchItem.Outcome.FAILED,
                    loc(R.string.files_error_destination_exists),
                )
            }

            is FileOpResult.NotFound -> {
                BatchItem(srcRel, BatchItem.Outcome.FAILED, result.message)
            }

            is FileOpResult.Error -> {
                BatchItem(srcRel, BatchItem.Outcome.FAILED, result.message)
            }
        }

    /**
     * Deletes a multi-select of regular files into the trash (restorable), one at a time with the
     * same 长操作进度 ([progress]) and cooperative [shouldCancel] as [batchMoveOrCopy]. A
     * non-file (a directory) or a missing path is a [BatchItem.Outcome.FAILED] item, never a throw.
     */
    fun batchTrash(
        scopeId: String,
        relativePaths: List<String>,
        progress: (Int, Int) -> Unit = { _, _ -> },
        shouldCancel: () -> Boolean = { false },
    ): BatchResult {
        val total = relativePaths.size
        val items =
            relativePaths.mapIndexed { index, rel ->
                val item =
                    if (shouldCancel()) {
                        BatchItem(rel, BatchItem.Outcome.SKIPPED, loc(R.string.files_detail_cancelled))
                    } else {
                        mapItem(rel, files.trash(scopeId, rel, shouldCancel))
                    }
                progress(index + 1, total)
                item
            }
        return BatchResult(items)
    }

    private fun joinPath(
        dir: String,
        name: String,
    ): String = if (dir.isEmpty()) name else "$dir/$name"
}
