package com.hilex.app.diagnostics

import com.hilex.core.workspace.AtomicFileWriter
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.PriorityQueue
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Owns only private diagnostic files. A JVM monitor plus an OS lock coordinates independent readers/writers. */
@Suppress("TooManyFunctions")
internal class DiagnosticArchive(
    private val root: Path,
    private val protectedOwners: () -> Set<String>?,
    private val now: () -> Long = System::currentTimeMillis,
    private val segmentBytes: Int = DiagnosticSegments.MAX_BYTES,
) {
    private val segments = DiagnosticSegments(root.resolve("records"), segmentBytes)
    private val configFile = root.resolve("config.json")
    private lateinit var config: DiagnosticArchiveConfig

    init {
        require(!Files.isSymbolicLink(root))
        Files.createDirectories(root)
        require(!Files.isSymbolicLink(segments.dir))
        Files.createDirectories(segments.dir)
    }

    fun configure(policy: DiagnosticRetention) =
        locked {
            save(config.copy(policy = policy))
            sweep(0)
            Unit
        }

    fun clean() =
        locked {
            sweep(0)
            Unit
        }

    fun clear(filter: DiagnosticFilter): Int =
        locked {
            val owners = checkNotNull(protectedOwners()) { "DIAGNOSTIC_PROTECTION_UNKNOWN" }
            segmentPaths(filter).sumOf { path ->
                segments.visit(path, {}) { record, _ -> filter.matches(record) && !protected(record, owners) }
            }
        }

    fun pin(
        id: String,
        pinned: Boolean,
    ) = locked {
        val key = requireNotNull(find(id)).protectionKey
        save(config.copy(pinned = if (pinned) config.pinned + key else config.pinned - key))
    }

    fun append(
        kind: DiagnosticKind,
        event: String,
        body: String,
        owner: String? = null,
        observedAt: Long? = null,
        sequence: Long? = null,
        context: DiagnosticContext = DiagnosticContext(),
    ): Boolean = appendBatch(listOf(observe(kind, event, body, owner, observedAt ?: now(), sequence, context))) == 1

    fun appendBatch(records: List<DiagnosticRecord>): Int =
        locked {
            val encoded = records.mapNotNull { record -> encode(record)?.let { record to it } }
            val incoming = encoded.sumOf { it.second.size.toLong() }
            var used = diskBytes()
            if (used + incoming >= config.policy.budgetBytes * 8 / 10 || now() - config.lastSweep >= DIAGNOSTIC_DAY) {
                val failures = encoded.mapNotNull { (record, _) -> record.failureOwner() }.toSet()
                sweep(incoming, failures)
                used = diskBytes()
            }
            val written = writeGroups(encoded, used)
            if (written < records.size) save(config.copy(dropped = config.dropped + records.size - written))
            written
        }

    private fun encode(record: DiagnosticRecord): ByteArray? {
        if (record.body.toByteArray().size > MAX_BODY_BYTES) return null
        return (DiagnosticArchiveCodec.record(record) + "\n").toByteArray().takeIf {
            it.size <= segmentBytes && it.size - 1 <= DiagnosticSegments.MAX_LINE_BYTES
        }
    }

    private fun writeGroups(
        encoded: List<Pair<DiagnosticRecord, ByteArray>>,
        initialUsage: Long,
    ): Int {
        var used = initialUsage
        var written = 0
        var groupDay = -1L
        val group = java.io.ByteArrayOutputStream()
        val rows = mutableListOf<DiagnosticRecord>()

        fun flush() {
            if (rows.isNotEmpty()) {
                val reserve = DiagnosticSegmentLookup.MAX_BYTES
                val allowIndex = used + reserve <= config.policy.budgetBytes
                segments.append(rows, group.toByteArray(), allowIndex)
                if (allowIndex) used += reserve // conservative until the next batch remeasures disk usage
            }
            group.reset()
            rows.clear()
        }
        for ((record, bytes) in encoded) {
            val day = record.createdAt / DIAGNOSTIC_DAY
            val producerChanged = rows.isNotEmpty() && rows.first().processInstance != record.processInstance
            if (group.size() + bytes.size > segmentBytes || day != groupDay || producerChanged) {
                flush()
            }
            if (used + bytes.size > config.policy.budgetBytes) continue
            groupDay = day
            rows += record
            group.write(bytes)
            used += bytes.size
            written++
        }
        flush()
        return written
    }

    fun sessionActivity(checkpoint: () -> Unit): RetainedSessionActivity =
        locked(policyRequired = false) {
            val latest = mutableMapOf<String, Long>()
            var incomplete = false
            checkpoint()
            scan(DiagnosticFilter(), { incomplete = true }) { record, _ ->
                checkpoint()
                record.context.sessionId?.let { id ->
                    latest[id] = maxOf(latest[id] ?: record.createdAt, record.createdAt)
                }
            }
            RetainedSessionActivity(latest, incomplete)
        }

    fun query(
        filter: DiagnosticFilter = DiagnosticFilter(),
        cursor: DiagnosticCursor? = null,
        limit: Int = 100,
        checkpoint: () -> Unit = {
        },
    ): DiagnosticPage =
        locked(policyRequired = false) {
            require(limit in 1..500)
            val display = filter.owner?.startsWith("display-") == true
            val order = if (display) DISPLAY_ORDER else ORDER
            val result = PriorityQueue(limit + 1, order.reversed())
            val gaps = mutableListOf<DiagnosticGap>()
            var more = false
            checkpoint()
            val plans =
                candidates(filter, {
                    checkpoint()
                    gaps.add(it)
                }, checkpoint)
                    .sortedByDescending { it.latest }
            val allowance = rebuildAllowance(plans)
            for (plan in plans) {
                if (!display && more && plan.latest < result.element().observedAt) break
                readCandidate(plan, {
                    checkpoint()
                    gaps.add(it)
                }, allowance) { record ->
                    checkpoint()
                    if (filter.matches(record) && record.follows(cursor, display)) {
                        result.add(record.entry())
                        if (result.size > limit) {
                            more = true
                            result.remove()
                        }
                    }
                }
            }
            val entries = result.sortedWith(order)
            DiagnosticPage(
                entries,
                entries
                    .lastOrNull()
                    ?.takeIf {
                        more
                    }?.let { DiagnosticCursor(it.observedAt, it.id, it.sequence) },
                gaps,
            )
        }

    private fun DiagnosticRecord.follows(
        cursor: DiagnosticCursor?,
        display: Boolean,
    ): Boolean {
        if (cursor == null) return true
        return if (display) {
            val current = sequence ?: Long.MAX_VALUE
            val previous = cursor.sequence ?: Long.MAX_VALUE
            current > previous || (current == previous && id > cursor.id)
        } else {
            createdAt < cursor.observedAt || (createdAt == cursor.observedAt && id < cursor.id)
        }
    }

    fun export(
        filter: DiagnosticFilter,
        checkpoint: () -> Unit = {},
        line: (String) -> Unit,
    ): List<DiagnosticGap> =
        locked(policyRequired = false) {
            val gaps = mutableListOf<DiagnosticGap>()
            checkpoint()
            scan(filter, {
                checkpoint()
                gaps.add(it)
            }) { r, _ ->
                checkpoint()
                if (filter.matches(r)) line(DiagnosticArchiveCodec.record(r))
            }
            gaps
        }

    fun status(): DiagnosticArchiveStatus =
        locked {
            val owners = protectedOwners()
            val totals = mutableMapOf<DiagnosticKind, Long>()
            val bad = mutableSetOf<String>()
            val rows = PriorityQueue(compareBy<DiagnosticArchiveRow> { it.createdAt }.thenBy { it.id })
            var held = 0L
            scan(DiagnosticFilter(), { bad.add(it.segment) }) { r, bytes ->
                totals[r.kind] = (totals[r.kind] ?: 0) + bytes
                if (protected(r, owners)) held += bytes
                rows.add(
                    DiagnosticArchiveRow(
                        r.id,
                        r.owner,
                        r.kind,
                        r.event,
                        r.createdAt,
                        bytes.toLong(),
                        r.protectionKey in config.pinned,
                        false,
                    ),
                )
                if (rows.size > 100) rows.remove()
            }
            DiagnosticArchiveStatus(
                config.policy,
                diskBytes(),
                totals,
                held,
                config.dropped,
                bad.size,
                rows.sortedWith(compareByDescending<DiagnosticArchiveRow> { it.createdAt }.thenByDescending { it.id }),
            )
        }

    fun detail(id: String): String? = locked(policyRequired = false) { find(id)?.body }

    fun inspect(id: String): String? =
        locked(policyRequired = false) {
            find(id)?.let { r ->
                buildJsonObject {
                    put("diagnosticId", r.id)
                    for ((key, value) in kotlinx.serialization.json.Json.parseToJsonElement(
                        DiagnosticArchiveCodec.record(r),
                    ) as kotlinx.serialization.json.JsonObject) {
                        if (key != "sha256") put(key, value)
                    }
                }.toString()
            }
        }

    private fun find(id: String): DiagnosticRecord? {
        var found: DiagnosticRecord? = null
        var incomplete = false
        val plans =
            candidates(DiagnosticFilter(), { incomplete = true })
                .filter { it.hint?.contains(id) != false }
        val allowance = rebuildAllowance(plans)
        for (plan in plans) {
            readCandidate(plan, { incomplete = true }, allowance) { r ->
                if (r.id == id) {
                    check(found == null) { "DIAGNOSTIC_DUPLICATE_ID" }
                    found = r
                }
            }
        }
        check(found != null || !incomplete) { "DIAGNOSTIC_RANGE_UNREADABLE" }
        return found
    }

    private fun sweep(
        incoming: Long,
        arrivingFailures: Set<String> = emptySet(),
    ) {
        DiagnosticSegments.checkInterrupted()
        val owners = protectedOwners() ?: return
        AtomicFileWriter.cleanup(root)
        AtomicFileWriter.cleanup(segments.dir)
        val time = now()
        val failures = arrivingFailures.toMutableSet()
        val paths = segmentPaths(DiagnosticFilter()).sortedBy { segments.day(it) }
        collectFailureOwners(paths, failures)
        var remaining = diskBytes() + incoming
        val pressure = remaining >= config.policy.budgetBytes * 8 / 10
        val target = config.policy.budgetBytes * 7 / 10

        // Remove expired evidence first. Under pressure, retain failure context in preference to ordinary events.
        fun collectMatching(predicate: (DiagnosticRecord) -> Boolean) =
            collect(paths, owners, predicate) {
                remaining -=
                    it
            }
        collectMatching { r ->
            time >= r.createdAt &&
                time - r.createdAt >= config.policy.ttl(if (failure(r, failures)) DiagnosticKind.FAILURE else r.kind)
        }
        if (pressure && remaining > target) collectMatching { remaining > target && !failure(it, failures) }
        if (pressure && remaining > target) collectMatching { remaining > target }
        save(config.copy(lastSweep = time))
    }

    private fun DiagnosticRecord.failureOwner() = if (kind == DiagnosticKind.FAILURE) context.turnId ?: owner else null

    private fun collectFailureOwners(
        paths: List<Path>,
        failures: MutableSet<String>,
    ) {
        for (path in paths) {
            segments.visit(path, {}) { r, _ ->
                r.failureOwner()?.let(failures::add)
                false
            }
        }
    }

    private fun failure(
        r: DiagnosticRecord,
        failures: Set<String>,
    ) = r.kind == DiagnosticKind.FAILURE ||
        (
            (r.kind == DiagnosticKind.NORMAL || r.kind == DiagnosticKind.LOG) &&
                (r.context.turnId ?: r.owner) in failures
        )

    private fun collect(
        paths: List<Path>,
        owners: Set<String>,
        predicate: (DiagnosticRecord) -> Boolean,
        removed: (Int) -> Unit,
    ) {
        for (path in paths) {
            if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                segments.visit(path, {}) { r, bytes ->
                    val remove = !protected(r, owners) && predicate(r)
                    if (remove) removed(bytes)
                    remove
                }
            }
        }
    }

    private fun protected(
        r: DiagnosticRecord,
        owners: Set<String>?,
    ): Boolean =
        owners == null ||
            r.protectionKey in config.pinned || r.context.turnId in owners || r.owner in owners

    private fun DiagnosticRecord.entry() =
        DiagnosticLogEntry(
            id,
            source,
            event.removePrefix(DISPLAY_EVENT_PREFIX),
            owner,
            createdAt,
            sequence,
            false,
            processInstance,
            processSequence,
            level,
            context,
            measuredToolDurationMs(),
        )

    private fun scan(
        filter: DiagnosticFilter,
        gap: (DiagnosticGap) -> Unit,
        visit: (DiagnosticRecord, Int) -> Unit,
    ) {
        for (path in segmentPaths(filter, gap)) {
            segments.visit(path, gap) { record, bytes ->
                visit(record, bytes)
                false
            }
        }
    }

    private data class Candidate(
        val path: Path,
        val hint: DiagnosticSegmentHint?,
        val latest: Long,
    )

    private fun candidates(
        filter: DiagnosticFilter,
        gap: (DiagnosticGap) -> Unit,
        checkpoint: () -> Unit = {
        },
    ): List<Candidate> =
        segmentPaths(filter, gap).mapNotNull { path ->
            checkpoint()
            val hint = segments.lookup.load(path)
            val day = requireNotNull(segments.day(path))
            // Unknown summary: only the file's observed UTC day bounds the newest possible row.
            val latest = if (day >= Long.MAX_VALUE / DIAGNOSTIC_DAY) Long.MAX_VALUE else (day + 1) * DIAGNOSTIC_DAY - 1
            if (hint?.mightMatch(filter) == false) null else Candidate(path, hint, hint?.latest ?: latest)
        }

    /** A lost index is rebuilt one complete, healthy segment at a time, never by blocking archive open. */
    private fun readCandidate(
        plan: Candidate,
        gap: (DiagnosticGap) -> Unit,
        allowance: () -> Boolean,
        visit: (DiagnosticRecord) -> Unit,
    ) {
        val rebuild = if (plan.hint == null && allowance()) DiagnosticSegmentHint() else null
        var complete = true
        segments.visit(plan.path, {
            complete = false
            gap(it)
        }) { r, _ ->
            rebuild?.add(r)
            visit(r)
            false
        }
        if (complete && rebuild != null) segments.lookup.save(plan.path, rebuild)
    }

    private fun rebuildAllowance(plans: List<Candidate>): () -> Boolean {
        if (plans.none { it.hint == null }) return { false }
        // Corrupt policy must not block reads or cause new cache writes.
        val budget =
            try {
                readPolicy().policy.budgetBytes
            } catch (_: IllegalArgumentException) {
                0L
            } catch (_: java.io.IOException) {
                0L
            } catch (_: IllegalStateException) {
                0L
            }
        var available = budget - diskBytes()
        return {
            available -= DiagnosticSegmentLookup.MAX_BYTES
            available >= 0
        }
    }

    private fun segmentPaths(
        filter: DiagnosticFilter,
        gap: (DiagnosticGap) -> Unit = {},
    ): List<Path> =
        segments.files().filter { path ->
            val day = segments.day(path)
            if (day == null && !DiagnosticSegments.isPerRecordFile(path)) {
                gap(
                    DiagnosticGap(
                        path.fileName.toString(),
                        0,
                        if (Files.isRegularFile(path, NOFOLLOW_LINKS)) Files.size(path) else 0,
                        DiagnosticGapReason.UNRECOGNIZED_FILE,
                    ),
                )
            }
            day != null && day in (filter.from / DIAGNOSTIC_DAY)..(filter.through / DIAGNOSTIC_DAY)
        }

    private fun diskBytes(): Long =
        segments.lookup.bytes() +
            (segments.files() + Files.newDirectoryStream(root).use { it.toList() })
                .filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .sumOf { Files.size(it) }

    private fun save(value: DiagnosticArchiveConfig) {
        AtomicFileWriter.writeAtomic(configFile, DiagnosticArchiveCodec.config(value).toByteArray())
        config = value
    }

    private fun <T> locked(
        policyRequired: Boolean = true,
        action: () -> T,
    ): T =
        synchronized(monitor) {
            require(Files.isDirectory(root, NOFOLLOW_LINKS) && Files.isDirectory(segments.dir, NOFOLLOW_LINKS))
            FileChannel.open(root.resolve("archive.lock"), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
                channel.lock().use {
                    if (policyRequired) config = readPolicy()
                    action()
                }
            }
        }

    private fun readPolicy(): DiagnosticArchiveConfig =
        if (Files.notExists(configFile, NOFOLLOW_LINKS)) {
            DiagnosticArchiveConfig()
        } else {
            require(
                Files.isRegularFile(configFile, NOFOLLOW_LINKS) &&
                    Files.size(configFile) <= DIAGNOSTIC_MIB,
            )
            DiagnosticArchiveCodec.readConfig(
                Files.readAllBytes(configFile).toString(Charsets.UTF_8),
            )
        }

    companion object {
        const val MAX_BODY_BYTES = 64 * 1024

        fun observe(
            kind: DiagnosticKind,
            event: String,
            body: String,
            owner: String?,
            observedAt: Long,
            sequence: Long?,
            context: DiagnosticContext,
        ) = DiagnosticRecord(
            PROCESS,
            counter.incrementAndGet(),
            owner,
            kind,
            event,
            observedAt,
            body,
            sequence,
            context,
        )

        private val PROCESS = UUID.randomUUID().toString()
        private val counter = AtomicLong()
        private val monitor = Any()
        private val DISPLAY_ORDER = compareBy<DiagnosticLogEntry> { it.sequence ?: Long.MAX_VALUE }.thenBy { it.id }
        private val ORDER = compareByDescending<DiagnosticLogEntry> { it.observedAt }.thenByDescending { it.id }
    }
}

internal data class RetainedSessionActivity(
    val latest: Map<String, Long>,
    val incomplete: Boolean,
)
