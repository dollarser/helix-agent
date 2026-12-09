package com.hilex.app.terminal

import android.content.Context
import android.os.Binder
import com.hilex.runtime.proot.client.PtySessionClient
import com.hilex.runtime.proot.core.PtyOutputPage
import com.hilex.runtime.proot.ipc.PtySessionKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.hilex.runtime.proot.ipc.PtySessionProtocol as Wire

/** One view's connection, never an Activity reference. Detach closes transport even if its reply is lost. */
internal class ManualTerminalConnection(
    context: Context,
    private val key: PtySessionKey,
    startupPage: PtyOutputPage?,
    private val mayWrite: () -> Boolean,
) : ManualTerminal.Connection {
    private val client = PtySessionClient(context)
    private val output =
        TerminalOutputReader(startupPage) { cursor ->
            checkNotNull(client.request(key, Wire.READ) { it.writeString(cursor) }.page)
        }
    private val death = Binder()
    private val mutex = Mutex()
    private var token: String? = null
    private var closed = false
    private var _isWriter: Boolean = true

    override val isWriter: Boolean
        get() = _isWriter

    // Always close a partially bound transport, then propagate the original failure.
    @Suppress("TooGenericExceptionCaught")
    fun connect(): ManualTerminalConnection {
        try {
            client.connect()
            val reply = client.request(key, Wire.ATTACH) { it.writeStrongBinder(death) }
            token = reply.connection
            val writer = terminalAttachmentIsWriter(reply)
            _isWriter = writer
            return this
        } catch (failure: Exception) {
            try {
                if (token != null) client.request(key, Wire.DETACH) { it.writeString(token) }
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            client.close()
            throw failure
        }
    }

    override suspend fun read(cursor: String?): ManualTerminal.Output =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                check(!closed)
                val page = output.read(cursor)
                ManualTerminal.Output(page.cursor, page.bytes, page.gapBefore, page.eof)
            }
        }

    override suspend fun write(bytes: ByteArray): String =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                check(!closed && isWriter && mayWrite()) { "Write not permitted in observer mode" }
                client
                    .request(key, Wire.WRITE) { data ->
                        data.writeString(token)
                        Wire.writeBytes(data, bytes)
                    }.outcome
            }
        }

    override suspend fun resize(
        rows: Int,
        columns: Int,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(!closed)
            if (!isWriter) return@withContext
            val reply =
                client.request(key, Wire.RESIZE) {
                    it.writeInt(rows)
                    it.writeInt(columns)
                }
            check(reply.outcome == "OK")
        }
    }

    override suspend fun detach() =
        withContext(NonCancellable + Dispatchers.IO) {
            mutex.withLock {
                if (!closed) {
                    closed = true
                    try {
                        if (token != null) {
                            client.request(key, Wire.DETACH) { it.writeString(token) }
                        }
                    } finally {
                        token = null
                        client.close()
                    }
                }
            }
        }
}

internal class TerminalOutputReader(
    private var startupPage: PtyOutputPage?,
    private val readRuntime: (String?) -> PtyOutputPage,
) {
    fun read(cursor: String?): PtyOutputPage {
        val preview = startupPage
        startupPage = null
        return preview?.takeIf { cursor == null } ?: readRuntime(cursor)
    }
}

/** A transport failure is not a valid observer connection. */
internal fun terminalAttachmentIsWriter(reply: com.hilex.runtime.proot.ipc.PtySessionReply): Boolean {
    val record = checkNotNull(reply.record) { reply.outcome }
    check(reply.outcome in setOf("OK", "WRITER_BUSY")) { reply.outcome }
    check(record.phase != com.hilex.runtime.proot.core.PtySessionRecord.Phase.UNKNOWN && record.stopProof == null)
    check(reply.connection != null) { "Missing terminal connection" }
    return reply.outcome == "OK"
}
