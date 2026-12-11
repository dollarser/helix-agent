package com.hilex.app.provider

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * EV-04 (U4) combined-soak fixture: an in-APK deterministic MCP server on a real `127.0.0.1`
 * socket serving real MCP JSON-RPC (`POST /mcp`), so the REAL `McpAppService` handshake
 * (`testConnection` -> initialize/tools-list) + `McpDynamicToolBridge` + the production
 * dispatcher execute a DETERMINISTIC read against a local server (master plan:58 "固定本地协议服务
 * 提供模型输出，标明不是模型能力评测"). The JSON-RPC response shapes mirror [scripts/hxa100_mcp_fixture.py] (the proven
 * host fixture the real client already accepts).
 *
 * It exposes exactly ONE read-only-looking tool, `fixture_read`, whose `tools/call` returns the
 * fixed text `SYNTHETIC_READ_OK`. The tool is registered by the fixture under a single-segment
 * server id, so the production `McpToolSource` names it `mcp.<serverId>.fixture_read` — the exact
 * tool name the [ScriptedTaskModelServer] is armed to emit. The server never reads a credential
 * and the fixture never logs the request body beyond the JSON-RPC `method`.
 */
internal class InAppMcpServer(
    concurrentRequests: Boolean = false,
    private val readText: String = READ_TEXT,
    private val toolReply: ((JSONObject) -> JSONObject)? = null,
    private val readOnlyHint: Boolean = true,
    private val toolError: JSONObject? = null,
    private val onMethod: (String) -> Unit = {},
) : AutoCloseable {
    private val workers =
        if (concurrentRequests) {
            java.util.concurrent.Executors
                .newFixedThreadPool(2)
        } else {
            null
        }

    private val serverSocket: ServerSocket =
        ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))

    private val running = AtomicBoolean(true)
    private val thread: Thread =
        Thread(
            {
                acceptLoop()
            },
            "helix-ev04-mcp",
        ).also { it.isDaemon = true }

    val port: Int
        get() = serverSocket.localPort

    fun start() {
        thread.start()
    }

    @Suppress("SwallowedException") // a close-on-close is the intended no-op
    override fun close() {
        running.set(false)
        workers?.shutdownNow()
        try {
            serverSocket.close()
        } catch (e: IOException) {
            // already closed
        }
    }

    @Suppress("SwallowedException") // a per-connection failure drops that exchange only; the handshake/turn maps it
    private fun acceptLoop() {
        while (running.get()) {
            val socket =
                try {
                    serverSocket.accept()
                } catch (e: IOException) {
                    break // server socket closed (fixture stop)
                }
            val exchange =
                Runnable {
                    try {
                        socket.use(::handle)
                    } catch (e: Exception) {
                        // A per-connection failure drops that exchange only; the handshake/turn maps it.
                    }
                }
            if (workers == null) exchange.run() else workers.execute(exchange)
        }
    }

    private fun handle(socket: Socket) {
        val (path, body) = readLoopbackRequest(socket.getInputStream())
        val output = socket.getOutputStream()
        respond(output, path, body)
    }

    private fun respond(
        output: OutputStream,
        path: String,
        requestBody: String,
    ) {
        if (path != "/mcp") {
            writeJson(output, 404, "{\"error\":\"not found\"}")
            return
        }
        val request = JSONObject(requestBody)
        val method = request.optString("method", "")
        onMethod(method)
        if (!request.has("id")) {
            // A notification (e.g. `notifications/initialized`) gets a 202 with no body.
            writeJson(output, 202, "")
            return
        }
        val id = request.opt("id")
        val envelope =
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id)
        if (method == "tools/call" && toolError != null) {
            envelope.put("error", toolError)
        } else {
            envelope.put("result", respond(method, request.optJSONObject("params") ?: JSONObject()))
        }
        writeJson(output, 200, envelope.toString())
    }

    @Suppress("UseCheckOrError") // An unexpected request fails this fixture exchange.
    private fun respond(
        method: String,
        params: JSONObject,
    ): Any =
        when (method) {
            "initialize" -> {
                JSONObject()
                    .put("protocolVersion", "2025-03-26")
                    .put("capabilities", JSONObject().put("tools", JSONObject()))
                    .put(
                        "serverInfo",
                        JSONObject().put("name", "helix-ev04-fixture").put("version", "1"),
                    )
            }

            "tools/list" -> {
                JSONObject()
                    .put(
                        "tools",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("name", TOOL_NAME)
                                    .put("description", "Read synthetic fixture data.")
                                    .put(
                                        "inputSchema",
                                        JSONObject()
                                            .put("type", "object")
                                            .put(
                                                "properties",
                                                JSONObject().put("case", JSONObject().put("type", "string")),
                                            ).put("required", JSONArray().put("case"))
                                            .put("additionalProperties", false),
                                    ).put(
                                        "annotations",
                                        JSONObject()
                                            .put("readOnlyHint", readOnlyHint)
                                            .put("destructiveHint", false),
                                    ),
                            ),
                    )
            }

            "tools/call" -> {
                toolReply?.invoke(params.getJSONObject("arguments")) ?: JSONObject()
                    .put(
                        "content",
                        JSONArray().put(JSONObject().put("type", "text").put("text", readText)),
                    ).put("isError", false)
            }

            "resources/list" -> {
                JSONObject().put("resources", JSONArray())
            }

            "prompts/list" -> {
                JSONObject().put("prompts", JSONArray())
            }

            "ping" -> {
                JSONObject()
            }

            else -> {
                throw IllegalStateException("unexpected MCP method: $method")
            }
        }

    companion object {
        /** The single tool the fixture advertises (see [respond]). */
        const val TOOL_NAME: String = "fixture_read"

        /** The fixed read text a `tools/call` returns (the fixture's deterministic "file" content). */
        const val READ_TEXT: String = "SYNTHETIC_READ_OK"
    }
}
