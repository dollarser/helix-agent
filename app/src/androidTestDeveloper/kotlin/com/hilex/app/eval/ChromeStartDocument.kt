package com.hilex.app.eval

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.UUID

internal class ChromeStartDocument : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 100 }
    private val path = "/${UUID.randomUUID()}"
    val url = "http://127.0.0.1:${server.localPort}$path"
    val marker = "Welcome ${UUID.randomUUID()}"
    private val body = "<!doctype html><title>Start</title><h1>$marker</h1>".toByteArray()

    fun serveNext(): Boolean {
        val client =
            try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                return false
            }
        return client.use { socket ->
            socket.soTimeout = 1000
            try {
                respond(socket)
            } catch (_: SocketTimeoutException) {
                false // Idle speculative connection.
            } catch (_: SocketException) {
                false // Chrome abandoned this connection and can reconnect.
            }
        }
    }

    private fun respond(socket: Socket): Boolean {
        val reader = socket.getInputStream().bufferedReader()
        val request = reader.readLine() ?: return false
        while (!reader.readLine().isNullOrEmpty()) Unit
        val matched = request.substringBeforeLast(' ') == "GET $path"
        val status = if (matched) "200 OK" else "404 Not Found"
        val size = if (matched) body.size else 0
        val headers =
            "HTTP/1.1 $status\r\nContent-Type: text/html\r\nCache-Control: no-store\r\n" +
                "Connection: close\r\nContent-Length: $size\r\n\r\n"
        socket.getOutputStream().apply {
            write(headers.toByteArray())
            if (matched) write(body)
            flush()
        }
        return matched
    }

    override fun close() = server.close()
}
