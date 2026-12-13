package com.hilex.app.chat

import com.hilex.app.test.declaredFixtureToolName
import com.hilex.core.model.ProviderProtocol
import com.hilex.tools.framework.TimeNowTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Offline vendor events only: production decoders and dispatchers still process every event. */
internal object SessionInputProtocolStreams {
    const val CALL_ID = "call_protocol"

    fun text(protocol: ProviderProtocol): String =
        when (protocol) {
            ProviderProtocol.OPENAI_CHAT_COMPLETIONS -> {
                textAnswerStream("fixture answer")
            }

            ProviderProtocol.OPENAI_RESPONSES -> {
                responsesText("fixture answer")
            }

            ProviderProtocol.ANTHROPIC_MESSAGES -> {
                anthropicStart() +
                    event("content_block_start", """{"index":0,"content_block":{"type":"text","text":""}}""") +
                    event(
                        "content_block_delta",
                        """{"index":0,"delta":{"type":"text_delta","text":"fixture answer"}}""",
                    ) + anthropicEnd("end_turn")
            }
        }

    fun tool(
        protocol: ProviderProtocol,
        probe: Boolean,
        requestBody: String,
    ): String {
        val name =
            when {
                probe -> "echo"
                protocol == ProviderProtocol.ANTHROPIC_MESSAGES -> "time_now"
                else -> declaredFixtureToolName(requestBody, "time_now", TimeNowTool.descriptor().description)
            }
        val args =
            if (probe) {
                """{"text":"probe"}"""
            } else {
                "{}"
            }
        return when (protocol) {
            ProviderProtocol.OPENAI_CHAT_COMPLETIONS -> toolCallStream(CALL_ID, Json.encodeToString(name), args)
            ProviderProtocol.OPENAI_RESPONSES -> responsesTool(name, args)
            ProviderProtocol.ANTHROPIC_MESSAGES -> anthropicTool(name, args)
        }
    }

    fun responsesText(text: String): String =
        event("response.output_text.delta", buildJsonObject { put("delta", text) }.toString()) + responsesEnd()

    fun responsesTool(
        name: String,
        args: String,
        callId: String = CALL_ID,
    ): String =
        event(
            "response.output_item.added",
            """{"output_index":0,"item":{"id":"fc_protocol","type":"function_call",
                "call_id":${Json.encodeToString(callId)},"name":${Json.encodeToString(name)},"arguments":""}}""",
        ) +
            event(
                "response.function_call_arguments.done",
                buildJsonObject {
                    put("output_index", 0)
                    put("arguments", args)
                }.toString(),
            ) + responsesEnd()

    private fun responsesEnd(): String =
        event(
            "response.completed",
            """{"response":{"status":"completed","usage":{"input_tokens":10,"output_tokens":2}}}""",
        )

    fun anthropicTool(
        name: String,
        args: String,
    ): String =
        anthropicStart() +
            event(
                "content_block_start",
                """{"index":0,"content_block":{"type":"tool_use","id":"$CALL_ID","name":"$name"}}""",
            ) +
            event(
                "content_block_delta",
                buildJsonObject {
                    put("index", 0)
                    put(
                        "delta",
                        buildJsonObject {
                            put("type", "input_json_delta")
                            put("partial_json", args)
                        },
                    )
                }.toString(),
            ) + anthropicEnd("tool_use")

    private fun anthropicStart(): String =
        event(
            "message_start",
            """{"message":{"id":"msg_protocol","type":"message","role":"assistant",
                "content":[],"usage":{"input_tokens":10,"output_tokens":1}}}""",
        )

    private fun anthropicEnd(reason: String): String =
        event("content_block_stop", """{"index":0}""") +
            event(
                "message_delta",
                """{"delta":{"stop_reason":"$reason"},"usage":{"output_tokens":2}}""",
            ) + event("message_stop", "{}")

    private fun event(
        type: String,
        fields: String,
    ): String {
        val payload =
            buildJsonObject {
                put("type", type)
                Json.parseToJsonElement(fields).jsonObject.forEach { (key, value) -> put(key, value) }
            }
        return "event: $type\ndata: $payload\n\n"
    }
}
