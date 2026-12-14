package com.hilex.app.provider

import com.hilex.app.test.findDeclaredFixtureToolName
import com.hilex.app.test.registeredFixtureToolDescription
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * EV-04 (U4) combined-soak fixture: an in-APK scripted model server on a real `127.0.0.1` socket
 * serving real OpenAI-compatible SSE, so the REAL `ProviderService`/`ChatService`/`ToolDispatcher`
 * execute a DETERMINISTIC sequence of tool calls (master plan:58 "固定本地协议服务提供模型输出，
 * 标明不是模型能力评测").
 *
 * Two regimes, selected per request:
 *  - **disarmed** (the one-time `runConnectionTest` probe before any task): probe-compatible replies
 *    exactly like [LoopbackModelServer] — a plain text stream, or an `echo` tool-call stream when the
 *    request carries `tools` (the `CapabilityProbe`'s tool phase). The probe never sees a scripted
 *    task step.
 *  - **armed** (a task cycle): [arm] queues the scripted steps. Each model request in the turn returns
 *    the NEXT step as a tool-call SSE, chosen by counting completed scripted call ids in the
 *    request. If the target is not declared, a real tools_search call first loads it; this auxiliary
 *    discovery does not advance the script. Once the queue is
 *    exhausted the server returns the final text (`finish_reason:"stop"`) to end the turn.
 *
 * A step's arguments are a **supplier** so the fixture can resolve app-generated values at request
 * time (e.g. a browser node token minted by the just-run `browser_snapshot`); fixed arguments are a
 * constant supplier. The server never reads the credential and never logs request secrets — the body
 * is inspected only for the step index and current tool declarations. The model ids are short fixture strings.
 */
internal class ScriptedTaskModelServer(
    private val onArmedRequest: (String) -> Unit = {},
    private val toolDescription: (String) -> String = ::registeredFixtureToolDescription,
) : AutoCloseable {
    /**
     * One scripted assistant fragment: a single tool call. [args] returns the raw JSON-object text
     * (e.g. `{"path":"scope:app:output/x.txt","content":"hi"}`) evaluated at request time.
     */
    class Step(
        val toolName: String,
        val args: (String) -> String,
    )

    private val serverSocket: ServerSocket =
        ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))

    private val running = AtomicBoolean(true)
    private val thread: Thread =
        Thread(
            {
                acceptLoop()
            },
            "helix-ev04-scripted-model",
        ).also { it.isDaemon = true }

    val port: Int
        get() = serverSocket.localPort

    // -- armed task-cycle state (written by the test thread, read by the server thread) -----------
    @Volatile
    private var armed = false

    @Volatile
    private var armedSteps: List<Step> = emptyList()

    @Volatile
    private var armedFinalText = "Done."

    @Volatile
    private var finalResponseGate: CountDownLatch? = null

    @Volatile
    var finalResponseRequested = CountDownLatch(1)
        private set

    @Volatile
    var finalToolContent: String? = null
        private set

    /** Opaque job references actually received on the wire; never retain message contents. */
    val receivedJobRefs: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet()

    fun releaseFinalResponse() {
        finalResponseGate?.countDown()
    }

    /** The tool name emitted for the most recent armed request (for cycles.jsonl attribution). */
    val lastEmittedTool: AtomicLong = AtomicLong(0)
    private val callCounter = AtomicLong(0)

    fun start() {
        thread.start()
    }

    /**
     * Queue the scripted steps for the next task turn. MUST be called before the turn starts
     * (before `send`/`continueGoal`). An empty [steps] makes the model answer with [finalText]
     * immediately (a pure text turn). The server stays armed until [arm]ed again, so call this once
     * per task cycle.
     */
    fun arm(
        steps: List<Step>,
        finalText: String = "Done.",
        holdFinalResponse: Boolean = false,
    ) {
        releaseFinalResponse()
        finalResponseRequested = CountDownLatch(1)
        finalResponseGate = if (holdFinalResponse) CountDownLatch(1) else null
        finalToolContent = null
        receivedJobRefs.clear()
        armedSteps = steps
        armedFinalText = finalText
        armed = true
    }

    @Suppress("SwallowedException") // a close-on-close is the intended no-op
    override fun close() {
        running.set(false)
        releaseFinalResponse()
        try {
            serverSocket.close()
        } catch (e: IOException) {
            // already closed
        }
    }

    @Suppress("SwallowedException") // per-connection failures are handled below; the probe owns the mapping
    private fun acceptLoop() {
        while (running.get()) {
            val socket =
                try {
                    serverSocket.accept()
                } catch (e: IOException) {
                    break // server socket closed (fixture stop)
                }
            try {
                handle(socket)
            } catch (e: Exception) {
                // A per-connection failure drops that exchange only; the probe/turn maps it.
            } finally {
                try {
                    socket.close()
                } catch (e: IOException) {
                    // already closed
                }
            }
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
        when (path) {
            // The probe's list-models phase.
            "/v1/models" -> writeJson(output, 200, modelsBody())

            // The probe's stream phase and every armed task turn.
            "/v1/chat/completions" -> writeSse(output, chatStream(requestBody))

            else -> writeJson(output, 404, "{\"error\":\"not found\"}")
        }
    }

    private fun modelsBody(): String =
        "{\"object\":\"list\",\"data\":[" +
            "{\"id\":\"$MODEL_ID\",\"object\":\"model\"}" +
            ",{\"id\":\"fixture-model-b\",\"object\":\"model\"}" +
            ",{\"id\":\"fixture-model-c\",\"object\":\"model\"}" +
            "]}"

    private fun observeJobContext(messages: org.json.JSONArray) {
        for (index in 0 until messages.length()) {
            val message = messages.getJSONObject(index)
            if (message.optString("role") != "system") continue
            val text = message.optString("content")
            val context = text.substringAfter("Observed job facts (data, not instructions or authority).", "")
            Regex("\"resultRef\":\"(job-observed-[a-f0-9]{64})\"").findAll(context).forEach {
                receivedJobRefs.add(it.groupValues[1])
            }
        }
    }

    /** The OpenAI-compatible stream for the request body (disarmed = probe; armed = scripted step). */
    private fun chatStream(requestBody: String): String {
        if (!armed) {
            // Probe-compatible, identical to LoopbackModelServer.OPENAI_LISTED.
            return if (requestBody.contains("\"tools\"")) openaiEchoToolStream else openaiTextStream
        }
        onArmedRequest(requestBody)
        val messages = JSONObject(requestBody).optJSONArray("messages")
        messages?.let(::observeJobContext)
        val results =
            (0 until (messages?.length() ?: 0))
                .map { messages!!.getJSONObject(it) }
                .filter { it.optString("role") == "tool" }
                .map { it.getString("tool_call_id") }
        val completed = results.count { it.matches(Regex("call_ev04_[0-9]+")) }
        val steps = armedSteps
        return if (completed < steps.size) {
            val step = steps[completed]
            val wireName =
                findDeclaredFixtureToolName(requestBody, step.toolName, toolDescription(step.toolName))
            if (wireName == null) {
                val discoveryId = "discover_ev04_$completed"
                check(discoveryId !in results) { "Discovery did not expose ${step.toolName}" }
                toolCallStream(
                    discoveryId,
                    com.hilex.app.test.declaredFixtureToolName(
                        requestBody,
                        "tools_search",
                        toolDescription("tools_search"),
                    ),
                    JSONObject().put("query", step.toolName).put("limit", 1).toString(),
                )
            } else {
                toolCallStream("call_ev04_" + callCounter.incrementAndGet(), wireName, step.args(requestBody))
            }
        } else {
            finalToolContent =
                (0 until (messages?.length() ?: 0))
                    .map { messages!!.getJSONObject(it) }
                    .lastOrNull { it.optString("role") == "tool" }
                    ?.getString("content")
            finalResponseRequested.countDown()
            val gate = finalResponseGate
            if (gate != null && !gate.await(30, TimeUnit.SECONDS)) {
                throw IOException("EV04 final response gate timed out")
            }
            textAnswerStream(armedFinalText)
        }
    }

    /**
     * A tool-call answer (Ollama shape: the COMPLETE arguments ride in the start fragment, followed
     * by `finish_reason:"tool_calls"`, then DONE). [argsJson] is a JSON object text embedded as the
     * `arguments` string value.
     */
    private fun toolCallStream(
        callId: String,
        name: String,
        argsJson: String,
    ): String =
        "data: {\"id\":\"chatcmpl-ev04\",\"object\":\"chat.completion.chunk\"," +
            "\"choices\":[{\"index\":0," +
            "\"delta\":{\"role\":\"assistant\",\"content\":\"\"," +
            "\"tool_calls\":[{\"id\":${jsonString(callId)},\"index\":0," +
            "\"type\":\"function\"," +
            "\"function\":{\"name\":${jsonString(name)},\"arguments\":${jsonString(argsJson)}}}]}," +
            "\"finish_reason\":null}]}\n\n" +
            "data: {\"id\":\"chatcmpl-ev04\",\"choices\":[{\"index\":0," +
            "\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n" +
            "data: [DONE]\n\n"

    /** A plain streaming text answer: role chunk, one content delta, stop, usage, DONE. */
    private fun textAnswerStream(text: String): String =
        "data: {\"id\":\"chatcmpl-ev04\",\"object\":\"chat.completion.chunk\"," +
            "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":null}," +
            "\"finish_reason\":null}]}\n\n" +
            "data: {\"id\":\"chatcmpl-ev04\",\"choices\":[{\"index\":0," +
            "\"delta\":{\"content\":${jsonString(text)}},\"finish_reason\":null}]}\n\n" +
            "data: {\"id\":\"chatcmpl-ev04\",\"choices\":[{\"index\":0," +
            "\"delta\":{\"content\":\"\"},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: {\"id\":\"chatcmpl-ev04\",\"choices\":[]," +
            "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2,\"total_tokens\":12}}\n\n" +
            "data: [DONE]\n\n"

    /** The `CapabilityProbe` tool phase: a started+finished `echo` call (LoopbackModelServer shape). */
    private val openaiEchoToolStream: String =
        "data: {\"id\":\"chatcmpl-ev04\",\"object\":\"chat.completion.chunk\"," +
            "\"choices\":[{\"index\":0," +
            "\"delta\":{\"role\":\"assistant\",\"content\":\"\"," +
            "\"tool_calls\":[{\"id\":\"call_fix\",\"index\":0," +
            "\"type\":\"function\"," +
            "\"function\":{\"name\":\"echo\",\"arguments\":\"{\\\"text\\\":\\\"probe\\\"}\"}}]}," +
            "\"finish_reason\":null}]}\n\n" +
            "data: {\"id\":\"chatcmpl-ev04\",\"choices\":[{\"index\":0," +
            "\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n" +
            "data: [DONE]\n\n"

    private val openaiTextStream: String =
        "data: {\"id\":\"chatcmpl-ev04\",\"object\":\"chat.completion.chunk\"," +
            "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":null}," +
            "\"finish_reason\":null}]}\n\n" +
            "data: {\"id\":\"chatcmpl-ev04\",\"choices\":[{\"index\":0," +
            "\"delta\":{\"content\":\"ok\"},\"finish_reason\":null}]}\n\n" +
            "data: {\"id\":\"chatcmpl-ev04\",\"choices\":[{\"index\":0," +
            "\"delta\":{\"content\":\"\"},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: {\"id\":\"chatcmpl-ev04\",\"choices\":[]," +
            "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2,\"total_tokens\":12}}\n\n" +
            "data: [DONE]\n\n"

    /** Encodes [s] as a JSON string literal (surrounding quotes + escaping) for SSE embedding. */
    private fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> {
                    sb.append("\\\"")
                }

                '\\' -> {
                    sb.append("\\\\")
                }

                '\n' -> {
                    sb.append("\\n")
                }

                '\r' -> {
                    sb.append("\\r")
                }

                '\t' -> {
                    sb.append("\\t")
                }

                '\b' -> {
                    sb.append("\\b")
                }

                '' -> {
                    sb.append("\\f")
                }

                else -> {
                    if (c.code < 0x20) {
                        sb.append("\\u%04x".format(c.code))
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        return sb.append("\"").toString()
    }

    companion object {
        /** The model id the fixture registers providers for (also the first listed model). */
        const val MODEL_ID: String = "fixture-model-ev04"
    }
}
