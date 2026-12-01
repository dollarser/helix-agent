package com.helix.app.provider

import java.io.InputStream
import java.io.OutputStream

internal data class LoopbackRequest(
    val path: String,
    val body: String,
)

internal fun readLoopbackRequest(input: InputStream): LoopbackRequest {
    val head = StringBuilder()
    while (!head.endsWith("\r\n\r\n")) {
        val byte = input.read()
        if (byte < 0) break
        head.append(byte.toChar())
    }
    val lines = head.split("\r\n")
    val path =
        lines
            .first()
            .split(' ')
            .getOrNull(1)
            .orEmpty()
    var contentLength = 0
    for (line in lines.drop(1)) {
        if (line.startsWith("Content-Length:", ignoreCase = true)) {
            contentLength = line.substringAfter(':').trim().toInt()
        }
    }
    val body = ByteArray(contentLength.coerceAtLeast(0))
    var offset = 0
    while (offset < body.size) {
        val count = input.read(body, offset, body.size - offset)
        if (count < 0) break
        offset += count
    }
    return LoopbackRequest(path, body.decodeToString())
}

internal fun writeJson(
    output: OutputStream,
    status: Int,
    body: String,
) = writeResponse(output, status, "application/json", body)

internal fun writeSse(
    output: OutputStream,
    stream: String,
) = writeResponse(output, 200, "text/event-stream", stream)

private fun writeResponse(
    output: OutputStream,
    status: Int,
    contentType: String,
    body: String,
) {
    val reason =
        when (status) {
            200 -> "OK"
            202 -> "Accepted"
            401 -> "Unauthorized"
            404 -> "Not Found"
            else -> "Status"
        }
    val bytes = body.encodeToByteArray()
    val head =
        "HTTP/1.1 $status $reason\r\n" +
            "Server: helix-fixture\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
    output.write(head.encodeToByteArray())
    output.write(bytes)
    output.flush()
}
