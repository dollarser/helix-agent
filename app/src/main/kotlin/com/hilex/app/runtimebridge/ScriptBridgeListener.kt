package com.hilex.app.runtimebridge

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import com.helix.tools.framework.ToolBridgeEndpoint
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Linux clients connect on their first call. Overlapping jobs share the listener, never their grants. */
internal object ScriptBridgeListener {
    private val leases = ConcurrentHashMap<String, ScriptBridgeSession>()
    private val clients = AtomicInteger()
    private val listener by lazy {
        LocalServerSocket("helix-tools-${UUID.randomUUID().toString().replace("-", "")}").also { socket ->
            thread(isDaemon = true, name = "helix-script-accept") { accept(socket) }
        }
    }

    fun register(session: ScriptBridgeSession): ToolBridgeEndpoint {
        val socketName = listener.localSocketAddress.name
        val proof = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        leases[proof] = session
        return ToolBridgeEndpoint(socketName, proof)
    }

    fun unregister(endpoint: ToolBridgeEndpoint) {
        leases.remove(endpoint.proof)
    }

    private fun accept(listener: LocalServerSocket) {
        while (true) {
            val socket =
                try {
                    listener.accept()
                } catch (_: java.io.IOException) {
                    return
                }
            val owned =
                try {
                    socket.peerCredentials.uid == Process.myUid()
                } catch (_: java.io.IOException) {
                    false
                }
            if (clients.incrementAndGet() <= leases.size * 4 && owned) {
                thread(isDaemon = true, name = "helix-script-socket") {
                    try {
                        socket.use(::route)
                    } finally {
                        clients.decrementAndGet()
                    }
                }
            } else {
                clients.decrementAndGet()
                socket.close()
            }
        }
    }

    private fun route(socket: LocalSocket) {
        try {
            socket.soTimeout = 2_000
            val input = socket.inputStream.buffered()
            val body = readBridgeLine(input)
            val proof =
                Json
                    .parseToJsonElement(body)
                    .jsonObject["proof"]
                    ?.jsonPrimitive
                    ?.content
            val session = proof?.let(leases::get)
            if (session != null && session.serve(socket, input, body)) return
            refuse(socket)
        } catch (_: java.io.IOException) {
            // The peer disconnected or its read deadline elapsed before a complete request.
        } catch (_: IllegalArgumentException) {
            refuse(socket)
        } catch (_: IllegalStateException) {
            refuse(socket)
        }
    }

    private fun refuse(socket: LocalSocket) {
        try {
            val reply = ScriptBridgeProtocol.failure("BRIDGE_REQUEST_OR_PEER_REFUSED")
            socket.outputStream.write((reply + "\n").toByteArray())
            socket.outputStream.flush()
        } catch (_: java.io.IOException) {
            // Peer closed before refusal was delivered.
        }
    }

    private fun readBridgeLine(input: java.io.InputStream): String {
        val bytes = ByteArrayOutputStream()
        while (bytes.size() <= ScriptBridgeProtocol.MAX_BYTES) {
            val value = input.read()
            require(value >= 0) { "BRIDGE_REQUEST_INCOMPLETE" }
            if (value == 10) return bytes.toString(Charsets.UTF_8.name())
            bytes.write(value)
        }
        error("BRIDGE_REQUEST_TOO_LARGE")
    }
}
