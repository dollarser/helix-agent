package com.hilex.runtime.cli.app

import com.hilex.core.model.ModelRequest
import com.hilex.provider.openai.responses.ResponsesRequestEncoder
import com.hilex.provider.openai.responses.ResponsesStreamDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.io.Closeable

internal class GrokSubscriptionModel(
    vault: CliSubscriptionCredentialVault,
    refresh: () -> Unit,
    client: OkHttpClient =
        OkHttpClient
            .Builder()
            .dns(
                okhttp3.Dns {
                    com.hilex.core.policy.network.NativeNetwork
                        .resolve(it)
                },
            ).build(),
) : Closeable {
    private val http =
        SubscriptionHttpModel(
            vault,
            refresh,
            CliSubscriptionProvider.GROK,
            URL,
            ::encodeRequest,
            ::ResponsesStreamDecoder,
            headers = HEADERS,
            client = client,
        )

    fun run(request: ModelRequest) = http.run(request)

    override fun close() = http.close()

    companion object {
        const val BASE_URL = "https://cli-chat-proxy.grok.com/v1"
        const val URL = "$BASE_URL/responses"
        val HEADERS = mapOf("X-XAI-Token-Auth" to "xai-grok-cli", "User-Agent" to "Helix")

        fun encodeRequest(request: ModelRequest): String {
            val base =
                Json
                    .parseToJsonElement(
                        ResponsesRequestEncoder {
                            error("subscription images unsupported")
                        }.encode(request),
                    ).jsonObject
            return buildJsonObject {
                base.forEach { (key, value) -> put(key, value) }
                put("store", false)
            }.toString()
        }
    }
}
