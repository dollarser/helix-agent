package com.hilex.app.eval

import com.hilex.provider.api.wire.SseEvent
import com.hilex.provider.api.wire.SseReader
import com.hilex.provider.api.wire.WireBody
import com.hilex.provider.api.wire.WireResponse
import org.json.JSONObject

/** Hosted calls have no local ToolCallEntity. Observe only the request type and provider completion facts. */
internal class HostedSearch94 {
    @Volatile var admitted = false
        private set

    @Volatile var completed = false
        private set

    @Volatile var browserOffered = false
        private set

    fun observe(
        request: JSONObject,
        response: WireResponse,
    ): WireResponse {
        val tools = request.optJSONArray("tools") ?: org.json.JSONArray()
        val definitions = (0 until tools.length()).mapNotNull { tools.optJSONObject(it) }
        if (definitions.any { it.optString("name").startsWith("browser_") }) browserOffered = true
        if (definitions.none { it.optString("type") == "web_search" }) return response
        admitted = true
        val body =
            object : WireBody by response.body {
                override suspend fun forEachChunk(onChunk: suspend (ByteArray) -> Boolean) {
                    val reader = SseReader()
                    response.body.forEachChunk { chunk ->
                        reader.feed(chunk).forEach(::record)
                        onChunk(chunk)
                    }
                    reader.finish().forEach(::record)
                }
            }
        return WireResponse(response.status, response.headers, body)
    }

    private fun record(event: SseEvent) {
        when (event.type) {
            "response.output_item.done" -> {
                checkItem(json94(event.data).optJSONObject("item"))
            }

            "response.completed" -> {
                val output = json94(event.data).optJSONObject("response")?.optJSONArray("output") ?: return
                for (i in 0 until output.length()) checkItem(output.optJSONObject(i))
            }
        }
    }

    private fun checkItem(item: JSONObject?) {
        if (item?.optString("type") == "web_search_call" && item.optString("status") == "completed") completed = true
    }
}
