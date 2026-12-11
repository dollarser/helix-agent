package com.hilex.app.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DiagnosticArchiveTest {
    @get:Rule val temp = TemporaryFolder()
    private var time = 100 * DIAGNOSTIC_DAY
    private var owners: Set<String>? = emptySet()

    private fun root(): Path = temp.newFolder().toPath().resolve("diagnostics")

    private fun open(path: Path) = DiagnosticArchive(path, { owners }, { time })

    private fun segments(path: Path) = Files.newDirectoryStream(path.resolve("records"), "*.jsonl").use { it.toList() }

    @Test fun segmentedUtf8RoundTripSizeAndDateRotationAndInspection() {
        val root = root()
        val store = DiagnosticArchive(root, { owners }, { time }, segmentBytes = 1024)
        val text = "多行\nquoted \"value\""
        repeat(8) { assertTrue(store.append(DiagnosticKind.NORMAL, "process.start", text, "owner")) }
        val count = segments(root).size
        assertTrue(count in 2..7)
        time += DIAGNOSTIC_DAY
        store.append(DiagnosticKind.NORMAL, "process.restart", "{}")
        assertEquals(count + 1, segments(root).size)
        assertTrue(segments(root).all { Files.size(it) <= 1024 })
        val reopened = open(root)
        val entries = reopened.query(limit = 20).entries
        assertEquals(9, entries.map { it.processInstance to it.processSequence }.distinct().size)
        val id = entries.last().id
        assertEquals(text, reopened.detail(id))
        assertEquals(
            "owner",
            Json
                .parseToJsonElement(reopened.inspect(id)!!)
                .jsonObject
                .getValue("owner")
                .jsonPrimitive.content,
        )
        val files = Files.newDirectoryStream(root.resolve("records")).use { it.toList() }
        assertTrue(files.all { it.fileName.toString().endsWith(".jsonl") })
    }

    @Test fun sessionActivityUsesLatestRetainedObservationAndIgnoresUnscopedEvents() {
        val store = open(root())
        val session = DiagnosticContext(sessionId = "deleted")
        store.append(DiagnosticKind.NORMAL, "tool.finished", "{}", observedAt = time, context = session)
        store.append(DiagnosticKind.NORMAL, "tool.started", "{}", observedAt = time - 3, context = session)
        store.append(DiagnosticKind.LOG, "process.start", "{}", owner = "global", observedAt = time + 1)
        assertEquals(RetainedSessionActivity(mapOf("deleted" to time), false), store.sessionActivity {})
        store.clear(DiagnosticFilter(sessionId = "deleted"))
        assertTrue(store.sessionActivity {}.latest.isEmpty())
    }

    @Test fun filtersApplyBeforePagingAndEqualTimestampsHaveDeterministicTies() {
        val store = open(root())
        val context = DiagnosticContext("session", "turn", "model", "tool", 1, "read", "read_only")
        repeat(8) { store.append(DiagnosticKind.NORMAL, "tool.allowed", "{}", context = context) }
        repeat(10) {
            store.append(
                DiagnosticKind.FAILURE,
                "tool.failed",
                "secretneedle",
                context = context.copy(toolCallId = "other"),
            )
        }
        val filter =
            DiagnosticFilter(
                "tool",
                "tool.allowed",
                "info",
                time,
                time,
                "session",
                "turn",
                "model",
                "tool",
                keyword = "localized",
                toolName = "read",
                operationClass = "read_only",
                keywordAliases = setOf("tool.allowed"),
            )
        val all = store.query(filter).entries
        assertEquals(8, all.size)
        val collected = mutableListOf<String>()
        var cursor: DiagnosticCursor? = null
        do {
            val page = store.query(filter, cursor, 3)
            collected += page.entries.map { it.id }
            cursor = page.next
        } while (cursor != null)
        assertEquals(all.map { it.id }, collected)
        assertEquals(0, store.query(DiagnosticFilter(keyword = "secretneedle")).entries.size)
        assertEquals(0, store.query(filter.copy(through = time - 1, from = 0)).entries.size)
    }

    @Test fun exactDisplayTimelineUsesSequenceAcrossPagesAndNoHundredRowScanLimit() {
        val root = root()
        val store = open(root)
        val owner = "display-processA-1"
        store.append(DiagnosticKind.LOG, "${DISPLAY_EVENT_PREFIX}display.RELEASED", "{}", owner, time - 1, 10)
        store.append(DiagnosticKind.LOG, "${DISPLAY_EVENT_PREFIX}owner_invalid.grant_missing", "{}", owner, time, 2)
        store.append(
            DiagnosticKind.LOG,
            "${DISPLAY_EVENT_PREFIX}display.CONNECTION_LOST",
            "{}",
            "display-processB-1",
            time + 1,
            1,
        )
        repeat(101) { store.append(DiagnosticKind.NORMAL, "process.start", "{}", observedAt = time + 2) }
        val reopened = open(root)
        assertTrue(reopened.status().rows.none { it.owner == owner })
        val filter = DiagnosticFilter(owner = owner)
        val first = reopened.query(filter, limit = 1)
        assertEquals("owner_invalid.grant_missing", first.entries.single().event)
        assertEquals(
            "display.RELEASED",
            reopened
                .query(filter, first.next, 1)
                .entries
                .single()
                .event,
        )
        time += 8 * DIAGNOSTIC_DAY
        reopened.clean()
        assertEquals(2, reopened.query(filter).entries.size)
        time += 7 * DIAGNOSTIC_DAY
        reopened.clean()
        assertTrue(reopened.query(filter).entries.isEmpty())
    }

    @Test fun mixedSegmentPinsFailuresAndUnresolvedOwnersRetainOnlyTheirEvents() {
        val path = root()
        val store = open(path)

        fun append(
            event: String,
            kind: DiagnosticKind,
            turn: String,
        ) = store.append(kind, event, "{}", context = DiagnosticContext(turnId = turn))
        append("tool.decided", DiagnosticKind.LOG, "ordinary")
        append("tool.decided", DiagnosticKind.LOG, "failed")
        append("tool.failure", DiagnosticKind.FAILURE, "failed")
        append("process.pin", DiagnosticKind.NORMAL, "pinned")
        append("tool.pending", DiagnosticKind.NORMAL, "pending")
        assertEquals(1, segments(path).size)
        val pin =
            store
                .query(DiagnosticFilter(event = "process.pin"))
                .entries
                .single()
                .id
        store.pin(pin, true)
        time += 14 * DIAGNOSTIC_DAY
        owners = setOf("pending")
        val reopened = open(path)
        reopened.clean()
        assertEquals(4, reopened.query().entries.size)
        assertTrue(reopened.query(DiagnosticFilter(turnId = "ordinary")).entries.isEmpty())
        time += 76 * DIAGNOSTIC_DAY
        reopened.clean()
        assertEquals(
            setOf("pinned", "pending"),
            reopened
                .query()
                .entries
                .map { it.context.turnId }
                .toSet(),
        )
        store.pin(pin, false)
        owners = emptySet()
        reopened.clean()
        assertTrue(segments(path).isEmpty())
        assertNull(store.inspect(pin))
    }

    @Test fun newlyArrivingFailureProtectsExistingContextDuringDueSweep() {
        val store = open(root())
        store.append(DiagnosticKind.LOG, "tool.allowed", "{}", context = DiagnosticContext(turnId = "turn"))
        time += 15 * DIAGNOSTIC_DAY
        store.append(DiagnosticKind.FAILURE, "tool.failed", "{}", context = DiagnosticContext(turnId = "turn"))
        assertEquals(2, store.query(DiagnosticFilter(turnId = "turn")).entries.size)
    }

    @Test fun unknownProtectionPausesEvenGlobalCleanupAndUnavailablePolicyFailsClosed() {
        val path = root()
        val store = open(path)
        store.append(DiagnosticKind.NORMAL, "global", "keep")
        val id =
            store
                .query()
                .entries
                .single()
                .id
        time -= DIAGNOSTIC_DAY
        store.clean()
        assertEquals("keep", store.detail(id))
        time += 100 * DIAGNOSTIC_DAY
        owners = null
        store.clean()
        assertTrue(runCatching { store.clear(DiagnosticFilter()) }.isFailure)
        assertEquals("keep", store.detail(id))
        val inaccessible = DiagnosticArchive(path, { throw IOException("unavailable") }, { time })
        assertTrue(runCatching { inaccessible.clean() }.exceptionOrNull() is IOException)
        Files.write(path.resolve("config.json"), "{\"formatVersion\":2}".toByteArray())
        assertEquals("keep", open(path).detail(id))
        assertTrue(runCatching { open(path).clear(DiagnosticFilter()) }.isFailure)
        assertTrue(runCatching { store.clean() }.isFailure)
    }

    @Test fun pressureUsesWholeBudgetAndStopsAtTargetBeforeTouchingFailure() {
        val path = root()
        val store = open(path)
        store.configure(DiagnosticRetention(budgetMiB = 64))
        val unknown = path.resolve("records/unrecognized.bin")
        RandomAccessFile(unknown.toFile(), "rw").use { it.setLength(44 * DIAGNOSTIC_MIB) }
        store.append(DiagnosticKind.FAILURE, "failure", "keep")
        val body = "x".repeat(DiagnosticArchive.MAX_BODY_BYTES)
        repeat(130) { assertTrue(store.append(DiagnosticKind.LOG, "ordinary", body)) }
        val status = store.status()
        assertEquals(1, status.unreadableFiles)
        assertTrue(status.bytes < 51 * DIAGNOSTIC_MIB)
        assertTrue(store.query(DiagnosticFilter(source = "ordinary"), limit = 200).entries.size < 130)
        assertEquals(
            "keep",
            store.detail(
                store
                    .query(DiagnosticFilter(source = "failure"))
                    .entries
                    .single()
                    .id,
            ),
        )
        assertEquals(44 * DIAGNOSTIC_MIB, Files.size(unknown))
    }

    @Test fun noLogSubBudgetAndOversizedOrProtectedFullWritesAreReported() {
        val path = root()
        val store = open(path)
        store.configure(DiagnosticRetention(budgetMiB = 64))
        val body = "x".repeat(DiagnosticArchive.MAX_BODY_BYTES)
        val batch =
            List(
                32,
            ) {
                DiagnosticArchive.observe(
                    DiagnosticKind.LOG,
                    "runtime.log",
                    body,
                    "hold",
                    time,
                    null,
                    DiagnosticContext(),
                )
            }
        repeat(17) {
            val unique =
                batch.map {
                    DiagnosticArchive.observe(
                        it.kind,
                        it.event,
                        it.body,
                        it.owner,
                        time,
                        null,
                        it.context,
                    )
                }
            assertEquals(32, store.appendBatch(unique))
        }
        assertTrue(store.status().byKind.getValue(DiagnosticKind.LOG) > 32 * DIAGNOSTIC_MIB)
        val id =
            store
                .query(limit = 1)
                .entries
                .single()
                .id
        store.pin(id, true)
        RandomAccessFile(path.resolve("records/unknown").toFile(), "rw").use { it.setLength(32 * DIAGNOSTIC_MIB) }
        assertFalse(store.append(DiagnosticKind.LOG, "full", "rejected"))
        assertFalse(store.append(DiagnosticKind.NORMAL, "oversize", body + "x"))
        assertEquals(2L, open(path).status().dropped)
        assertEquals(body, store.detail(id))
    }

    @Test fun invalidUtf8TornTailAndCorruptMiddleReportOffsetsAndKeepLaterRows() {
        val root = root()
        val store = open(root)
        repeat(3) { store.append(DiagnosticKind.NORMAL, "event$it", "payload$it") }
        val segment = segments(root).single()
        val lines = Files.readAllLines(segment)
        val good = lines[0] + "\n"
        val bad = lines[1].replace("payload1", "changed1") + "\n"
        Files.write(
            segment,
            good.toByteArray() + bad.toByteArray() + byteArrayOf(-1, 10) +
                (lines[2] + "\n" + good.trimEnd()).toByteArray(),
        )
        val reopened = open(root)
        reopened.append(DiagnosticKind.NORMAL, "later", "ok")
        val page = reopened.query()
        assertEquals(setOf("event0", "event2", "later"), page.entries.map { it.event }.toSet())
        assertEquals(good.toByteArray().size.toLong(), page.gaps.first().start)
        assertTrue(page.gaps.last().endExclusive == Files.size(segment))
        assertEquals(setOf(DiagnosticGapReason.INVALID_RECORD), page.gaps.map { it.reason }.toSet())
        assertTrue(runCatching { reopened.detail("missing") }.isFailure)
        time += 20 * DIAGNOSTIC_DAY
        reopened.clean()
        assertTrue(reopened.query().entries.isEmpty())
        assertTrue(reopened.query().gaps.isNotEmpty())
    }

    @Test fun perRecordFilesCountTowardBudgetWithoutCreatingSegmentGaps() {
        val root = root()
        val store = open(root)
        store.append(DiagnosticKind.NORMAL, "current", "payload")
        val before = store.status().bytes
        val records = root.resolve("records")
        val id = java.util.UUID.randomUUID()
        Files.write(records.resolve("$id.json"), "{}".toByteArray())
        Files.write(records.resolve("$id.body"), "saved".toByteArray())

        val page = store.query()
        assertEquals("current", page.entries.single().event)
        assertTrue(page.gaps.isEmpty())
        assertTrue(store.export(DiagnosticFilter()) {}.isEmpty())
        assertEquals(before + 7, store.status().bytes)

        Files.write(records.resolve("invalid.jsonl"), byteArrayOf(1))
        val gap = DiagnosticGap("invalid.jsonl", 0, 1, DiagnosticGapReason.UNRECOGNIZED_FILE)
        assertEquals(listOf(gap), store.query().gaps)
        assertEquals(listOf(gap), store.export(DiagnosticFilter()) {})
    }

    @Test fun symlinkAndUnknownFilesNeverRedirectCleanupOrInspection() {
        val root = root()
        val store = open(root)
        store.append(DiagnosticKind.NORMAL, "event", "payload")
        val id =
            store
                .query()
                .entries
                .single()
                .id
        val segment = segments(root).single()
        val external = temp.newFile().toPath()
        Files.write(external, "outside".toByteArray())
        Files.delete(segment)
        Files.createSymbolicLink(segment, external)
        assertEquals(
            DiagnosticGapReason.UNREADABLE_SEGMENT,
            store
                .query()
                .gaps
                .single()
                .reason,
        )
        assertTrue(runCatching { store.detail(id) }.isFailure)
        time += 100 * DIAGNOSTIC_DAY
        store.clean()
        assertEquals("outside", Files.readAllBytes(external).toString(Charsets.UTF_8))
        assertTrue(Files.isSymbolicLink(segment))
    }

    @Test fun cancellationStopsBeforeReplacingSegmentOrDeliveringExport() {
        val store = open(root())
        store.append(DiagnosticKind.NORMAL, "event", "payload")
        time += 20 * DIAGNOSTIC_DAY
        Thread.currentThread().interrupt()
        try {
            assertTrue(runCatching { store.clean() }.isFailure)
        } finally {
            Thread.interrupted()
        }
        assertTrue(
            runCatching {
                store.export(DiagnosticFilter(), {
                    throw InterruptedException()
                }) { error("unexpected") }
            }.exceptionOrNull() is InterruptedException,
        )
        assertEquals(1, store.query().entries.size)
        store.clean()
        assertTrue(store.query().entries.isEmpty())
    }

    @Test fun consistentExportBlocksClearAndOtherWriterAndPreservesOtherRanges() {
        val root = root()
        val first = open(root)
        val second = open(root)
        first.append(DiagnosticKind.LOG, "selected", "body", context = DiagnosticContext(sessionId = "session"))
        first.append(DiagnosticKind.LOG, "global", "body")
        val filter = DiagnosticFilter(sessionId = "session", through = time)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(3)
        try {
            val exported =
                pool.submit<List<String>> {
                    val lines = mutableListOf<String>()
                    val gaps =
                        first.export(filter) {
                            lines.add(it)
                            entered.countDown()
                            check(release.await(5, TimeUnit.SECONDS))
                        }
                    assertTrue(gaps.isEmpty())
                    lines
                }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val clear = pool.submit<Int> { second.clear(filter) }
            val write =
                pool.submit<Boolean> {
                    second.append(
                        DiagnosticKind.LOG,
                        "new",
                        "body",
                        observedAt = time + 1,
                        context = DiagnosticContext(sessionId = "session"),
                    )
                }
            release.countDown()
            assertEquals(
                "selected",
                Json
                    .parseToJsonElement(exported.get().single())
                    .jsonObject
                    .getValue("event")
                    .jsonPrimitive.content,
            )
            assertEquals(1, clear.get())
            assertTrue(write.get())
            assertEquals(
                setOf("new", "global"),
                open(root)
                    .query()
                    .entries
                    .map { it.event }
                    .toSet(),
            )
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun policyPersistsAndNonLogCategoryLifetimesAreUnchanged() {
        val path = root()
        val store = open(path)
        assertTrue(runCatching { DiagnosticRetention(normalDays = 0) }.isFailure)
        assertTrue(runCatching { DiagnosticRetention(normalDays = 90, failureDays = 14) }.isFailure)
        assertTrue(runCatching { DiagnosticRetention(budgetMiB = 1) }.isFailure)
        store.configure(DiagnosticRetention(7, 30, 128))
        assertEquals(DiagnosticRetention(7, 30, 128), open(path).status().policy)
        listOf(DiagnosticKind.TEMPORARY, DiagnosticKind.ATTACHMENT, DiagnosticKind.FAILURE_ATTACHMENT).forEach {
            store.append(it, it.name, "body")
        }
        time += DIAGNOSTIC_DAY
        store.clean()
        assertEquals(2, store.query().entries.size)
        time += 6 * DIAGNOSTIC_DAY
        store.clean()
        assertEquals(
            "FAILURE_ATTACHMENT",
            store
                .query()
                .entries
                .single()
                .event,
        )
        time += 23 * DIAGNOSTIC_DAY
        store.clean()
        assertTrue(store.query().entries.isEmpty())
    }

    @Test fun boundedQueueDrainsOriginalPrefixWithoutBlockingLateArrival() {
        val queue = DiagnosticWriteBuffer()

        fun event() =
            DiagnosticArchive.observe(DiagnosticKind.NORMAL, "test", "{}", null, time, null, DiagnosticContext())
        val initial = List(256) { event() }
        initial.forEach { assertTrue(queue.offer(it)) }
        assertFalse(queue.offer(event()))
        val late = event()
        val observed = mutableListOf<DiagnosticRecord>()
        queue.flush({ batch ->
            assertTrue(batch.size <= 32)
            if (observed.isEmpty()) assertTrue(queue.offer(late))
            observed.addAll(batch)
        }) { assertEquals(initial, observed) }
        queue.flush({ assertEquals(listOf(late), it) }) { assertFalse(queue.hasPending()) }
    }

    @Test fun manualClearRespectsPinsProtectionAndDoesNotSuppressLateEvents() {
        val store = open(root())
        val filter = DiagnosticFilter(through = time)
        listOf("pinned", "pending", "old").forEach { store.append(DiagnosticKind.NORMAL, "ordinary", "{}", it) }
        val row = store.query(DiagnosticFilter(owner = "pinned")).entries.single()
        store.pin(row.id, true)
        owners = setOf("pending")
        assertEquals(1, store.clear(filter))
        assertEquals(
            setOf("pending", "pinned"),
            store
                .query()
                .entries
                .map { it.owner }
                .toSet(),
        )
        store.append(DiagnosticKind.NORMAL, "late", "{}", observedAt = time - 1)
        assertEquals(1, store.query(DiagnosticFilter(event = "late")).entries.size)
    }

    @Test fun partialMissingStaleAndUnpublishedSummariesCannotHideOrResurrectEvents() {
        val path = root()
        val store = open(path)
        store.append(DiagnosticKind.NORMAL, "tool.one", "old", context = DiagnosticContext(toolCallId = "first"))
        val original = segments(path).single()
        val indexDir = path.resolve("lookup")

        fun indexFiles() = Files.newDirectoryStream(indexDir, "*.idx").use { it.toList() }
        val index = indexFiles().single()
        val oldSummary = Files.readAllBytes(index)
        val id =
            store
                .query()
                .entries
                .single()
                .id
        val external =
            DiagnosticArchive.observe(
                DiagnosticKind.NORMAL,
                "tool.two",
                "new",
                null,
                time,
                null,
                DiagnosticContext(toolCallId = "new-call"),
            )
        val raw = (DiagnosticArchiveCodec.record(external) + "\n").toByteArray()
        // Simulate process death after segment append but before publishing its replacement summary.
        Files.write(original, raw, java.nio.file.StandardOpenOption.APPEND)
        assertEquals("new", open(path).detail(external.id))
        Files.write(index, oldSummary)
        assertEquals(external.id, store.singleCallId("new-call"))
        // Truncated and digest-invalid derivatives must not turn into negative matches.
        for (bad in listOf(
            oldSummary.copyOf(9),
            oldSummary.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() },
        )) {
            Files.write(index, bad)
            assertEquals(id, open(path).singleCallId("first"))
            assertTrue(Files.size(index) > 32)
        }
        val fresh = appendUnindexedSegment(original, external)
        assertEquals(fresh.id, open(path).singleCallId("external"))
        assertEquals(2, indexFiles().size)
        assertEquals(1, store.clear(DiagnosticFilter(toolCallId = "new-call")))
        Files.write(index, oldSummary) // previous incarnation after a mixed-segment rewrite
        assertTrue(store.query(DiagnosticFilter(toolCallId = "new-call")).entries.isEmpty())
        assertEquals("old", store.detail(id))
        indexFiles().forEach(Files::delete)
        Files.delete(indexDir)
        assertEquals(
            setOf(id, fresh.id),
            open(path)
                .query()
                .entries
                .map { it.id }
                .toSet(),
        )
        assertEquals(2, indexFiles().size)
    }

    private fun DiagnosticArchive.singleCallId(call: String) =
        query(DiagnosticFilter(toolCallId = call)).entries.single().id

    private fun appendUnindexedSegment(
        original: Path,
        external: DiagnosticRecord,
    ): DiagnosticRecord {
        val fresh =
            external.copy(
                processSequence = external.processSequence + 10_000,
                body = "unindexed",
                context = DiagnosticContext(toolCallId = "external"),
            )
        val other =
            original.resolveSibling(
                "${time / DIAGNOSTIC_DAY}.${fresh.processInstance}.${java.util.UUID.randomUUID()}.jsonl",
            )
        Files.write(other, (DiagnosticArchiveCodec.record(fresh) + "\n").toByteArray())
        return fresh
    }

    @Test fun independentJvmWritersHaveDistinctIdentitiesAndSurviveAbruptExit() {
        val path = root()
        open(path)
        val classpath =
            listOf(
                DiagnosticArchiveChild::class.java,
                DiagnosticArchive::class.java,
                com.hilex.core.workspace.AtomicFileWriter::class.java,
                com.hilex.core.model.Hex::class.java,
                Json::class.java,
                kotlinx.serialization.KSerializer::class.java,
                Unit::class.java,
            ).map {
                java.io
                    .File(
                        requireNotNull(it.protectionDomain)
                            .codeSource.location
                            .toURI(),
                    ).path
            }.distinct()
                .joinToString(java.io.File.pathSeparator)

        fun launch(owner: String) =
            ProcessBuilder(
                java.io.File(System.getProperty("java.home"), "bin/java").path,
                "-cp",
                classpath,
                DiagnosticArchiveChild::class.java.name,
                path.toString(),
                owner,
                time.toString(),
            ).redirectErrorStream(true).start()
        val children = mutableListOf<Process>()
        try {
            listOf("one", "two").forEach { children += launch(it) }
            for (child in children) {
                assertTrue(child.waitFor(20, TimeUnit.SECONDS))
                assertEquals(child.inputStream.bufferedReader().readText(), 0, child.exitValue())
            }
            val rows = open(path).query().entries
            assertEquals(40, rows.size)
            assertEquals(2, rows.map { it.processInstance }.distinct().size)
            assertEquals(40, rows.map { it.id }.distinct().size)
        } finally {
            for (child in children) if (child.isAlive) child.destroyForcibly()
        }
    }
}

/** Run with separate JVMs: no shared object monitor or sequence generator and no orderly shutdown. */
internal object DiagnosticArchiveChild {
    @JvmStatic fun main(args: Array<String>) {
        val archive =
            DiagnosticArchive(
                java.nio.file.Paths
                    .get(args[0]),
                { null },
                { args[2].toLong() },
            )
        repeat(20) { check(archive.append(DiagnosticKind.LOG, "process.observed", "{}", args[1])) }
        Runtime.getRuntime().halt(0)
    }
}
