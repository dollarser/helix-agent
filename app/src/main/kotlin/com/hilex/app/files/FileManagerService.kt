package com.hilex.app.files

import com.hilex.app.R
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeNotAvailable
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.core.workspace.resolveFileScopePath
import com.hilex.feature.files.SafAccessMode
import com.hilex.feature.files.SafCancelToken
import com.hilex.feature.files.SafGrantStore
import com.hilex.feature.files.SafImportExportAccess
import com.hilex.feature.files.SafTreeScopeAccess
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.FileAlreadyExistsException
import com.hilex.ui.shared.R as SharedR

/**
 * User-operated browse, preview, transfer and trash facade. Manual operations do not create
 * model ToolCalls or expand Agent scopes. Workspace metadata remains private; shared storage
 * and writable SAF trees use independently injected, live-permission-checked backends.
 *
 * [WorkspaceArtifactStore] preserves existing workspace and import/export contracts.
 * [ManualFileOperations] handles directory transfers and external mutations. JVM tests inject
 * NIO backends; Android SAF and OS permissions are composed by AppFileServices, never by UI.
 * [realFileFor] supplies a transient sharing file, not a model-visible absolute path.
 */
@Suppress("TooManyFunctions", "LargeClass", "ReturnCount", "LongParameterList")
class FileManagerService internal constructor(
    private val store: WorkspaceArtifactStore,
    private val roots: ScopeRootResolver,
    private val workspaceScopeId: String,
    // Governed SAF browse access; manual mutations use their own injected backend. Null only in
    // tests that do not exercise SAF scopes; a SAF scope id with a null access fails closed.
    private val saf: SafTreeScopeAccess? = null,
    // HXA-058: the restricted HXA-044 import/export pipelines + platform seams (the file
    // manager's 导入/导出 entries). Null only in tests that do not exercise transfers; a transfer
    // call with a null access fails closed.
    private val transfers: SafImportExportAccess? = null,
    // HXA-069: localizes the STABLE string-resource ids this facade emits (user-visible
    // status/detail texts) to the CURRENT locale at emit time; the production site passes the
    // app Context's getString. The JVM default (no Context in unit tests) resolves the id itself,
    // keeping the pure-JVM seam testable without an Android runtime.
    private val strings: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
    private val sharedStorageDirectories: () -> List<SharedStorageDirectory> = { emptyList() },
    internal val manual: ManualFileOperations? = null,
    private val rootOperations: RootFileOperations? = null,
    private val workspaceSources: () -> List<FileSource> = { emptyList() },
    private val localPathAlternative: (String) -> String? = { null },
    private val workspaceCleanup: ((String) -> Unit)? = null,
    val library: FileLibrary = FileLibrary(),
    shareCacheRoot: File? = null,
    private val directoryDocumentUri: (FileScopePath) -> String? = { null },
) {
    internal var directorySync: Lazy<DirectorySyncService>? = null

    /** Read-only Git inspection uses the same live workspace resolver as manual file access. */
    internal fun gitWorkspaceReader(reference: String): com.hilex.app.git.GitWorkspaceReader =
        com.hilex.app.git.GitWorkspaceReader(
            com.hilex.core.workspace
                .resolveFileScopePath(FileScopePath.fromModelReference(reference), roots)
                .toFile(),
        )

    /** Resolve the selected source again. A URI is never converted to a guessed disk path or materialized. */
    fun inspectWorkspace(reference: String): WorkspaceAccessReport {
        val path = FileScopePath.fromModelReference(reference)
        val operations = requireNotNull(manual)
        operations.probeDirectory(path.scopeId, path.relativePath)
        val real =
            try {
                val directory =
                    com.hilex.core.workspace
                        .resolveFileScopePath(path, roots)
                java.nio.file.Files
                    .newDirectoryStream(directory)
                    .use { it.iterator().hasNext() }
                true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: ScopeNotAvailable) {
                false
            }
        return WorkspaceAccessReport(
            if (real) "PATH" else "SAF",
            true,
            operations.canWrite(path.scopeId),
            real,
        )
    }

    /** Explicit user inquiry only; the Android adapter proves an original directory FD, never guesses a URI path. */
    fun verifiedLocalAlternative(reference: String): String? {
        requireNotNull(manual).probeDirectory(
            FileScopePath.fromModelReference(reference).scopeId,
            FileScopePath.fromModelReference(reference).relativePath,
        )
        return localPathAlternative(reference)
    }

    internal fun directoryChoices(path: FileScopePath?): WorkspaceDirectoryChoices {
        require(path?.scopeId != workspaceScopeId) { "Internal storage is not a working directory" }
        val sources =
            sources()
                .filter {
                    it.scopeId != workspaceScopeId && (path != null || it.ownerSessionId == null)
                }.sortedWith(compareBy<FileSource> { !SharedStorageAccess.isScope(it.scopeId) })
        if (path == null) return WorkspaceDirectoryChoices(sources, emptyList(), null, null)
        val listing = listing(path.scopeId, path.relativePath)
        val report = inspectWorkspace(path.toModelReference())
        val alternative = if (report.directPath) null else verifiedLocalAlternative(path.toModelReference())
        return WorkspaceDirectoryChoices(
            sources,
            listing.entries,
            report,
            alternative,
            listing.truncated,
            directoryClipboardText(path),
        )
    }

    /** Explicit cleanup shares this monitor with every manual file operation, including transfers. */
    @Synchronized
    fun cleanupWorkspace(scopeId: String) {
        requireNotNull(workspaceCleanup) { "Workspace cleanup is not available" }(scopeId)
    }

    /** Localizes a stable string-resource id (+ positional args) to the current locale (HXA-069). */
    private fun loc(
        id: Int,
        vararg args: Any,
    ): String = strings(id, args)

    /** True when [scopeId] names a SAF tree scope (`saf-<12hex>`; the only model-safe form, doc 10). */
    private fun isSaf(scopeId: String): Boolean = scopeId.startsWith(SafGrantStore.SCOPE_ID_PREFIX)

    private fun isRoot(scopeId: String): Boolean = scopeId == ROOT_SCOPE_ID

    val isRootSupported: Boolean get() = rootOperations?.isSupported == true

    val isRootGranted: Boolean get() = rootOperations?.isRootGranted() == true

    @Synchronized
    fun requestRoot(): Boolean = rootOperations?.requestRoot() == true

    /** The SAF access, fail-closed when the scope is SAF but the access is absent. */
    private fun requireSaf(scopeId: String): SafTreeScopeAccess =
        saf ?: throw ScopeNotAvailable("SAF tree scope not available: $scopeId")

    /** Re-verifies a SAF grant in real time (fail closed) before any browse/read; returns the scope. */
    private fun verifySaf(
        scopeId: String,
        mode: SafAccessMode,
    ): SafTreeScopeAccess {
        requireSaf(scopeId).service.resolve(scopeId, mode)
        return requireSaf(scopeId)
    }

    // --- 导入/导出 (HXA-058: 文件管理导入/导出入口) ---
    //
    // Explicit FILE-MANAGEMENT actions driven by the user's picker results: they reuse the
    // HXA-044 restricted pipelines (fail-closed, lying-provider-proof) and NEVER create a chat
    // message, call a Provider, or expand the Agent scope (no artifact registration, no session
    // binding, no grant persistence on import). A null [transfers] access fails closed.

    private val transferOps: FileManagerTransfers? =
        transfers?.let { FileManagerTransfers(store, workspaceScopeId, saf, it, strings) }

    /**
     * Imports ONE picked SAF document (the `ACTION_OPEN_DOCUMENT` result) into the workspace
     * `input/` region under [policy] (never a default overwrite). The user-facing contract
     * (source / target / name / size / policy / progress / cancel / final result) is surfaced
     * through the returned [TransferResult] + [onProgress].
     */
    @Synchronized
    fun importSingleDocument(
        sourceUri: String,
        policy: ConflictPolicy,
        cancel: SafCancelToken,
        onProgress: (
            Long,
            Long,
        ) -> Unit,
    ): TransferResult =
        transferOps?.importSingleDocument(sourceUri, policy, cancel, onProgress)
            ?: TransferResult(
                listOf(
                    TransferItem(
                        loc(R.string.files_source_saf_document),
                        "Workspace input/",
                        TransferItemStatus.FAILED,
                        loc(R.string.files_transfer_not_wired),
                    ),
                ),
                0,
            )

    /**
     * Imports a WHOLE picked SAF folder (the `ACTION_OPEN_DOCUMENT_TREE` result) into the
     * workspace `input/` (structure recreated under `input/`). Bounded enumeration + fail-closed
     * name mapping; one [onFileProgress] tick (done, total) before each file; every skipped or
     * failed file is reported in the result — nothing is silently omitted.
     */
    @Synchronized
    fun importTree(
        treeUri: String,
        policy: ConflictPolicy,
        cancel: SafCancelToken,
        onFileProgress: (
            Int,
            Int,
        ) -> Unit,
    ): TransferResult =
        transferOps?.importTree(treeUri, policy, cancel, onFileProgress)
            ?: TransferResult(
                listOf(
                    TransferItem(
                        loc(R.string.files_source_saf_folder),
                        "Workspace input/",
                        TransferItemStatus.FAILED,
                        loc(R.string.files_transfer_not_wired),
                    ),
                ),
                0,
            )

    /**
     * Exports ONE workspace file to [target] (an `ACTION_CREATE_DOCUMENT` document or an
     * authorized SAF tree directory) under [policy]. An export to a tree re-verifies the grant in
     * WRITE mode in real time (a read-only or revoked grant fails closed before any byte is
     * written). The result reports the platform-confirmed facts, and "verified" only when the
     * bytes are re-read after the write and are hash-equal.
     */
    @Synchronized
    internal fun inspectExportOverwrite(
        file: String,
        target: ExportTarget.TreeDestination,
    ): ExportOverwrite? = requireNotNull(transferOps).inspectOverwrite(file, target)

    @Synchronized
    fun exportDocument(
        sourceRelativePath: String,
        target: ExportTarget,
        policy: ConflictPolicy,
        cancel: SafCancelToken,
        approvedOverwrite: ExportOverwrite? = null,
        onProgress: (
            Long,
            Long,
        ) -> Unit,
    ): TransferResult =
        transferOps?.exportDocument(sourceRelativePath, target, policy, cancel, approvedOverwrite, onProgress)
            ?: TransferResult(
                listOf(
                    TransferItem(
                        sourceRelativePath,
                        loc(R.string.files_source_saf_target),
                        TransferItemStatus.FAILED,
                        loc(R.string.files_transfer_not_wired),
                    ),
                ),
                0,
            )
    // --- Sources (来源标识) ---

    /** Safe initial UI projection; resolving live sources requires an IO dispatcher. */
    val defaultSource: FileSource
        get() =
            FileSource(
                workspaceScopeId,
                loc(R.string.files_local),
                FileSourceKind.WORKSPACE,
                supportsMutation = true,
            )

    /**
     * The browsable sources (HXA-046 + HXA-057): the workspace (always, mutable) + currently granted
     * shared volumes and live SAF sources, with operations determined by their current grants.
     * A SAF grant whose provider no longer answers / whose root changed is re-verified here and
     * omitted (fail closed: a source the resolver cannot resolve is never offered for browsing).
     */
    @Synchronized
    fun sources(): List<FileSource> {
        val list =
            mutableListOf(
                defaultSource,
            )
        list.addAll(workspaceSources())
        sharedStorageDirectories().forEach { root ->
            list.add(
                FileSource(
                    root.scopeId,
                    root.displayName,
                    FileSourceKind.ALL_FILES,
                    root.mountedWritable && manual?.canWrite(root.scopeId) == true,
                ),
            )
        }
        saf?.service?.liveSources()?.forEach {
            list.add(
                FileSource(
                    it.scopeId,
                    it.displayName,
                    FileSourceKind.SAF,
                    supportsMutation =
                        manual?.canWrite(it.scopeId) == true,
                ),
            )
        }
        if (rootOperations?.isRootGranted() == true) {
            list.add(
                FileSource(
                    ROOT_SCOPE_ID,
                    loc(R.string.files_root_fs),
                    FileSourceKind.ROOT,
                    supportsMutation = manual?.canWrite(ROOT_SCOPE_ID) == true,
                ),
            )
        }
        return list
    }

    // --- Browse / sort (路径 + 排序) ---

    /**
     * Lists [relativePath]'s immediate children with per-entry metadata (size + mtime via
     * [WorkspaceArtifactStore.stat]) and sorts by [sort]. At the workspace root the `.helix/`
     * internals (metadata + trash) are hidden — the trash has its own dedicated panel. Directories
     * sort before files in every mode.
     *
     * @throws java.io.FileNotFoundException when [relativePath] is not an existing directory.
     * @throws com.hilex.core.workspace.ScopeNotAvailable when the scope cannot be resolved.
     */
    @Synchronized
    fun list(
        scopeId: String,
        relativePath: String,
        sort: SortKey = SortKey.NAME,
    ): List<FileEntry> = listing(scopeId, relativePath, sort).entries

    data class DirectoryListing(
        val entries: List<FileEntry>,
        val truncated: Boolean,
    )

    @Synchronized
    fun listing(
        scopeId: String,
        relativePath: String,
        sort: SortKey = SortKey.NAME,
    ): DirectoryListing {
        if (isSaf(scopeId)) return DirectoryListing(safList(scopeId, relativePath, sort), false)
        if (isRoot(scopeId)) return DirectoryListing(rootList(relativePath, sort), false)
        val listed = store.listDir(FileScopePath(scopeId, relativePath), MAX_LIST_ENTRIES)
        val names = listed.entries
        val atWorkspaceRoot = scopeId == workspaceScopeId && relativePath.isEmpty()
        val visible = if (atWorkspaceRoot) names.filter { it != WorkspaceLayout.HELIX } else names
        val entries =
            visible.map { name ->
                val rel = joinPath(relativePath, name)
                val s = store.stat(FileScopePath(scopeId, rel))
                FileEntry(name, rel, s.isDirectory, s.sizeBytes, s.mtimeEpochMillis)
            }
        return DirectoryListing(entries.sortedWith(comparatorFor(sort)), listed.truncated)
    }

    /** Searches only descendants of the selected directory through the existing scoped listing. */
    internal fun searchDirectory(
        scopeId: String,
        relativePath: String,
        query: String,
        sort: SortKey,
        checkCancelled: () -> Unit,
    ): DirectoryListing {
        val matches = mutableListOf<FileEntry>()
        val pending = ArrayDeque<String>()
        pending.addLast(relativePath)
        var queuedDirectories = 1
        var truncated = false
        while (pending.isNotEmpty()) {
            checkCancelled()
            val path = pending.removeFirst()
            val directory = if (path == relativePath) listing(scopeId, path) else searchChildListing(scopeId, path)
            if (directory == null) {
                truncated = true
                continue
            }
            truncated = truncated || directory.truncated
            for (entry in directory.entries) {
                checkCancelled()
                if (entry.name.contains(query, ignoreCase = true)) matches.add(entry)
                if (matches.size > MAX_LIST_ENTRIES) {
                    return DirectoryListing(
                        matches.take(MAX_LIST_ENTRIES).sortedWith(comparatorFor(sort)),
                        truncated = true,
                    )
                }
                if (entry.isDirectory && queuedDirectories < MAX_SEARCH_DIRECTORIES) {
                    pending.addLast(entry.relativePath)
                    queuedDirectories++
                } else if (entry.isDirectory) {
                    truncated = true
                }
            }
        }
        return DirectoryListing(matches.sortedWith(comparatorFor(sort)), truncated)
    }

    @Suppress("TooGenericExceptionCaught") // An unreadable descendant only makes search partial.
    private fun searchChildListing(
        scopeId: String,
        path: String,
    ): DirectoryListing? =
        try {
            listing(scopeId, path)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private fun rootList(
        relativePath: String,
        sort: SortKey,
    ): List<FileEntry> {
        val ops = rootOperations ?: throw ScopeNotAvailable("Root scope not available")
        if (!ops.isRootGranted()) throw ScopeNotAvailable("Root permission not granted")
        return ops.list(relativePath).sortedWith(comparatorFor(sort))
    }

    /**
     * SAF tree directory listing (HXA-057): the grant is re-verified in real time (fail closed),
     * then the read-only backend enumerates the directory. The model/UI see only display names +
     * bounded metadata — no document id, no `content://` URI (doc 10).
     */
    private fun safList(
        scopeId: String,
        relativePath: String,
        sort: SortKey,
    ): List<FileEntry> {
        val access = verifySaf(scopeId, SafAccessMode.READ)
        val entries =
            access
                .reader
                .list(scopeId, relativePath)
                .map { e ->
                    FileEntry(e.name, joinPath(relativePath, e.name), e.isDirectory, e.sizeBytes, e.mtimeEpochMillis)
                }
        return entries.sortedWith(comparatorFor(sort))
    }

    /** A browsable entry with the metadata the UI shows (HXA-046: 名称/时间/大小排序). */
    data class FileEntry(
        val name: String,
        val relativePath: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val mtimeEpochMillis: Long,
    )

    private fun comparatorFor(sort: SortKey): Comparator<FileEntry> {
        val secondary =
            when (sort) {
                SortKey.NAME -> {
                    compareBy<FileEntry>({ it.name.lowercase() }, FileEntry::name)
                }

                SortKey.TIME -> {
                    compareByDescending<FileEntry> { it.mtimeEpochMillis }
                }

                SortKey.TYPE -> {
                    compareBy<FileEntry>(
                        { it.name.substringAfterLast('.', "").lowercase() },
                        { it.name.lowercase() },
                    )
                }

                SortKey.SIZE -> {
                    compareByDescending<FileEntry> { it.sizeBytes }
                }
            }
        return compareByDescending<FileEntry> { it.isDirectory }.thenComparing(secondary)
    }

    @Synchronized
    fun pendingTransfers(): List<FileTransferRecovery> = manual?.pendingTransfers().orEmpty()

    @Synchronized
    fun recoverTransfer(id: String): Boolean = requireNotNull(manual).recoverTransfer(id)

    private val preview = FileManagerPreview(store, roots, saf, shareCacheRoot)

    /** Import selection does not acquire permissions, enable Root or export a source to the model. */
    @Synchronized
    fun captureImport(
        path: FileScopePath,
        limit: Long,
        cancelled: () -> Boolean = { false },
    ): ByteArray {
        if (sources().none { it.scopeId == path.scopeId && it.available && it.kind != FileSourceKind.ROOT }) {
            throw SecurityException("Import source is not authorized")
        }
        val operations = manual
        if (operations != null) return operations.captureImport(path.scopeId, path.relativePath, limit, cancelled)
        val stat = store.stat(path)
        require(stat.isRegularFile && !stat.isSymlink) { "IMPORT_SOURCE_UNAVAILABLE" }
        require(stat.sizeBytes <= limit) { "CONNECTOR_TOO_LARGE" }
        val bytes = store.openRead(path).use { ImportFileCapture.read(it, limit, cancelled) }
        check(bytes.size.toLong() == stat.sizeBytes && store.stat(path) == stat) { "IMPORT_SOURCE_CHANGED" }
        return bytes
    }

    @Synchronized
    fun previewText(
        scopeId: String,
        relativePath: String,
        maxBytes: Long = DEFAULT_PREVIEW_BYTES,
    ): String? =
        if (isRoot(scopeId)) {
            rootOperations?.viewerTextBytes(relativePath, 0, minOf(maxBytes, VIEWER_TEXT_BYTES).toInt())?.let {
                if (com.hilex.core.workspace.ContentProbe
                        .probeBytes(
                            it,
                            it.size.toLong(),
                        ).isText
                ) {
                    String(it, Charsets.UTF_8)
                } else {
                    null
                }
            }
        } else {
            preview.previewText(scopeId, relativePath, maxBytes)
        }

    @Synchronized
    fun previewImageBytes(
        scopeId: String,
        relativePath: String,
        maxBytes: Long = MAX_IMAGE_PREVIEW_BYTES,
    ): ByteArray =
        if (isRoot(scopeId)) {
            rootOperations?.previewImageBytes(relativePath, maxBytes) ?: ByteArray(0)
        } else {
            preview.previewImageBytes(scopeId, relativePath, maxBytes)
        }

    /** Viewer-specific bounds are identical for local, shared, Root and SAF sources. */
    @Synchronized
    internal fun viewerContent(
        scopeId: String,
        relativePath: String,
        page: Long = 0,
        expected: FileMeta? = null,
        checkpoint: () -> Unit = {},
    ): FileViewerContent {
        checkpoint()
        val info = fileInfo(scopeId, relativePath)
        check(info.sizeBytes >= 0) { "File is unavailable" }
        if (expected != null && expected != info) throw ViewerSourceChanged()
        if (info.isText) {
            val pages = viewerPageCount(info.sizeBytes, VIEWER_TEXT_BYTES)
            require(page in 0 until pages)
            val offset = page * VIEWER_TEXT_BYTES
            val maximum = minOf(VIEWER_TEXT_BYTES + 3, info.sizeBytes - offset).toInt()
            val bytes =
                if (maximum == 0) {
                    ByteArray(0)
                } else if (isRoot(scopeId)) {
                    requireNotNull(rootOperations).viewerTextBytes(relativePath, offset, maximum)
                } else {
                    preview.viewerTextBytes(scopeId, relativePath, offset, maximum, checkpoint)
                }
            checkpoint()
            if (bytes.size != maximum || fileInfo(scopeId, relativePath) != info) throw ViewerSourceChanged()
            val text = decodeViewerTextPage(bytes, VIEWER_TEXT_BYTES.toInt())
            return FileViewerContent(info, text = text, textPageCount = pages)
        }
        if (info.mimeType.startsWith("image/")) {
            if (info.sizeBytes > VIEWER_IMAGE_BYTES) return FileViewerContent(info, imageTooLarge = true)
            val bytes = previewImageBytes(scopeId, relativePath, VIEWER_IMAGE_BYTES)
            check(bytes.size.toLong() == info.sizeBytes && bytes.size.toLong() <= VIEWER_IMAGE_BYTES) {
                "Image changed or is unavailable"
            }
            return FileViewerContent(info, imageBytes = bytes)
        }
        return FileViewerContent(info)
    }

    @Synchronized
    fun mimeTypeFor(
        scopeId: String,
        relativePath: String,
    ): String =
        if (isRoot(scopeId)) {
            rootOperations?.mimeTypeFor(relativePath) ?: "application/octet-stream"
        } else {
            preview.mimeTypeFor(scopeId, relativePath)
        }

    @Synchronized
    internal fun libraryFileEntry(path: FileScopePath): FileEntry {
        val (size, modified) =
            when {
                isRoot(path.scopeId) -> {
                    rootOperations?.stat(path.relativePath)?.let { it.size to 0L } ?: (-1L to -1L)
                }

                isSaf(path.scopeId) -> {
                    val reader = verifySaf(path.scopeId, SafAccessMode.READ).reader
                    reader.stat(path.scopeId, path.relativePath).let { it.sizeBytes to it.mtimeEpochMillis }
                }

                else -> {
                    store.stat(path).let { it.sizeBytes to it.mtimeEpochMillis }
                }
            }
        return FileEntry(path.name, path.relativePath, false, size, modified)
    }

    @Synchronized
    fun fileInfo(
        scopeId: String,
        relativePath: String,
        maxHashBytes: Long = MAX_HASH_BYTES,
    ): FileMeta =
        if (isRoot(scopeId)) {
            rootOperations?.fileInfo(relativePath, maxHashBytes)
                ?: FileMeta(-1L, -1L, "application/octet-stream", false, null, false)
        } else {
            preview.fileInfo(scopeId, relativePath, maxHashBytes)
        }

    /** Default profile backups include only these root documents from registered workspaces. */
    internal fun instructionFilesForBackup(scopeId: String): List<String> {
        require(sources().any { it.scopeId == scopeId && it.kind == FileSourceKind.WORKSPACE }) {
            "BACKUP_SCOPE_UNAVAILABLE"
        }
        require(store.stat(FileScopePath(scopeId, "")).isDirectory) { "BACKUP_SCOPE_UNAVAILABLE" }
        return listOf("AGENTS.md", "CLAUDE.md", "HELIX.md").filter { name ->
            store.stat(FileScopePath(scopeId, name)).isRegularFile
        }
    }

    /** User-selected backup only. Existing live scope/OS checks remain authoritative. */
    fun copyForBackup(
        scopeId: String,
        relativePath: String,
        target: File,
        maximum: Long,
        checkActive: () -> Unit,
    ) {
        require(maximum in 1..512L * 1024 * 1024)
        require(sources().any { it.scopeId == scopeId }) { "BACKUP_SCOPE_UNAVAILABLE" }
        checkActive()
        if (isRoot(scopeId)) {
            val source = realFileFor(scopeId, relativePath)
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    copyBackupStream(input, output, maximum, checkActive)
                }
            }
        } else {
            preview.copyForBackup(scopeId, relativePath, target, maximum, checkActive)
        }
        checkActive()
    }

    @Synchronized
    fun realFileFor(
        scopeId: String,
        relativePath: String,
    ): File =
        if (isRoot(scopeId)) {
            val shareDir = File(roots.resolveRoot(workspaceScopeId).toFile(), "cache/share").apply { mkdirs() }
            rootOperations?.realFileFor(relativePath, shareDir)
                ?: throw FileNotFoundException("Root file not found: $relativePath")
        } else {
            preview.realFileFor(scopeId, relativePath)
        }

    data class FileMeta(
        val sizeBytes: Long,
        val mtimeEpochMillis: Long,
        val mimeType: String,
        val isText: Boolean,
        val sha256: String?,
        val hashOmittedBecauseTooLarge: Boolean,
    )

    // --- Mutations (rename / copy / move, explicit conflict, NO default overwrite) ---

    /**
     * The outcome of a single rename/copy/move. [Conflict] means the destination exists and
     * [overwrite] was false — the caller (the UI) then asks the user for the policy (询问/跳过/
     * 重命名/覆盖); the store never overwrites by default (doc 09 section 4.2: 禁止默认覆盖).
     */
    sealed class FileOpResult {
        data class Ok(
            val destinationRelativePath: String,
            val overwritten: Boolean,
        ) : FileOpResult()

        /** The destination already exists; the user must choose how to proceed. */
        data object Conflict : FileOpResult()

        data class NotFound(
            val message: String,
        ) : FileOpResult()

        data class Error(
            val message: String,
        ) : FileOpResult()
    }

    /** Renames [srcRel] to [newRel] (a same-scope move). Refuses an existing [newRel] unless [overwrite]. */
    @Synchronized
    fun rename(
        scopeId: String,
        srcRel: String,
        newRel: String,
        overwrite: Boolean,
    ): FileOpResult = moveOrCopy(scopeId, srcRel, newRel, overwrite, move = true)

    /** Copies [srcRel] to [dstRel]. Refuses an existing [dstRel] unless [overwrite]. */
    @Synchronized
    fun copy(
        scopeId: String,
        srcRel: String,
        dstRel: String,
        overwrite: Boolean,
    ): FileOpResult = moveOrCopy(scopeId, srcRel, dstRel, overwrite, move = false)

    /** Direct filesystem location of the browsed directory, within the file source's Android access. */
    @Suppress("TooGenericExceptionCaught") // An unavailable source has no local terminal action.
    internal fun localDirectory(path: FileScopePath): File? =
        try {
            verifiedLocalPath(path).toFile().takeIf { it.isDirectory && it.canExecute() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }

    /** The clipboard receives a filesystem path or the provider-verified directory URI. */
    internal fun directoryClipboardText(path: FileScopePath): String? {
        if (isRoot(path.scopeId)) return "/${path.relativePath}"
        val realPath = runCatching { verifiedLocalPath(path).toAbsolutePath().toString() }.getOrNull()
        return realPath ?: runCatching { directoryDocumentUri(path) }.getOrNull()
    }

    private fun verifiedLocalPath(path: FileScopePath): java.nio.file.Path {
        val local = localPathAlternative(path.toModelReference())?.let(FileScopePath::fromModelReference)
        return resolveFileScopePath(local ?: path, roots)
    }

    internal fun canCopyToHelix(path: FileScopePath): Boolean {
        val alreadyAtDestination =
            path.scopeId == workspaceScopeId &&
                (path.relativePath == WorkspaceLayout.INPUT || path.parent.relativePath == WorkspaceLayout.INPUT)
        return manual != null && !path.isRoot && !isRoot(path.scopeId) && !alreadyAtDestination
    }

    /** Copies through the authorized source backend and publishes under input without overwriting. */
    internal fun copyToHelix(
        path: FileScopePath,
        cancelled: () -> Boolean,
    ): FileOpResult {
        if (!canCopyToHelix(path)) return FileOpResult.Error(loc(R.string.files_error_invalid_operation))
        val destination = joinPath(WorkspaceLayout.INPUT, path.name)
        return manualResult(destination) {
            requireNotNull(manual).transfer(
                path.scopeId,
                path.relativePath,
                workspaceScopeId,
                destination,
                move = false,
                overwrite = false,
                cancelled = cancelled,
            )
        }
    }

    /** Manual operations use the injected backend; workspace-only callers may use the direct store path. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // I/O failure maps to a fail-closed FileOpResult
    @Synchronized
    internal fun moveOrCopy(
        scopeId: String,
        srcRel: String,
        dstRel: String,
        overwrite: Boolean,
        move: Boolean,
        shouldCancel: () -> Boolean = { false },
        expected: TransferExpectation? = null,
        targetScopeId: String = scopeId,
    ): FileOpResult {
        if (manual != null) {
            return manualResult(
                dstRel,
            ) {
                validateTransferPair(FileScopePath(scopeId, srcRel), FileScopePath(targetScopeId, dstRel))
                manual.transfer(scopeId, srcRel, targetScopeId, dstRel, move, overwrite, shouldCancel, expected)
            }
        }
        // A missing manual backend never falls through to a writable SAF implementation.
        if (isSaf(scopeId)) return FileOpResult.Error(loc(R.string.files_saf_read_only))
        if (scopeId != targetScopeId) return FileOpResult.Error(loc(R.string.files_error_invalid_operation))
        val src = FileScopePath(scopeId, srcRel)
        val dst = FileScopePath(scopeId, dstRel)
        return try {
            val region =
                requireNotNull(WorkspaceLayout.regionOf(dstRel)) { loc(R.string.files_error_region_required) }
            require(WorkspaceLayout.isRegion(region)) { loc(R.string.files_error_region_required) }
            val out =
                if (move) {
                    store.moveFile(
                        src,
                        dst,
                        region,
                        overwrite,
                        requireSha256 = false,
                    )
                } else {
                    store.copyFile(src, dst, region, overwrite, requireSha256 = false)
                }
            FileOpResult.Ok(out.destinationRelativePath, out.overwritten)
        } catch (e: FileAlreadyExistsException) {
            FileOpResult.Conflict
        } catch (e: FileNotFoundException) {
            FileOpResult.NotFound(loc(R.string.files_error_source_missing))
        } catch (e: IllegalArgumentException) {
            FileOpResult.Error(loc(R.string.files_error_invalid_operation))
        } catch (e: Exception) {
            FileOpResult.Error(loc(R.string.files_error_operation_failed))
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun manualResult(
        destination: String,
        operation: () -> Boolean,
    ): FileOpResult =
        try {
            FileOpResult.Ok(destination, operation())
        } catch (_: FileAlreadyExistsException) {
            FileOpResult.Conflict
        } catch (failure: Exception) {
            java.util.logging.Logger
                .getLogger(
                    "FileManager",
                ).warning("File operation failed: ${failure.javaClass.simpleName}")
            FileOpResult.Error(loc(R.string.files_error_operation_failed))
        }

    @Synchronized
    fun createFile(
        scopeId: String,
        parentRel: String,
        name: String,
    ): FileOpResult =
        manualResult(joinPath(parentRel, name)) {
            requireNotNull(manual).createFile(scopeId, parentRel, name)
            false
        }

    /** Creates a directory [name] under [parentRel] (inside a user region). Refuses an existing path. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // I/O failure maps to a fail-closed FileOpResult
    @Synchronized
    fun makeDirectory(
        scopeId: String,
        parentRel: String,
        name: String,
    ): FileOpResult {
        if (manual != null) {
            return manualResult(joinPath(parentRel, name)) {
                manual.mkdir(scopeId, parentRel, name)
                false
            }
        }
        if (isSaf(scopeId)) return FileOpResult.Error(loc(R.string.files_saf_read_only))
        val rel = joinPath(parentRel, name)
        val region = WorkspaceLayout.regionOf(rel)
        return try {
            store.mkdir(FileScopePath(scopeId, rel), region)
            FileOpResult.Ok(rel, overwritten = false)
        } catch (e: FileAlreadyExistsException) {
            FileOpResult.Conflict
        } catch (e: Exception) {
            FileOpResult.Error(loc(R.string.files_error_mkdir_failed))
        }
    }

    /**
     * A non-conflicting sibling of [baseRel] in the same directory: `name (1).ext`, `name (2).ext`,
     * … the "重命名" conflict policy's auto-suffix.
     */
    @Synchronized
    fun nextAvailableName(
        scopeId: String,
        baseRel: String,
    ): String {
        val dir = baseRel.substringBeforeLast('/', "")
        val name = baseRel.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val candidate = joinPath(dir, "$stem ($i)$ext")
            if (!(
                    manual?.exists(
                        scopeId,
                        candidate,
                    ) ?: store.stat(FileScopePath(scopeId, candidate)).exists
                )
            ) {
                return candidate
            }
            i++
        }
    }

    private val directoryTrash = ManualWorkspaceTrash(roots, workspaceScopeId)

    // --- Trash (删除到回收站 / 恢复 / 永久删除 / 清空) ---

    /** Moves the regular file at [relativePath] into the scope's trash (restorable). */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // I/O failure maps to a fail-closed FileOpResult
    @Synchronized
    fun trash(
        scopeId: String,
        relativePath: String,
        shouldCancel: () -> Boolean = { false },
    ): FileOpResult {
        if (isSaf(scopeId) && !store.supportsRecoverableTrash(scopeId)) {
            return FileOpResult.Error(loc(R.string.files_saf_read_only))
        }
        val recoverable = scopeId == workspaceScopeId || scopeId.startsWith("ws-") || isSaf(scopeId)
        if (!recoverable && manual != null) {
            return manualResult(relativePath) {
                manual.delete(scopeId, relativePath, shouldCancel)
                false
            }
        }
        val fsp = FileScopePath(scopeId, relativePath)
        return try {
            if (shouldCancel()) return FileOpResult.Error(loc(SharedR.string.common_cancel))
            if (scopeId == workspaceScopeId && directoryTrash.isDirectory(relativePath)) {
                directoryTrash.trash(relativePath)
                return FileOpResult.Ok(relativePath, false)
            }
            store.moveToTrash(fsp)
            FileOpResult.Ok(relativePath, overwritten = false)
        } catch (e: FileNotFoundException) {
            FileOpResult.NotFound(loc(R.string.files_error_file_missing))
        } catch (e: Exception) {
            FileOpResult.Error(e.message ?: loc(R.string.files_error_trash_failed))
        }
    }

    data class TrashIdentity(
        val entryName: String,
        val originalRelativePath: String,
    )

    data class TrashEntryView(
        val identity: TrashIdentity,
        val sizeBytes: Long?,
        val isDirectory: Boolean = false,
    ) {
        val entryName get() = identity.entryName
        val originalRelativePath get() = identity.originalRelativePath
    }

    data class TrashPage(
        val entries: List<TrashEntryView>,
        val hasNext: Boolean,
    )

    private val trashOps =
        FileManagerTrash(store, workspaceScopeId, directoryTrash, strings) { scopeId, writing ->
            scopeId == workspaceScopeId ||
                workspaceSources().any {
                    it.scopeId == scopeId && it.available && (!writing || it.supportsMutation)
                }
        }

    fun trashSnapshot(
        scopeId: String,
        checkpoint: () -> Unit = {},
    ): List<TrashIdentity> = trashOps.snapshot(scopeId, checkpoint)

    fun trashPage(
        scopeId: String,
        page: Int,
        checkpoint: () -> Unit = {},
    ): TrashPage = trashOps.page(scopeId, page, checkpoint)

    @Synchronized
    fun restore(
        scopeId: String,
        entryName: String,
    ): FileOpResult = trashOps.restore(scopeId, entryName)

    @Synchronized
    fun purge(
        scopeId: String,
        entryName: String,
    ): FileOpResult = trashOps.purge(scopeId, entryName)

    // --- Batch (多选) with a conflict policy + partial-failure list ---

    internal fun supportsTransferPair(
        source: String,
        target: String,
    ): Boolean =
        source == target || (
            manual != null &&
                (source == workspaceScopeId || SharedStorageAccess.isScope(source) || isSaf(source)) &&
                (target == workspaceScopeId || SharedStorageAccess.isScope(target) || isSaf(target)) &&
                !(isSaf(source) && isSaf(target))
        )

    // A SAF grant and all-files access can refer to the same physical directory.
    private fun validateTransferPair(
        source: FileScopePath,
        target: FileScopePath,
    ) {
        if (source.scopeId == target.scopeId) return
        require(supportsTransferPair(source.scopeId, target.scopeId))
        // The default workspace is app-private and separate from Android shared storage.
        if (source.scopeId == workspaceScopeId || target.scopeId == workspaceScopeId) return

        fun resolve(path: FileScopePath): java.nio.file.Path {
            val parent = path.parent
            val local =
                if (isSaf(path.scopeId)) {
                    FileScopePath.fromModelReference(requireNotNull(localPathAlternative(parent.toModelReference())))
                } else {
                    parent
                }
            return resolveFileScopePath(local, roots).toRealPath().resolve(path.name)
        }
        val from = resolve(source)
        val to = resolve(target)
        require(!from.startsWith(to) && !to.startsWith(from)) { "Source and destination overlap" }
        require(
            !java.nio.file.Files
                .exists(to) ||
                !java.nio.file.Files
                    .isSameFile(from, to),
        ) {
            "Source and destination are the same file"
        }
    }

    @Synchronized
    internal fun inspectBatchOverwrites(
        scopeId: String,
        sources: List<String>,
        destination: String,
        targetScopeId: String = scopeId,
    ): Map<String, ManualOverwrite> =
        buildMap {
            val operations = requireNotNull(manual)
            sources.forEach { source ->
                val target = joinPath(destination, source.substringAfterLast('/'))
                validateTransferPair(FileScopePath(scopeId, source), FileScopePath(targetScopeId, target))
                operations.inspectOverwrite(scopeId, source, target, targetScopeId)?.let { put(source, it) }
            }
        }

    @Synchronized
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
    ): BatchResult =
        FileManagerBatchOperations(this) { loc(it) }
            .batchMoveOrCopy(
                scopeId,
                sources,
                destinationDir,
                policy,
                move,
                progress,
                shouldCancel,
                confirmedOverwrites,
                targetScopeId,
            )

    @Synchronized
    fun batchTrash(
        scopeId: String,
        relativePaths: List<String>,
        progress: (Int, Int) -> Unit = { _, _ -> },
        shouldCancel: () -> Boolean = { false },
    ): BatchResult =
        FileManagerBatchOperations(this) { loc(it) }
            .batchTrash(scopeId, relativePaths, progress, shouldCancel)

    /** One batched item's outcome. [detail] is the destination (on success/rename) or the reason. */
    data class BatchItem(
        val sourceRelativePath: String,
        val outcome: Outcome,
        val detail: String,
    ) {
        enum class Outcome { SUCCEEDED, RENAMED, SKIPPED, FAILED }
    }

    data class BatchResult(
        val items: List<BatchItem>,
    ) {
        val succeeded: List<BatchItem> get() =
            items.filter { it.outcome == BatchItem.Outcome.SUCCEEDED || it.outcome == BatchItem.Outcome.RENAMED }

        /** The 部分失败清单: skipped (conflict) + failed items. */
        val failures: List<BatchItem> get() =
            items.filter { it.outcome == BatchItem.Outcome.SKIPPED || it.outcome == BatchItem.Outcome.FAILED }
    }

    private fun joinPath(
        dir: String,
        name: String,
    ): String = if (dir.isEmpty()) name else "$dir/$name"

    companion object {
        const val VIEWER_TEXT_BYTES = 1024L * 1024
        const val VIEWER_IMAGE_BYTES = 8L * 1024 * 1024
        const val ROOT_SCOPE_ID = "root"
        const val MAX_LIST_ENTRIES = 500
        private const val MAX_SEARCH_DIRECTORIES = 128
        const val DEFAULT_PREVIEW_BYTES = 64L * 1024
        const val MAX_IMAGE_PREVIEW_BYTES = 4L * 1024 * 1024
        const val MAX_HASH_BYTES = 64L * 1024 * 1024

        // The SAF read backend's single-read cap (HXA-057): SAF documents are streamed in bounded
        // windows, so previews/mime/hash read at most this many bytes (a larger SAF file is
        // previewed as a prefix and its hash omitted, exactly as a too-large workspace file).
        const val SAF_READ_CAP = 8L * 1024 * 1024

        // App-private staging cap for the SAF share action (HXA-057): a SAF document larger than
        // this is not share-staged (fail closed) — sharing an arbitrarily large external file to an
        // app-private cache would be unbounded.
        const val SAF_SHARE_CAP = 512L * 1024 * 1024
    }
}

/** The access source a browsable entry belongs to (HXA-046: 显示当前访问来源). */
enum class FileSourceKind {
    WORKSPACE,
    ALL_FILES,
    SAF,
    ROOT,
}

/**
 * A browsable source shown in the file manager's source selector. [supportsMutation] is false for
 * all-files roots in this milestone (their layout is not a workspace region), so the UI hides
 * rename/copy/move/trash for them but keeps browse/sort/preview/share.
 */
data class FileSource(
    val scopeId: String,
    val displayName: String,
    val kind: FileSourceKind,
    val supportsMutation: Boolean,
    val workspaceBackend: String? = null,
    val available: Boolean = true,
    val cleanupEligible: Boolean = false,
    val ownerSessionId: String? = null,
    val registeredRoot: FileScopePath? = null,
)

/** File-list sort keys (HXA-046: 名称/时间/大小排序). */
enum class SortKey {
    NAME,
    TIME,
    SIZE,
    TYPE,
}

/**
 * Conflict policy for copy/move/rename (HXA-046: 询问/跳过/重命名/覆盖). [ASK] is the default and
 * is NEVER an implicit overwrite — it surfaces the conflict to the user.
 */
enum class ConflictPolicy {
    ASK,
    SKIP,
    RENAME,
    OVERWRITE,
}

internal data class WorkspaceDirectoryChoices(
    val sources: List<FileSource>,
    val entries: List<FileManagerService.FileEntry>,
    val access: WorkspaceAccessReport?,
    val localAlternative: String?,
    val truncated: Boolean = false,
    val location: String? = null,
)

internal data class FileViewerContent(
    val info: FileManagerService.FileMeta,
    val text: String? = null,
    val imageBytes: ByteArray? = null,
    val textPageCount: Long = 1,
    val imageTooLarge: Boolean = false,
)
