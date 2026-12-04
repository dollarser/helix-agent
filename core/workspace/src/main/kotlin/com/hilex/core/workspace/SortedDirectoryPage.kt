package com.hilex.core.workspace

import java.nio.file.Files
import java.nio.file.Path
import java.util.PriorityQueue

/** Skip in bounded blocks: an untrusted Long offset must never size an allocation. */
internal fun sortedDirectoryPage(
    dir: Path,
    offset: Long,
    maxEntries: Int,
    checkpoint: () -> Unit,
): ListResult {
    var skip = offset
    var after: String? = null
    while (true) {
        val block = minOf(skip, 4096L).toInt()
        val limit = if (skip == 0L) maxEntries else block
        val names = PriorityQueue<String>(reverseOrder())
        val count = scanAfter(dir, after, limit, names, checkpoint)
        checkpoint()
        if (count <= skip) return ListResult(emptyList(), false)
        if (skip == 0L) return ListResult(names.sorted(), count > limit)
        after = names.element()
        skip -= block
    }
}

private fun scanAfter(
    dir: Path,
    after: String?,
    limit: Int,
    names: PriorityQueue<String>,
    checkpoint: () -> Unit,
): Long {
    var count = 0L
    Files.newDirectoryStream(dir).use { stream ->
        for (entry in stream) {
            checkpoint()
            val name = entry.fileName.toString()
            if (after != null && name <= after) continue
            count++
            retainName(names, name, limit)
        }
    }
    return count
}

private fun retainName(
    names: PriorityQueue<String>,
    name: String,
    limit: Int,
) {
    if (names.size < limit) {
        names.add(name)
    } else if (limit > 0 && name < names.element()) {
        names.remove()
        names.add(name)
    }
}
