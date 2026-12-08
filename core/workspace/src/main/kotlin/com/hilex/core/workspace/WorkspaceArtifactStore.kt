package com.hilex.core.workspace

import java.io.FileNotFoundException
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID

/**
 * The single production facade for workspace file persistence (HXA-041).
 *
 * Responsibilities, all fail-closed:
 * - directory layout creation ([WorkspaceLayout]);
 * - atomic publish: temp write + fsync + atomic replace ([AtomicFileWriter]);
 * - 前置 hash: a guarded write only proceeds when the current target hash matches;
 * - quota: aggregate usage checked before admit and re-checked after publish;
 * - bounded content probing ([ContentProbe]);
 * - artifact registration ([ArtifactRecord]) in a caller-supplied [ArtifactSink], which is the
 *   seam where the Room `artifacts` table (doc 02 §8) is plugged in. The file is written and
 *   hashed *before* the sink is invoked, matching "产物先写文件并计算哈希，再插入 artifacts".
 *
 * The store resolves [FileScopePath] to real paths through [resolveFileScopePath] (the HXA-040
 * boundary) — a model reference can never smuggle a path out of the scope, and the real path is
 * never handed back to the model.
 */
@Suppress("TooManyFunctions") // one small method per file operation; the store is the HXA-041 facade
class WorkspaceArtifactStore(
    private val rootResolver: ScopeRootResolver,
    private val quotaPolicy: WorkspaceQuotaPolicy = WorkspaceQuotaPolicy.default,
    private val linkPolicy: LinkPolicy = LinkPolicy.REJECT_SYMLINKS,
    private val documentBackend: (String) -> WorkspaceFileBackend? = { null },
    private val metadataRoot: (String) -> Path? = { null },
    private val externalScope: (String) -> Boolean = { false },
    private val deleteMovedSource: (Path) -> Unit = { Files.delete(it) },
    private val atomicCreate: (Path, Path) -> Unit = ::linkNew,
    private val checkWriteAccess: (String) -> Unit = {},
) {
    /**
     * A registered artifact (doc 02 §8 `artifacts` row shape: id, relativePath, mediaType, size,
     * sha256). [scopeId] is the REAL scope the file lives in (the record carries it so a
     * registration sink can build the full `scope:` reference instead of assuming a fixed scope);
     * [relativePath] stays scope-relative. [sessionId] is supplied by the caller at
     * registration; [turnId] is the turn that wrote the file when the caller has one (tool
     * writes), null otherwise (pre-v15 rows and registrations without turn context keep NULL in
     * the DB).
     */
    data class ArtifactRecord(
        val id: String,
        val scopeId: String,
        val relativePath: String,
        val mediaType: String,
        val sizeBytes: Long,
        val sha256: String,
        val turnId: String? = null,
        val purpose: String = "OUTPUT",
    )

    /**
     * Receives artifact registrations. Implementations (the Room-backed repository) insert the
     * row; a failing sink must leave the file on disk (the file is the source of truth and the
     * registration is retryable — see doc 02 §9.2).
     */
    fun interface ArtifactSink {
        fun register(
            sessionId: String,
            record: ArtifactRecord,
        )
    }

    /**
     * Creates any missing layout directories under a managed scope root (input/, work/, output/,
     * .helix/, .helix/trash/, .helix/executions/). Idempotent.
     * @throws ScopeNotAvailable when the scope cannot be resolved.
     * @throws PathResolutionError on a forbidden symlink or escaping segment.
     */
    fun ensureLayout(scope: String) {
        if (!hasManagedLayout(scope)) return
        val root = resolve(scope)
        val targets =
            listOf(
                WorkspaceLayout.INPUT,
                WorkspaceLayout.WORK,
                WorkspaceLayout.OUTPUT,
                WorkspaceLayout.HELIX,
                WorkspaceLayout.TRASH,
                WorkspaceLayout.EXECUTIONS,
            )
        for (region in targets) {
            val dir = PathResolution.join(root, region)
            if (!Files.exists(dir)) {
                Files.createDirectories(dir)
            } else {
                require(Files.isDirectory(dir)) { "layout entry $region is not a directory" }
            }
        }
        // A pre-existing metadata.json is preserved; a missing one is created atomically.
        val metadata = PathResolution.join(root, WorkspaceLayout.METADATA)
        if (!Files.exists(metadata)) {
            AtomicFileWriter.writeAtomic(metadata, "{}".toByteArray())
        }
    }

    /**
     * Writes [bytes] to [path] under the scope quota and optional 前置 hash, then
     * probes and registers the artifact.
     *
     * Order (fail-closed at every step): scope resolve → path containment → layout region check →
     * quota pre-check (the admission point; no temp is created on rejection) → temp
     * write + fsync → publish under the requested hash or create-only condition → content probe → [sink].register.
     *
     * The quota is a *pre-admission* check and, for a serialized writer, a hard guarantee (see
     * [WorkspaceQuota]): after `usageBefore + bytes ≤ max` the atomic replace yields
     * `usageAfter = usageBefore − oldBytes + bytes ≤ usageBefore + bytes ≤ max`, so a single
     * well-ordered writer can never overshoot. The `usageBytesAfter` reported by the outcome is
     * that figure, surfaced for the UI. A *concurrent* writer in a different session (doc §12
     * serializes writes per session, not across sessions) can push the total over the cap; that
     * is detected by the *next* write's pre-check, which then refuses. There is no rollback after
     * the atomic replace — the file is durably published by then, and deleting it to "un-overflow"
     * would discard a successful write, so overshoot under concurrency is reported, never reverted.
     *
     * @param path the model reference (scope:...) of the destination.
     * @param region one of [WorkspaceLayout.regions]; the destination must stay inside it so a
     *   tool can never write into `.helix/` internals or outside the layout.
     * @param expectedPreviousSha256 前置 hash; non-null requires the current file to match.
     * @param sessionId owning session for the artifact row (may be null to register as orphan).
     * @return the published [ContentProbe.Result] plus the final [ArtifactRecord].
     */
    @Suppress("LongParameterList") // each parameter is a distinct, documented safety input
    fun writeArtifact(
        path: FileScopePath,
        bytes: ByteArray,
        region: String,
        expectedPreviousSha256: String? = null,
        sessionId: String? = null,
        sink: ArtifactSink? = null,
        turnId: String? = null,
        purpose: String = "OUTPUT",
        createOnly: Boolean = false,
        beforeReplace: (() -> Unit)? = null,
    ): WriteOutcome {
        checkWriteAccess(path.scopeId)
        require(WorkspaceLayout.isRegion(region)) { "destination region must be one of ${WorkspaceLayout.regions}" }
        require(WorkspaceLayout.regionOf(path.relativePath) == region) {
            "destination must stay inside the $region region"
        }
        require(beforeReplace == null || expectedPreviousSha256 != null)
        require(!createOnly || expectedPreviousSha256 == null)
        documents(path)?.let { backend ->
            val outcome = backend.write(path, bytes, expectedPreviousSha256, turnId, createOnly, beforeReplace)
            if (sink != null && sessionId != null) sink.register(sessionId, outcome.record.copy(purpose = purpose))
            return outcome
        }
        val root = privateMetadata(path) ?: resolve(path.scopeId)
        val target = resolveContained(path, root)

        // Quota admission before touching the disk (fail-closed; no temp is created on rejection).
        if (!externalScope(
                path.scopeId,
            )
        ) {
            WorkspaceQuota.ensureRoom(root, bytes.size.toLong(), quotaPolicy.maxWorkspaceBytes)
        }

        val writtenHash =
            AtomicFileWriter.writeAtomic(target, bytes, expectedPreviousSha256, createOnly) {
                (rootResolver as? PublicationCheckedRoot)?.validatePublication(path, bytes)
                beforeReplace?.invoke()
            }

        // Guarded replacement callers require a readback receipt, as on the document backend.
        if (beforeReplace !=
            null
        ) {
            check(AtomicFileWriter.sha256Hex(target) == writtenHash) { "Replacement not verified" }
        }

        // Post-publish usage: under a serialized writer this is provably ≤ the cap (see the
        // class KDoc); it is the figure the UI shows and the next pre-check re-reads. It is
        // reported, not asserted, because a cross-session concurrent writer can only push it over
        // the cap (reverted would discard this successful write).
        val usageAfter = usageBytes(path.scopeId)
        val probe = ContentProbe.probe(target)
        val record =
            ArtifactRecord(
                id = newArtifactId(),
                scopeId = path.scopeId,
                relativePath = path.relativePath,
                mediaType = probe.mimeType,
                sizeBytes = probe.sizeBytes,
                sha256 = writtenHash,
                turnId = turnId,
                purpose = purpose,
            )
        if (sink != null && sessionId != null) {
            sink.register(sessionId, record)
        }
        return WriteOutcome(record, probe, usageAfter)
    }

    /**
     * Streams a file into [path] atomically under the scope quota, without ever holding it whole
     * in memory (the streaming counterpart to [writeArtifact] for sources whose full bytes would
     * OOM a read — e.g. a network download up to the size policy).
     *
     * [sourceInto] receives an open, cap-and-digest-wrapped stream and copies into it in chunks;
     * it must write but NOT close it (the writer performs the fsync, close and atomic rename). The
     * wrapping stream throws [AbandonedWrite.LimitExceeded] the moment cumulative bytes would
     * exceed [maxBytes], so a server under-reporting its size can still not blow the cap — on that
     * (or any) failure the temp is deleted and nothing is published. The SHA-256 is accumulated on
     * the way, so the published file is hashed exactly once.
     *
     * Order (fail-closed, as [writeArtifact]): scope resolve → path containment → region check →
     * quota pre-admission (no temp on rejection) → temp write + fsync + atomic replace → probe →
     * [sink].register. The quota is pre-admitted for [expectedBytes] when it is positive, else for
     * the [maxBytes] worst case (an undeclared length).
     *
     * @param path the model reference (scope:...) of the destination.
     * @param region one of [WorkspaceLayout.regions]; the destination must stay inside it.
     * @param beforeAtomicCreate when supplied, check immediately before exclusive atomic publication;
     * fail instead of overwriting or falling back to a non-atomic copy.
     * @param expectedBytes the caller's declared byte count, or -1 when undeclared (quota input).
     * @param maxBytes the hard streaming cap; a write past it is abandoned, never published.
     * @param sessionId owning session for the artifact row (may be null to register as orphan).
     * @throws QuotaExceeded when the scope cannot admit the bytes.
     * @throws AbandonedWrite when [sourceInto] abandoned the write (cancel or cap).
     */
    @Suppress("LongParameterList") // each parameter is a distinct, documented safety input
    fun writeArtifactStream(
        path: FileScopePath,
        region: String,
        expectedBytes: Long,
        maxBytes: Long,
        sessionId: String? = null,
        sink: ArtifactSink? = null,
        turnId: String? = null,
        beforeAtomicCreate: (() -> Unit)? = null,
        sourceInto: (OutputStream) -> Unit,
    ): WriteOutcome {
        checkWriteAccess(path.scopeId)
        require(WorkspaceLayout.isRegion(region)) { "destination region must be one of ${WorkspaceLayout.regions}" }
        require(WorkspaceLayout.regionOf(path.relativePath) == region) {
            "destination must stay inside the $region region"
        }
        require(maxBytes > 0) { "maxBytes must be positive" }
        val root = privateMetadata(path) ?: resolve(path.scopeId)
        val target = resolveContained(path, root)

        // Quota admission before touching the disk (fail-closed; no temp is created on rejection).
        val preAdmit = if (expectedBytes > 0) expectedBytes else maxBytes
        if (!externalScope(path.scopeId)) WorkspaceQuota.ensureRoom(root, preAdmit, quotaPolicy.maxWorkspaceBytes)

        val digest = MessageDigest.getInstance("SHA-256")
        AtomicFileWriter.writeAtomicStream(
            target,
            createOnly = beforeAtomicCreate != null,
            beforeAtomicCreate = beforeAtomicCreate,
            atomicCreate = atomicCreate,
        ) { out -> sourceInto(CappedDigestOutputStream(out, digest, maxBytes)) }
        val writtenHash = digest.digest().joinToString("") { "%02x".format(it) }

        val usageAfter = usageBytes(path.scopeId)
        val probe = ContentProbe.probe(target)
        val record =
            ArtifactRecord(
                id = newArtifactId(),
                scopeId = path.scopeId,
                relativePath = path.relativePath,
                mediaType = probe.mimeType,
                sizeBytes = probe.sizeBytes,
                sha256 = writtenHash,
                turnId = turnId,
            )
        if (sink != null && sessionId != null) {
            sink.register(sessionId, record)
        }
        return WriteOutcome(record, probe, usageAfter)
    }

    /**
     * Reads [path] with containment and a 32 MiB whole-file limit. Larger files use [readWindow].
     * @throws IOException on read failure.
     */
    @Suppress("ReturnCount") // Backend dispatch and missing-file behavior precede the bounded local read.
    fun readAll(path: FileScopePath): ByteArray {
        documents(path)?.let { return it.readAll(path) }
        val root = privateMetadata(path) ?: resolve(path.scopeId)
        val target = resolveContained(path, root)
        if (!Files.exists(target) || !Files.isRegularFile(target)) return ByteArray(0)
        return Files.newInputStream(target).use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(count > 0 && output.size() + count <= DocumentWorkspaceOperations.MAX_BYTES) {
                    "File exceeds bounded whole-file read limit; use readWindow"
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    /** Validate an existing writable user file without opening it for mutation. */
    fun requireWritableOriginal(path: FileScopePath): String {
        val region = requireNotNull(WorkspaceLayout.regionOf(path.relativePath))
        checkWriteAccess(path.scopeId)
        val backend = documentBackend(path.scopeId)
        if (backend != null) {
            backend.validateMutation(path.relativePath)
            val stat = requireNotNull(backend.stat(path.relativePath))
            require(!stat.directory && stat.supportsWrite)
        } else {
            val target = resolveContained(path, resolve(path.scopeId))
            require(Files.isRegularFile(target) && Files.isWritable(target))
        }
        return region
    }

    /** Verified scope resolution for streaming artifact registration; the caller owns closing. */
    fun openRead(path: FileScopePath): java.io.InputStream {
        if (privateMetadata(path) == null) documentBackend(path.scopeId)?.let { return it.read(path.relativePath) }
        val root = privateMetadata(path) ?: resolve(path.scopeId)
        return Files.newInputStream(resolveContained(path, root))
    }

    /**
     * Bounded, containment-enforced read of a window of [path] (HXA-042 `read`). Delegates the
     * offset/maxBytes/encoding/EOF semantics to [ReadWindow.read] after proving the path stays
     * inside the scope. A missing or non-regular file is a fail-closed [IOException]; an offset
     * past the end is a stable terminal window (see [ReadWindow]).
     * @throws ScopeNotAvailable when the scope cannot be resolved.
     * @throws PathResolutionError on a forbidden symlink or escaping segment.
     * @throws IOException when the target exists but is not a readable regular file.
     */
    fun readWindow(
        path: FileScopePath,
        offset: Long,
        maxBytes: Long,
        includeSha256: Boolean = false,
        checkpoint: () -> Unit = {},
    ): ReadWindow {
        documents(path)?.let { return it.readWindow(path, offset, maxBytes, includeSha256, checkpoint) }
        val root = privateMetadata(path) ?: resolve(path.scopeId)
        val target = resolveContained(path, root)
        if (!Files.exists(target) || !Files.isRegularFile(target)) {
            throw java.io.FileNotFoundException("not a regular file: ${path.toModelReference()}")
        }
        return ReadWindow.read(target, offset, maxBytes, includeSha256, checkpoint)
    }

    /**
     * Probes [path] without reading the full file (bounded prefix). A missing path is reported,
     * not thrown.
     */
    fun probe(path: FileScopePath): ContentProbe.Result {
        documents(path)?.let { return it.probe(path) }
        val root = privateMetadata(path) ?: resolve(path.scopeId)
        val target = resolveContained(path, root)
        return ContentProbe.probe(target)
    }

    /** Managed quota usage, or -1 when the external provider/volume has no workspace quota. */
    fun usageBytes(scope: String): Long = if (hasManagedLayout(scope)) WorkspaceQuota.usageBytes(resolve(scope)) else -1

    private fun hasManagedLayout(scope: String): Boolean = !externalScope(scope) && documentBackend(scope) == null

    /** Reclaims temps inside managed storage. External resources only have app-private metadata to reclaim. */
    fun reclaimTempFiles(scope: String): Int {
        val root = if (hasManagedLayout(scope)) resolve(scope) else metadataRoot(scope) ?: return 0
        return AtomicFileWriter.cleanupRecursively(root)
    }

    /**
     * Stat metadata for [path] (HXA-042 `files_stat`). Bounded and existence-agnostic: a missing
     * path is reported (exists=false, size -1), not thrown. The regular/symlink flags are read
     * without following links ([LinkOption.NOFOLLOW_LINKS]) so a symlinked file is reported as a
     * symlink, not as its target. Only containment is enforced here — reads are region-agnostic.
     * @throws ScopeNotAvailable when the scope cannot be resolved.
     * @throws PathResolutionError on a forbidden symlink or escaping segment.
     */
    @Suppress("ReturnCount") // Backend dispatch and absent metadata are independent early exits.
    fun stat(path: FileScopePath): StatInfo {
        documents(path)?.let { return it.stat(path) }
        val root = privateMetadata(path) ?: resolve(path.scopeId)
        if (!Files.exists(root)) return StatInfo(false, -1L, false, false, false, -1L)
        val target = resolveContained(path, root)
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return StatInfo(false, -1L, false, false, false, -1L)
        }
        val attrs: BasicFileAttributes =
            Files.readAttributes(
                target,
                BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS,
            )
        return StatInfo(
            true,
            attrs.size(),
            attrs.isDirectory(),
            attrs.isRegularFile(),
            attrs.isSymbolicLink(),
            attrs.lastModifiedTime().toMillis(),
        )
    }

    /** Sorted, zero-based pages of immediate names. Concurrent edits can change later pages. */
    fun listDir(
        path: FileScopePath,
        maxEntries: Int,
        offset: Long = 0,
        checkpoint: () -> Unit = {},
    ): ListResult {
        require(maxEntries >= 0 && offset >= 0)
        checkpoint()
        documents(path)?.let { return it.list(path, maxEntries, offset, checkpoint) }
        val root = privateMetadata(path) ?: resolve(path.scopeId)
        val dir = resolveContained(path, root)
        if (!Files.isDirectory(dir)) throw FileNotFoundException("not a directory: ${path.toModelReference()}")
        return sortedDirectoryPage(dir, offset, maxEntries, checkpoint)
    }

    /**
     * Searches the files under a directory referenced by [base] for those whose names contain
     * [needle] as a case-insensitive substring (HXA-042 `files.search`). Returns matching
     * [FileScopePath]s relative to [base], at most [maxResults]. A match whose name cannot be a
     * legal [FileScopePath] (a control character or an over-long reference) is skipped, so one
     * such file never aborts the search. The walk is depth-first and
     * bounded by [maxScan] entries total and stops at the caps — a large tree is probed, not
     * exhausted. Symlinked directories are never followed, so the walk cannot leave [base].
     * @throws FileNotFoundException when [base] does not exist or is not a directory.
     * @throws ScopeNotAvailable when the scope cannot be resolved.
     * @throws PathResolutionError on a forbidden symlink or escaping segment (the [base] itself).
     */
    fun search(
        base: FileScopePath,
        needle: String,
        maxResults: Int,
        maxScan: Int,
    ): SearchResult {
        require(needle.isNotEmpty()) { "search needle must be non-empty" }
        require(maxResults in 1..MAX_SEARCH_RESULTS) { "maxResults must be 1..$MAX_SEARCH_RESULTS (got $maxResults)" }
        require(maxScan in 1..MAX_SEARCH_SCAN) { "maxScan must be 1..$MAX_SEARCH_SCAN (got $maxScan)" }
        documents(base.scopeId)?.let { return it.search(base, needle, maxResults, maxScan) }
        val root = resolve(base.scopeId)
        val baseDir = resolveContained(base, root)
        if (!Files.exists(baseDir) || !Files.isDirectory(baseDir)) {
            throw FileNotFoundException("not a directory: ${base.toModelReference()}")
        }
        val needleLower = needle.lowercase()
        // Relativize against baseDir (not the resolved root) so the result is correct even when
        // the scope root is itself a symlink (macOS /var -> /private/var): baseDir and the walked
        // paths come from the same starting object, so relativize is valid.
        val baseRel = base.relativePath.removeSuffix("/")
        val prefix = if (baseRel.isEmpty()) "" else "$baseRel/"
        return Files.walk(baseDir).use { stream ->
            boundedWalk(stream.iterator(), baseDir, base.scopeId, prefix, needleLower, maxResults, maxScan)
        }
    }

    /**
     * Creates a directory referenced by [path] (HXA-042 `files_mkdir`). Intermediate segments are
     * created as needed. Fails closed when the target already exists (a file or a directory) so an
     * accidental `mkdir` never clobbers content. [region], when non-null, must be a writable user
     * region that the path stays inside (the tool layer enforces this; the store enforces
     * containment regardless).
     * @throws FileAlreadyExistsException when the target exists.
     * @throws ScopeNotAvailable when the scope cannot be resolved.
     * @throws PathResolutionError on a forbidden symlink or escaping segment.
     */
    fun mkdir(
        path: FileScopePath,
        region: String?,
    ) {
        checkWriteAccess(path.scopeId)
        if (region != null) {
            require(WorkspaceLayout.isRegion(region)) { "region must be one of ${WorkspaceLayout.regions}" }
            require(WorkspaceLayout.regionOf(path.relativePath) == region) {
                "destination must stay inside the $region region"
            }
        }
        documents(path)?.let {
            it.mkdir(path)
            return
        }
        val root = privateMetadata(path) ?: resolve(path.scopeId)
        val target = resolveContained(path, root)
        if (Files.exists(target)) {
            throw java.nio.file.FileAlreadyExistsException(path.toModelReference())
        }
        Files.createDirectories(target)
    }

    /**
     * Copies the regular file at [src] to [dst] (HXA-043 `files_copy`). [dst] must stay inside
     * the user [region]; [src] is containment-enforced against its own scope root (the tool layer
     * decides whether [src] may come from a user region). The conflict policy is explicit: an
     * existing [dst] (file OR directory) is refused unless [overwrite] is set, and an
     * [overwrite] into a directory is refused regardless. Cross-scope copies are supported —
     * both scope roots are resolved independently.
     *
     * Order (fail-closed): region check → source resolve/containment → destination
     * resolve/containment → conflict pre-check → destination-scope quota pre-check (no temp on
     * rejection) → streaming copy + hash → atomic publish (the source is never held whole in
     * memory — a quota-sized file would OOM a full read). The source is never modified.
     * @throws FileNotFoundException when [src] does not exist or is not a regular file.
     * @throws FileAlreadyExistsException when [dst] exists and [overwrite] is false, or [dst]
     *   is a directory.
     * @throws WorkspaceQuota.QuotaExceeded when the destination scope cannot admit the bytes.
     */
    fun copyFile(
        src: FileScopePath,
        dst: FileScopePath,
        region: String,
        overwrite: Boolean,
    ): CopyMoveOutcome {
        checkWriteAccess(dst.scopeId)
        require(WorkspaceLayout.isRegion(region)) { "destination region must be one of ${WorkspaceLayout.regions}" }
        require(WorkspaceLayout.regionOf(dst.relativePath) == region) {
            "destination must stay inside the $region region"
        }
        if (documents(src.scopeId) != null || documents(dst.scopeId) != null) {
            return copyDocument(src, dst, region, overwrite)
        }
        val srcRoot = resolve(src.scopeId)
        val dstRoot = resolve(dst.scopeId)
        val source = resolveContained(src, srcRoot)
        if (!Files.exists(source) || !Files.isRegularFile(source)) {
            throw FileNotFoundException("source not found: ${src.toModelReference()}")
        }
        val target = resolveContained(dst, dstRoot)
        ensureWritableTarget(target, overwrite)
        val overwritten = Files.exists(target)
        val size = Files.size(source)
        val sha =
            if (overwritten && Files.isSameFile(source, target)) {
                AtomicFileWriter.sha256Hex(source)
            } else {
                if (!externalScope(dst.scopeId)) WorkspaceQuota.ensureRoom(dstRoot, size, quotaPolicy.maxWorkspaceBytes)
                streamCopyAndHash(source, target)
            }
        return CopyMoveOutcome(dst.relativePath, size, sha, usageBytes(dst.scopeId), overwritten)
    }

    private fun copyDocument(
        src: FileScopePath,
        dst: FileScopePath,
        region: String,
        overwrite: Boolean,
    ): CopyMoveOutcome {
        val before = stat(src)
        require(before.isRegularFile && before.sizeBytes in 0..DocumentWorkspaceOperations.MAX_BYTES.toLong())
        val target = stat(dst)
        if (target.exists &&
            (!overwrite || target.isDirectory)
        ) {
            throw java.nio.file.FileAlreadyExistsException(dst.toModelReference())
        }
        val bytes = readAll(src)
        val hash = DocumentWorkspaceOperations.sha256(bytes)
        if (DocumentWorkspaceOperations.sha256(readAll(src)) !=
            hash
        ) {
            throw PreconditionHashMismatch(hash, "source-changed")
        }
        val expected = if (target.exists) DocumentWorkspaceOperations.sha256(readAll(dst)) else null
        val outcome = writeArtifact(dst, bytes, region, expected)
        return CopyMoveOutcome(dst.relativePath, bytes.size.toLong(), hash, outcome.usageBytesAfter, target.exists)
    }

    /**
     * Moves the regular file at [src] to [dst] (HXA-043 `files_move`). Same conflict and region
     * rules as [copyFile]. A same-scope move is a single (preferred-atomic) rename — no quota
     * check is needed because the scope's aggregate usage can only shrink. A cross-scope move is
     * copy-then-delete and is NOT atomic: the destination is quota-checked and fully published
     * before the source is deleted. Any error after publication requires review of both paths;
     * an overwritten destination cannot safely be rolled back.
     * @throws FileNotFoundException when [src] does not exist or is not a regular file.
     * @throws FileAlreadyExistsException when [dst] exists and [overwrite] is false, or [dst]
     *   is a directory.
     * @throws WorkspaceQuota.QuotaExceeded for a cross-scope move the destination scope cannot
     *   admit (the source is left untouched).
     */
    @Suppress("SwallowedException", "ReturnCount", "TooGenericExceptionCaught")
    fun moveFile(
        src: FileScopePath,
        dst: FileScopePath,
        region: String,
        overwrite: Boolean,
    ): CopyMoveOutcome {
        checkWriteAccess(dst.scopeId)
        checkWriteAccess(src.scopeId)
        require(WorkspaceLayout.isRegion(region)) { "destination region must be one of ${WorkspaceLayout.regions}" }
        require(WorkspaceLayout.regionOf(dst.relativePath) == region) {
            "destination must stay inside the $region region"
        }
        if (documents(src.scopeId) != null || documents(dst.scopeId) != null) {
            return moveDocument(src, dst)
        }
        val srcRoot = resolve(src.scopeId)
        val dstRoot = resolve(dst.scopeId)
        val source = resolveContained(src, srcRoot)
        if (!Files.exists(source) || !Files.isRegularFile(source)) {
            throw FileNotFoundException("source not found: ${src.toModelReference()}")
        }
        val target = resolveContained(dst, dstRoot)
        ensureWritableTarget(target, overwrite)
        val overwritten = Files.exists(target)
        val size = Files.size(source)
        if (overwritten && Files.isSameFile(source, target)) {
            return CopyMoveOutcome(
                dst.relativePath,
                size,
                AtomicFileWriter.sha256Hex(source),
                usageBytes(dst.scopeId),
                true,
            )
        }
        if (srcRoot == dstRoot) {
            val sha = AtomicFileWriter.sha256Hex(source)
            if (overwritten) {
                try {
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (e: AtomicMoveNotSupportedException) {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
                }
            } else {
                try {
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
                } catch (e: AtomicMoveNotSupportedException) {
                    Files.move(source, target)
                }
            }
            return CopyMoveOutcome(dst.relativePath, size, sha, usageBytes(dst.scopeId), overwritten)
        }
        // Cross-scope: publish into the destination scope (quota-gated) before the source is
        // deleted, so the source can never be lost to an admission failure.
        if (!externalScope(dst.scopeId)) WorkspaceQuota.ensureRoom(dstRoot, size, quotaPolicy.maxWorkspaceBytes)
        val sha = streamCopyAndHash(source, target)
        // Publication cannot be rolled back safely: an overwritten destination is already gone.
        try {
            deleteMovedSource(source)
            check(!Files.exists(source)) { "Move source deletion not verified" }
            return CopyMoveOutcome(dst.relativePath, size, sha, usageBytes(dst.scopeId), overwritten)
        } catch (failure: Exception) {
            throw WorkspaceMutationUncertain(failure)
        }
    }

    @Suppress("TooGenericExceptionCaught") // Any provider error after rename can represent a partial effect.
    private fun moveDocument(src: FileScopePath, dst: FileScopePath): CopyMoveOutcome {
        val document =
            documentBackend(src.scopeId)
                ?: throw ScopeNotAvailable("Source does not support document rename")
        require(src.scopeId == dst.scopeId && src.parent == dst.parent && !stat(dst).exists) {
            "Document backend supports only a same-directory rename to an absent destination"
        }
        val bytes = readAll(src)
        val hash = DocumentWorkspaceOperations.sha256(bytes)
        try {
            document.rename(src.relativePath, dst.relativePath)
            check(!stat(src).exists && DocumentWorkspaceOperations.sha256(readAll(dst)) == hash)
        } catch (failure: Exception) {
            throw WorkspaceMutationUncertain(failure)
        }
        return CopyMoveOutcome(dst.relativePath, bytes.size.toLong(), hash, -1, false)
    }

    private val privacyOperations = WorkspacePrivacyOperations(::resolve, ::resolveContained, ::ensureLayout)

    private val trashOperations = WorkspaceTrashOperations(::resolve, ::resolveContained)

    /** Application lifecycle only: a closed, single-file attachment directory, kept recoverable. */
    fun retireAttachmentSnapshot(path: FileScopePath): TrashEntry = trashOperations.retireAttachment(path)

    fun supportsRecoverableTrash(scope: String): Boolean = metadataRoot(scope) != null

    fun moveToTrash(path: FileScopePath): TrashEntry {
        checkWriteAccess(path.scopeId)
        return backupTrash(path.scopeId)?.move(path) ?: trashOperations.moveToTrash(path)
    }

    fun restoreFromTrash(trashRef: FileScopePath): TrashRestoreOutcome {
        checkWriteAccess(trashRef.scopeId)
        return backupTrash(trashRef.scopeId)?.restore(trashRef) ?: trashOperations.restoreFromTrash(trashRef)
    }

    fun purgeTrashEntry(trashRef: FileScopePath): PurgeOutcome {
        deleteTrashEntry(trashRef)
        val usage =
            if (metadataRoot(trashRef.scopeId) == null) {
                WorkspaceQuota.usageBytes(resolve(trashRef.scopeId))
            } else {
                usageBytes(trashRef.scopeId)
            }
        return PurgeOutcome(trashRef.relativePath, usage)
    }

    /** Manual bulk deletion needs the item outcome, without recomputing workspace usage per item. */
    fun deleteTrashEntry(trashRef: FileScopePath) {
        checkWriteAccess(trashRef.scopeId)
        backupTrash(trashRef.scopeId)?.purge(trashRef) ?: trashOperations.purgeTrashEntry(trashRef)
    }

    fun deletePermanentlyForPrivacy(path: FileScopePath): Boolean = privacyOperations.deletePermanentlyForPrivacy(path)

    fun clearForPrivacy(scope: String) {
        require(hasManagedLayout(scope)) { "Privacy cleanup requires a managed workspace" }
        privacyOperations.clearForPrivacy(scope)
    }

    /** Fail-closed conflict pre-check for [copyFile]/[moveFile]: a directory is never a target. */
    private fun ensureWritableTarget(
        target: Path,
        overwrite: Boolean,
    ) {
        if (Files.isDirectory(target)) {
            throw java.nio.file.FileAlreadyExistsException("target is a directory")
        }
        if (Files.exists(target) && !overwrite) {
            throw java.nio.file.FileAlreadyExistsException("target already exists")
        }
    }

    private fun backupTrash(scope: String): WorkspaceBackupTrash? =
        metadataRoot(scope)?.let { metadata ->
            WorkspaceBackupTrash(metadata.resolve("trash"), this, delete = { path ->
                val backend = documentBackend(path.scopeId)
                if (backend !=
                    null
                ) {
                    backend.delete(path.relativePath)
                } else {
                    Files.delete(resolveContained(path, resolve(path.scopeId)))
                }
            }, create = { path ->
                val backend = documentBackend(path.scopeId)
                if (backend !=
                    null
                ) {
                    backend.create(path.relativePath, false)
                } else {
                    Files.createFile(resolveContained(path, resolve(path.scopeId)))
                }
            })
        }

    private fun privateMetadata(path: FileScopePath): Path? =
        if (path.relativePath == WorkspaceLayout.HELIX || path.relativePath.startsWith("${WorkspaceLayout.HELIX}/")) {
            metadataRoot(path.scopeId)
        } else {
            null
        }

    private fun documents(path: FileScopePath): DocumentWorkspaceOperations? =
        if (privateMetadata(path) == null) documents(path.scopeId) else null

    private fun documents(scope: String): DocumentWorkspaceOperations? =
        documentBackend(scope)?.let(::DocumentWorkspaceOperations)

    private fun resolve(scope: String): Path = rootResolver.resolveRoot(scope)

    private fun resolveContained(
        path: FileScopePath,
        root: Path,
    ): Path {
        val metadata = metadataRoot(path.scopeId)
        val internal =
            path.relativePath == WorkspaceLayout.HELIX || path.relativePath.startsWith("${WorkspaceLayout.HELIX}/")
        val base = if (metadata != null && internal) metadata else root
        val relative =
            if (metadata != null &&
                internal
            ) {
                path.relativePath.removePrefix(WorkspaceLayout.HELIX).trimStart('/')
            } else {
                path.relativePath
            }
        return PathResolution.resolveWithinRoot(base, PathResolution.join(base, relative), linkPolicy)
    }

    /**
     * Streams [source] into [target] through the writer's temp+fsync+rename path, hashing on the
     * way, so a quota-sized file is never held whole in memory (a full `readAllBytes` of a
     * 1 GiB file would OOM the process; the disk quota does not bound heap allocation).
     * Any failure deletes the temp and publishes nothing.
     * @return the SHA-256 (hex) of the bytes as written.
     */
    private fun streamCopyAndHash(
        source: Path,
        target: Path,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        AtomicFileWriter.writeAtomicStream(target) { out ->
            Files.newInputStream(source).use { input ->
                val buffer = ByteArray(COPY_CHUNK_SIZE)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * A streaming guard used by [writeArtifactStream]: forwards bytes to [delegate] while updating
     * [digest], and throws [AbandonedWrite.LimitExceeded] the instant cumulative writes would pass
     * [maxBytes]. The cap is enforced on every write (single byte or chunk), so it can never be
     * undershot by a chunk boundary. The underlying stream is closed by the atomic writer, not here.
     */
    private class CappedDigestOutputStream(
        delegate: OutputStream,
        private val digest: MessageDigest,
        private val maxBytes: Long,
    ) : FilterOutputStream(delegate) {
        private var written: Long = 0

        override fun write(b: Int) {
            checkUnderCap(1L)
            out.write(b)
            digest.update(b.toByte())
            written++
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            checkUnderCap(len.toLong())
            out.write(b, off, len)
            digest.update(b, off, len)
            written += len
        }

        private fun checkUnderCap(additional: Long) {
            if (written + additional > maxBytes) {
                throw AbandonedWrite.LimitExceeded()
            }
        }
    }

    private fun newArtifactId(): String = "art_" + UUID.randomUUID().toString().replace("-", "")

    companion object {
        /** Hard ceiling on `files.search` matches returned in one call. */
        const val MAX_SEARCH_RESULTS: Int = 512

        /** Hard ceiling on total entries walked by one `files.search` call. */
        const val MAX_SEARCH_SCAN: Int = 20_000

        /** Copy chunk for [streamCopyAndHash] (a whole file never sits in memory at once). */
        const val COPY_CHUNK_SIZE: Int = 64 * 1024

        /**
         * A trash entry name (HXA-043): `<13-digit epoch millis>-<8 hex>__<encoded original
         * relative path>`. The prefix is allocation metadata; the encoded suffix is reversible
         * ([decodeTrashPath]) so a restore needs no sidecar record.
         */
        val TRASH_ENTRY_NAME: Regex = Regex("""^(\d{13})-([0-9a-f]{8})__(.+)$""")
    }
}

/**
 * Bounded depth-first name walk used by [WorkspaceArtifactStore.search]: consumes [it] and stops
 * after [maxScan] entries or [maxResults] matches, whichever comes first. Reports
 * [SearchResult.truncated] when a cap stopped the walk while further entries (and possibly
 * matches) remain. The walked paths are relativized against [baseDir] by the caller's prefix; a
 * match whose name is not a legal [FileScopePath] is skipped so the search never aborts on it.
 */
private fun boundedWalk(
    it: Iterator<Path>,
    baseDir: Path,
    scopeId: String,
    prefix: String,
    needleLower: String,
    maxResults: Int,
    maxScan: Int,
): SearchResult {
    val matches = mutableListOf<FileScopePath>()
    var scanned = 0
    var truncated = false
    while (scanned < maxScan && it.hasNext()) {
        val p = it.next()
        scanned++
        val ref = candidateRef(p, baseDir, scopeId, prefix, needleLower)
        if (ref != null) {
            matches += ref
            if (matches.size >= maxResults) {
                truncated = true
                break
            }
        }
    }
    if (!truncated && it.hasNext()) truncated = true
    return SearchResult(matches, truncated)
}

/**
 * The [FileScopePath] for [p] when its name is a case-insensitive match for [needleLower], else
 * null. A match whose reference is not a legal [FileScopePath] (a C0/C1 control character in a
 * segment, or over the canonical length bound) is unaddressable and also reports null: it is
 * skipped so the remaining valid matches survive (fail-safe; the consumer scope never yields such
 * names, so this guards only a hostile all-files scope).
 */
@Suppress("SwallowedException") // an unaddressable match is skipped, not a bug
private fun candidateRef(
    p: Path,
    baseDir: Path,
    scopeId: String,
    prefix: String,
    needleLower: String,
): FileScopePath? {
    val isMatch = p != baseDir && p.fileName.toString().contains(needleLower, ignoreCase = true)
    if (!isMatch) return null
    return try {
        FileScopePath(scopeId, prefix + baseDir.relativize(p).joinToString("/"))
    } catch (e: IllegalArgumentException) {
        null
    }
}

/**
 * Outcome of [WorkspaceArtifactStore.stat] (HXA-042 `files_stat`). [mtimeEpochMillis] is the
 * last-modified time (epoch ms), or -1 when the path does not exist (HXA-046: the file manager's
 * time sort and the doc 09 `files_stat` mtime field).
 */
data class StatInfo(
    val exists: Boolean,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val isRegularFile: Boolean,
    val isSymlink: Boolean,
    val mtimeEpochMillis: Long,
)

/** One bounded page of [WorkspaceArtifactStore.listDir]. */
data class ListResult(
    val entries: List<String>,
    val truncated: Boolean,
)

/** Bounded matches from [WorkspaceArtifactStore.search] (HXA-042 `files.search`). */
data class SearchResult(
    val matches: List<FileScopePath>,
    val truncated: Boolean,
)

/** Outcome of a successful [WorkspaceArtifactStore.writeArtifact]. */
data class WriteOutcome(
    val record: WorkspaceArtifactStore.ArtifactRecord,
    val probe: ContentProbe.Result,
    val usageBytesAfter: Long,
)

/** Outcome of [WorkspaceArtifactStore.copyFile] / [moveFile] (HXA-043). */
data class CopyMoveOutcome(
    val destinationRelativePath: String,
    val sizeBytes: Long,
    val sha256: String,
    val usageBytesAfter: Long,
    val overwritten: Boolean,
)

/** A file moved into Helix trash (HXA-043): the original location is restorable. */
data class TrashEntry(
    val originalRelativePath: String,
    val trashName: String,
    val sizeBytes: Long,
    val sha256: String,
)

/** Outcome of [WorkspaceArtifactStore.restoreFromTrash] (HXA-043). */
data class TrashRestoreOutcome(
    val restoredRelativePath: String,
    val usageBytesAfter: Long,
)

/** Outcome of [WorkspaceArtifactStore.purgeTrashEntry] (HXA-043). */
data class PurgeOutcome(
    val purgedRelativePath: String,
    val usageBytesAfter: Long,
)
