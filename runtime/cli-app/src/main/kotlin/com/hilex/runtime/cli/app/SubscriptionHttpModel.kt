package com.hilex.runtime.cli.app

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.Closeable
import java.util.concurrent.TimeUnit

/** OAuth and network stay in this UID; ordinary Provider wire codecs are shared. */
internal class SubscriptionHttpModel(
    private val vault: CliSubscriptionCredentialVault,
    private val refresh: () -> Unit,
    private val platform: CliSubscriptionProvider,
    private val url: String,
    private val encode: (ModelRequest) -> String,
    private val decoder: () -> com.hilex.provider.api.StreamDecoder,
    private val headers: Map<String, String> = emptyMap(),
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
    private val calls = SubscriptionCancellation()
    private val client =
        client
            .newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()

    fun run(request: ModelRequest): CodexModelExecution =
        when {
            !supportsRequest(request) -> {
                CodexModelExecution(request.model, listOf(ModelEvent.Error(ModelErrorCode.PROTOCOL, false)))
            }

            !vault.contains(platform) -> {
                CodexModelExecution(request.model, listOf(ModelEvent.Error(ModelErrorCode.AUTH, false)))
            }

            else -> {
                send(request)
            }
        }

    private fun supportsRequest(request: ModelRequest): Boolean =
        request.tools.isEmpty() &&
            request.messages.none { message ->
                message.images.isNotEmpty() || message.toolCalls.isNotEmpty() || message.toolCallId != null
            }

    private fun send(request: ModelRequest): CodexModelExecution {
        calls.checkActive()
        // Refresh before sending a model request; an ambiguous POST is never replayed.
        if (vault.load(platform).expiresAtEpochMillis <= System.currentTimeMillis() + 30_000) refresh()
        val session = vault.load(platform)
        val httpRequest =
            Request
                .Builder()
                .url(url)
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .header("Authorization", "Bearer ${session.accessToken}")
                .header("Accept", "text/event-stream")
                .post(encode(request).toRequestBody(CodexSubscriptionModel.JSON))
                .build()
        val call = client.newCall(httpRequest)
        return calls.using(Closeable { call.cancel() }) {
            call.execute().use { response ->
                val events = readSubscriptionEvents(response, decoder())
                calls.checkActive()
                CodexModelExecution(request.model, events)
            }
        }
    }

    override fun close() {
        calls.cancel()
    }
}
