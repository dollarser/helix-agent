package com.hilex.app.diagnostics

import com.hilex.core.workspace.AtomicFileWriter
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID

/** All methods are called under the archive's cross-process lifecycle lock. No long-lived file descriptors. */
internal class DiagnosticSegments(
    val dir: Path,
    private val maxBytes: Int,
) {
    val lookup = DiagnosticSegmentLookup(dir.resolveSibling("lookup"))
    private var active: Path? = null

    init {
        require(maxBytes in 1024..MAX_BYTES)
    }

    fun files(): List<Path> = Files.newDirectoryStream(dir).use { it.toList() }

    fun day(path: Path): Long? =
        NAME
            .matchEntire(path.fileName.toString())
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull()

    fun append(
        records: List<DiagnosticRecord>,
        bytes: ByteArray,
        allowIndex: Boolean,
    ) {
        val record = records.first()
        val day = record.createdAt / DIAGNOSTIC_DAY
        val path =
            active?.takeIf {
                this.day(it) == day &&
                    it.fileName
                        .toString()
                        .substringAfter('.')
                        .startsWith(record.processInstance + ".") &&
                    Files.isRegularFile(it, NOFOLLOW_LINKS) &&
                    Files.size(it) + bytes.size <= maxBytes
            } ?: dir.resolve("$day.${record.processInstance}.${UUID.randomUUID()}.jsonl")
        // If a write fails or the process dies, the next append starts a fresh segment, never joining a torn line.
        val hint =
            if (!allowIndex) {
                null
            } else if (path == active) {
                lookup.load(path)
            } else {
                DiagnosticSegmentHint()
            }
        active = null
        // No old negative result may survive a crash between data and sidecar publication.
        lookup.invalidate(path)
        FileChannel.open(path, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            channel.position(channel.size())
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
        if (hint != null) {
            records.forEach(hint::add)
            lookup.save(path, hint)
        }
        active = path
    }

    /** Bounded segment buffer. Preserve invalid bytes verbatim during a mixed-segment replacement. */
    fun visit(
        path: Path,
        gap: (DiagnosticGap) -> Unit,
        remove: (DiagnosticRecord, Int) -> Boolean,
    ): Int {
        checkInterrupted()
        val size = segmentSize(path)
        val bytes = readSegment(path, size)
        if (bytes == null) {
            gap(DiagnosticGap(path.fileName.toString(), 0, size, DiagnosticGapReason.UNREADABLE_SEGMENT))
            return 0
        }
        return scanLines(path, bytes, gap, remove)
    }

    private fun segmentSize(path: Path): Long =
        try {
            if (Files.isRegularFile(path, NOFOLLOW_LINKS)) Files.size(path) else 0L
        } catch (_: IOException) {
            0
        }

    private fun readSegment(
        path: Path,
        size: Long,
    ): ByteArray? =
        if (size in 1..MAX_BYTES.toLong()) {
            try {
                Files.readAllBytes(path)
            } catch (_: IOException) {
                null
            }
        } else {
            null
        }

    private fun decodeLine(
        bytes: ByteArray,
        start: Int,
        end: Int,
        producer: String,
        day: Long?,
    ): DiagnosticRecord? {
        if (end == bytes.size || end - start > MAX_LINE_BYTES) return null
        return decode(bytes, start, end - start)?.takeIf {
            it.processInstance == producer &&
                it.createdAt / DIAGNOSTIC_DAY == day
        }
    }

    private fun scanLines(
        path: Path,
        bytes: ByteArray,
        gap: (DiagnosticGap) -> Unit,
        remove: (DiagnosticRecord, Int) -> Boolean,
    ): Int {
        val producer =
            path.fileName
                .toString()
                .substringAfter('.')
                .substringBefore('.')
        val day = day(path)
        var start = 0
        var gapStart = -1
        var count = 0
        var kept = 0

        fun reportInvalidRange(end: Int) =
            gap(
                DiagnosticGap(
                    path.fileName.toString(),
                    gapStart.toLong(),
                    end.toLong(),
                    DiagnosticGapReason.INVALID_RECORD,
                ),
            )

        // Move retained bytes down only after the first deletion; publication happens once after the scan.
        while (start < bytes.size) {
            checkInterrupted()
            val newline = lineEnd(bytes, start)
            val record = decodeLine(bytes, start, newline, producer, day)
            val end = if (newline < bytes.size) newline + 1 else newline
            val valid = record != null
            if (!valid && gapStart < 0) gapStart = start
            if (valid && gapStart >= 0) {
                reportInvalidRange(start)
                gapStart = -1
            }
            if (valid && remove(requireNotNull(record), end - start)) {
                count++
            } else {
                if (kept != start) bytes.copyInto(bytes, kept, start, end)
                kept += end - start
            }
            start = end
        }
        if (gapStart >= 0) reportInvalidRange(bytes.size)
        if (count > 0) replace(path, bytes, kept)
        return count
    }

    private fun replace(
        path: Path,
        bytes: ByteArray,
        kept: Int,
    ) {
        checkInterrupted()
        lookup.invalidate(path)
        if (kept == 0) Files.delete(path) else AtomicFileWriter.writeAtomicStream(path) { it.write(bytes, 0, kept) }
        if (path == active) active = null
    }

    private fun decode(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): DiagnosticRecord? =
        try {
            val text =
                Charsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(bytes, offset, length))
                    .toString()
            DiagnosticArchiveCodec.readRecord(text)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: CharacterCodingException) {
            null
        }

    companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_LINE_BYTES = 128 * 1024
        private const val UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
        private val PER_RECORD_NAME = Regex("$UUID_PATTERN\\.(?:json|body)")
        private val NAME = Regex("([0-9]{1,15})\\.$UUID_PATTERN\\.$UUID_PATTERN\\.jsonl")

        // Previous per-record headers and bodies share this directory and still count toward disk usage.
        fun isPerRecordFile(path: Path): Boolean =
            PER_RECORD_NAME.matches(path.fileName.toString()) && Files.isRegularFile(path, NOFOLLOW_LINKS)

        fun checkInterrupted() {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Diagnostic scan interrupted")
        }
    }
}

private fun lineEnd(
    bytes: ByteArray,
    start: Int,
): Int {
    var end = start
    while (end < bytes.size && bytes[end] != '\n'.code.toByte()) end++
    return end
}
