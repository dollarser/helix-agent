package com.helix.extensions.documents

import java.io.InputStream
import java.util.ArrayDeque

internal fun pptValid(condition: Boolean) = checkDocument(condition, "MALFORMED_DOCUMENT")

internal fun pptBound(condition: Boolean) = checkDocument(condition, "RESOURCE_LIMIT")

internal fun ByteArray.pptU16(p: Int): Int = (this[p].toInt() and 255) or ((this[p + 1].toInt() and 255) shl 8)

internal fun ByteArray.pptInt(p: Int): Int = pptU16(p) or (pptU16(p + 2) shl 16)

/** MS-CFB v3/v4. Accept only named streams directly below the root, never embedded OLE objects. */
internal class PptBinaryCompound(
    source: InputStream,
) {
    private val header = ByteArray(512)
    private val sectors = ArrayList<ByteArray>()
    private val sectorSize: Int
    private val used: BooleanArray
    private val fat: IntArray
    private val miniFat: IntArray
    private val miniStream: ByteArray
    private val miniUsed: BooleanArray
    private val entries = HashMap<String, Entry>()

    init {
        pptValid(source.fill(header) == header.size)
        checkDocument(
            header.copyOf(8).contentEquals(byteArrayOf(-48, -49, 17, -32, -95, -79, 26, -31)),
            "UNSUPPORTED_FORMAT",
        )
        val major = header.pptU16(26)
        val shift = header.pptU16(30)
        pptValid((major == 3 && shift == 9) || (major == 4 && shift == 12))
        pptValid(header.pptU16(28) == 65534 && header.pptU16(32) == 6 && header.pptInt(56) == 4096)
        sectorSize = 1 shl shift
        val padding = ByteArray(sectorSize - header.size)
        pptValid(source.fill(padding) == padding.size)
        while (true) {
            val sector = ByteArray(sectorSize)
            val count = source.fill(sector)
            if (count == 0) break
            pptBound((sectors.size + 2L) * sectorSize <= DocumentLimits.SOURCE_BYTES)
            pptValid(count == sectorSize)
            sectors.add(sector)
        }
        used = BooleanArray(sectors.size)
        fat = loadFat()
        val directory = chain(header.pptInt(48), fat, used, 4096 * 128 / sectorSize)
        pptValid(directory.isNotEmpty() && (major == 3 || directory.size == header.pptInt(40)))
        val root = loadDirectory(collect(directory, directory.size * sectorSize), major)
        val miniCount = header.pptInt(64)
        pptValid(miniCount in 0..sectors.size)
        val miniChain = chain(header.pptInt(60), fat, used, miniCount)
        pptValid(miniChain.size == miniCount)
        miniFat =
            IntArray(miniCount * sectorSize / 4) { index ->
                sectors[miniChain[index / (sectorSize / 4)]].pptInt(index * 4 % sectorSize)
            }
        miniStream = regular(root)
        miniUsed = BooleanArray((miniStream.size + 63) / 64)
    }

    fun stream(name: String): ByteArray {
        val item = entries[name] ?: throw DocumentException("UNSUPPORTED_FORMAT")
        if (item.size >= 4096) return regular(item)
        val count = (item.size + 63) / 64
        val ids = chain(item.start, miniFat, miniUsed, count)
        pptValid(ids.size == count)
        val out = ByteArray(item.size)
        ids.forEachIndexed { i, id ->
            val n = minOf(64, out.size - i * 64)
            pptValid(id * 64 <= miniStream.size - n)
            miniStream.copyInto(out, i * 64, id * 64, id * 64 + n)
        }
        return out
    }

    private fun loadFat(): IntArray {
        val count = header.pptInt(44)
        val perSector = sectorSize / 4
        pptValid(count in 1..sectors.size && count.toLong() * perSector >= sectors.size)
        val ids = ArrayList<Int>()
        val difat = ArrayList<Int>()

        fun accept(id: Int) {
            if (id != -1) {
                pptValid(ids.size < count && id in sectors.indices && !used[id])
                used[id] = true
                ids.add(id)
            }
        }
        for (i in 0 until 109) accept(header.pptInt(76 + i * 4))
        var next = header.pptInt(68)
        val extra = header.pptInt(72)
        pptValid(extra in 0..sectors.size)
        repeat(extra) {
            pptValid(next in sectors.indices && !used[next])
            used[next] = true
            difat.add(next)
            val block = sectors[next]
            for (i in 0 until perSector - 1) accept(block.pptInt(i * 4))
            next = block.pptInt(sectorSize - 4)
        }
        pptValid(next == END && ids.size == count)
        val table = IntArray(sectors.size) { sectors[ids[it / perSector]].pptInt(it * 4 % sectorSize) }
        pptValid(ids.all { table[it] == -3 } && difat.all { table[it] == -4 })
        return table
    }

    private fun loadDirectory(
        bytes: ByteArray,
        major: Int,
    ): Entry {
        fun entry(offset: Int): Entry {
            val size = bytes.pptInt(offset + 120)
            pptValid(size >= 0 && (major == 3 || bytes.pptInt(offset + 124) == 0))
            pptBound(size.toLong() <= DocumentLimits.SOURCE_BYTES)
            return Entry(bytes.pptInt(offset + 116), size)
        }
        pptValid(bytes[66].toInt() == 5)
        val seen = BooleanArray(bytes.size / 128)
        seen[0] = true
        val pending = ArrayDeque<Int>()
        pending.add(bytes.pptInt(76))
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (id == -1) continue
            pptValid(id in seen.indices && !seen[id])
            seen[id] = true
            val p = id * 128
            val type = bytes[p + 66].toInt()
            pptValid(type == 1 || type == 2)
            pending.add(bytes.pptInt(p + 68))
            pending.add(bytes.pptInt(p + 72))
            val n = bytes.pptU16(p + 64)
            pptValid(n in 2..64 && n % 2 == 0 && bytes.pptU16(p + n - 2) == 0)
            val name = String(bytes, p, n - 2, Charsets.UTF_16LE)
            if (type == 2 && name in setOf("Current User", "PowerPoint Document")) {
                pptValid(entries.put(name, entry(p)) == null)
            }
            checkDocument(name != "EncryptedPackage", "ENCRYPTED_OR_UNSUPPORTED_SECURITY")
        }
        return entry(0)
    }

    private fun regular(item: Entry): ByteArray {
        val count = (item.size + sectorSize - 1) / sectorSize
        val ids = chain(item.start, fat, used, count)
        pptValid(ids.size == count)
        return collect(ids, item.size)
    }

    private fun collect(
        ids: List<Int>,
        size: Int,
    ): ByteArray =
        ByteArray(size).also { out ->
            ids.forEachIndexed { index, id ->
                val offset = index * sectorSize
                sectors[id].copyInto(out, offset, 0, minOf(sectorSize, size - offset))
            }
        }

    private fun chain(
        start: Int,
        table: IntArray,
        claimed: BooleanArray,
        limit: Int,
    ): List<Int> {
        val ids = ArrayList<Int>()
        var id = start
        while (id != END) {
            pptValid(id in claimed.indices && id in table.indices && !claimed[id])
            pptBound(ids.size < limit)
            claimed[id] = true
            ids.add(id)
            id = table[id]
        }
        return ids
    }

    private data class Entry(
        val start: Int,
        val size: Int,
    )

    private companion object {
        const val END = -2

        fun InputStream.fill(bytes: ByteArray): Int {
            var offset = 0
            while (offset < bytes.size) {
                val n = read(bytes, offset, bytes.size - offset)
                if (n < 0) break
                pptValid(n > 0)
                offset += n
            }
            return offset
        }
    }
}
