package com.hilex.app.diagnostics

import com.hilex.core.workspace.AtomicFileWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.BitSet

/** Negative membership and time bounds only. Positive hits always read and validate the original JSONL. */
internal class DiagnosticSegmentHint(
    var earliest: Long = Long.MAX_VALUE,
    var latest: Long = -1,
    val bits: BitSet = BitSet(),
) {
    fun add(r: DiagnosticRecord) {
        earliest = minOf(earliest, r.createdAt)
        latest = maxOf(latest, r.createdAt)
        with(r.context) {
            for (v in listOfNotNull(
                r.id,
                r.owner,
                r.event,
                r.source,
                r.level,
                turnId,
                sessionId,
                toolCallId,
                modelCallId,
                toolName,
                operationClass,
            )) {
                positions(v) {
                    bits.set(it)
                    true
                }
            }
        }
    }

    fun mightMatch(f: DiagnosticFilter) =
        latest >= f.from && earliest <= f.through &&
            listOfNotNull(
                f.owner,
                f.event,
                f.source,
                f.level,
                f.turnId,
                f.sessionId,
                f.toolCallId,
                f.modelCallId,
                f.toolName,
                f.operationClass,
            ).all(::contains)

    fun contains(value: String): Boolean = positions(value, bits::get)

    private inline fun positions(
        value: String,
        test: (Int) -> Boolean,
    ): Boolean {
        var h = value.hashCode() * -1640531527
        val delta = Integer.rotateRight(h, 15) or 1
        repeat(4) {
            if (!test((h xor (h ushr 16)) and 32767)) return false
            h += delta
        }
        return true
    }
}

/** Optional derivative; never enumerate sidecars as the list of events. Call under archive.lock. */
internal class DiagnosticSegmentLookup(
    val dir: Path,
) {
    fun load(segment: Path): DiagnosticSegmentHint? {
        val file = indexFile(segment)
        return try {
            if (Files.isDirectory(dir, NOFOLLOW_LINKS) && Files.isRegularFile(file, NOFOLLOW_LINKS) &&
                Files.size(file) in 33..MAX_BYTES
            ) {
                verifyPayload(Files.readAllBytes(file))?.let { readHint(segment, it) }
            } else {
                null
            }
        } catch (_: IOException) {
            null // Missing, incomplete, or unreadable derivative: scan the source.
        }
    }

    private fun verifyPayload(packed: ByteArray): ByteArray? {
        val payload = packed.copyOf(packed.size - 32)
        return payload.takeIf { MessageDigest.isEqual(hash(it), packed.copyOfRange(it.size, packed.size)) }
    }

    private fun readHint(
        segment: Path,
        payload: ByteArray,
    ): DiagnosticSegmentHint? =
        DataInputStream(ByteArrayInputStream(payload)).use { input ->
            if (input.readInt() != 1 || input.readUTF() != stamp(segment)) return@use null
            val first = input.readLong()
            val last = input.readLong()
            if (first !in 0..last || input.available() > 4096) return@use null
            val bloom = ByteArray(input.available()).also(input::readFully)
            DiagnosticSegmentHint(first, last, BitSet.valueOf(bloom))
        }

    fun save(
        segment: Path,
        hint: DiagnosticSegmentHint,
    ) {
        if (hint.latest < 0) return
        try {
            if (Files.notExists(dir, NOFOLLOW_LINKS)) Files.createDirectory(dir)
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use {
                it.writeInt(1)
                it.writeUTF(stamp(segment))
                it.writeLong(hint.earliest)
                it.writeLong(hint.latest)
                it.write(hint.bits.toByteArray())
            }
            val payload = bytes.toByteArray()
            AtomicFileWriter.writeAtomic(indexFile(segment), payload + hash(payload))
        } catch (_: IOException) {
            // JSONL already exists. A missing/stale sidecar is never evidence that a segment is empty.
        }
    }

    fun invalidate(segment: Path) {
        if (Files.isDirectory(dir, NOFOLLOW_LINKS)) Files.deleteIfExists(indexFile(segment))
    }

    fun bytes(): Long =
        if (Files.isDirectory(dir, NOFOLLOW_LINKS)) {
            Files.newDirectoryStream(dir).use { paths ->
                paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.sumOf { Files.size(it) }
            }
        } else {
            0L
        }

    private fun indexFile(segment: Path): Path =
        dir.resolve(segment.fileName.toString().removeSuffix(".jsonl") + ".idx")

    private fun stamp(segment: Path): String {
        val attrs = Files.readAttributes(segment, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attrs.isRegularFile) throw IOException("Not a regular segment")
        return "${segment.fileName}|${attrs.size()}|${attrs.lastModifiedTime()}|${attrs.fileKey()}"
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    companion object {
        const val MAX_BYTES = 5120L
    }
}
