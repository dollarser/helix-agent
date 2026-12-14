package com.hilex.app.eval

import com.hilex.app.AppContainer
import com.hilex.app.account.BuiltInAccountWire
import com.hilex.app.provider.BuiltInModel
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Observe only accepted built-in requests. Never persist messages, arguments, headers or response bodies. */
private class Live94Wire(
    private val account: BuiltInAccountWire,
    private val onRequest: suspend () -> Unit,
    val hosted: HostedSearch94?,
) : WireClient {
    val delivered = ConcurrentHashMap<String, String>()

    override suspend fun open(request: WireRequest): WireResponse {
        if (request.method != "POST" ||
            request.url !in setOf(BuiltInModel.RESPONSES_URL, BuiltInModel.GENERATION_URL)
        ) {
            return account.newInvocation().open(request)
        }
        val body = JSONObject(requireNotNull(request.body).toString(Charsets.UTF_8))
        val messages = observedMessages(body)
        val records = mutableMapOf<String, String>()
        if (body.optString("model") == BuiltInModel.MODEL_ID) {
            for (i in 0 until messages.length()) {
                val message = messages.getJSONObject(i)
                if (message.optString("role") != "tool") continue
                val parts = message.optJSONArray("content")
                val content =
                    if (parts == null) {
                        message.optString("content")
                    } else {
                        (0 until parts.length()).joinToString(
                            "\n",
                        ) { parts.optJSONObject(it)?.optString("text").orEmpty() }
                    }
                val marker = "\nDelivery facts:"
                val ref = json94(content.substringAfterLast(marker, "")).optString("callRef")
                if (ref.isNotBlank()) records[ref] = content.substringBeforeLast(marker).replace("\\/", "/")
            }
        }
        onRequest()
        val response = account.newInvocation().open(request)
        return if (response.status in 200..299) {
            records.forEach { (ref, content) -> delivered.putIfAbsent(ref, content) }
            hosted?.observe(body, response) ?: response
        } else {
            response
        }
    }
}

internal class Live94Delivery(
    c: AppContainer,
    hosted: HostedSearch94? = null,
    onRequest: suspend () -> Unit = {},
) {
    private val factory = requireNotNull(field(c.providerService, "factory").get(c.providerService))
    private val field = field(factory, "builtInWire")

    private fun field(
        owner: Any,
        name: String,
    ) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    private val original = field.get(factory) as BuiltInAccountWire
    private val wire = Live94Wire(original, onRequest, hosted)

    fun observe() = field.set(factory, wire)

    fun restore() {
        if (field.get(factory) === wire) field.set(factory, original)
        wire.delivered.clear()
    }

    fun accepted(ref: String) = wire.delivered[ref]?.startsWith("[SUCCEEDED] ") == true

    fun content(ref: String) = wire.delivered[ref].orEmpty()
}
