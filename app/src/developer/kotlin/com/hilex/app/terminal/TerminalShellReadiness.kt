package com.hilex.app.terminal

import com.hilex.runtime.proot.core.PtyOutputBuffer
import com.hilex.runtime.proot.core.PtySessionRecord.Phase
import com.hilex.runtime.proot.ipc.PtySessionKey
import com.hilex.runtime.proot.ipc.PtySessionReply
import java.io.ByteArrayOutputStream

/** READ supplies both the live process state and the bytes from that PTY. */
internal fun awaitShellPrompt(
    key: PtySessionKey,
    read: (String?) -> PtySessionReply,
    clock: () -> Long = System::nanoTime,
    pause: () -> Unit = { Thread.sleep(25) },
): PtySessionReply {
    val deadline = clock() + 15_000_000_000L
    var cursor: String? = null
    var tail = ""
    var preview: ByteArrayOutputStream? = ByteArrayOutputStream()
    var gap = false
    while (clock() < deadline) {
        val reply = read(cursor)
        val record = checkNotNull(reply.record) { "SHELL_START_UNCONFIRMED" }
        check(key.matches(record) && reply.outcome == "OK") { "SHELL_START_UNCONFIRMED" }
        check(record.phase == Phase.STARTING || record.phase == Phase.RUNNING) { "SHELL_START_FAILED" }
        val page = checkNotNull(reply.page) { "SHELL_START_UNCONFIRMED" }
        check(!page.eof) { "SHELL_START_FAILED" }
        if (page.gapBefore) {
            tail = ""
            preview = ByteArrayOutputStream()
            gap = true
        }
        tail = (tail + page.bytes.toString(Charsets.UTF_8)).takeLast(256)
        preview = preview?.takeIf { it.size() + page.bytes.size <= PtyOutputBuffer.CHUNK_BYTES }
        preview?.write(page.bytes)
        if (record.phase == Phase.RUNNING && tail.contains("/workspace$ ")) {
            return reply.copy(page = preview?.let { page.copy(bytes = it.toByteArray(), gapBefore = gap) })
        }
        cursor = page.cursor
        pause()
    }
    error("SHELL_START_TIMEOUT")
}
