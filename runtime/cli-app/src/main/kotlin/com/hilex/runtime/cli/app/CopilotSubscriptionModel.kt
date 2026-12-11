package com.hilex.runtime.cli.app

import com.hilex.core.model.ModelRequest
import com.hilex.provider.openai.chat.ChatCompletionsRequestEncoder
import com.hilex.provider.openai.chat.ChatCompletionsStreamDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import java.io.Closeable

/** Experimental fixed Copilot endpoint; no credential leaves this Runtime UID. */
internal class CopilotSubscriptionModel(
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
            CliSubscriptionProvider.COPILOT,
            URL,
            ::encodeRequest,
            { ChatCompletionsStreamDecoder(awaitOptionalUsage = true) },
            headers = HEADERS,
            client = client,
        )

    fun run(request: ModelRequest) = http.run(request)

    override fun close() = http.close()

    companion object {
        val HEADERS =
            mapOf(
                "User-Agent" to "GitHubCopilotChat/0.35.0",
                "Editor-Version" to "vscode/1.107.0",
                "Editor-Plugin-Version" to "copilot-chat/0.35.0",
                "Copilot-Integration-Id" to "vscode-chat",
            )
        const val URL = "https://api.githubcopilot.com/chat/completions"

        fun encodeRequest(request: ModelRequest): String {
            val base =
                Json
                    .parseToJsonElement(
                        ChatCompletionsRequestEncoder {
                            error("subscription images unsupported")
                        }.encode(request),
                    ).jsonObject
            return buildJsonObject {
                base.forEach { (key, value) -> put(if (key == "max_tokens") "max_completion_tokens" else key, value) }
            }.toString()
        }
    }
}
