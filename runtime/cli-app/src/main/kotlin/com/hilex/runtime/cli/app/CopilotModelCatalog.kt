package com.hilex.runtime.cli.app

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.policy.network.NativeNetwork
import com.hilex.runtime.cli.client.CliModelCatalog
import com.hilex.runtime.cli.client.CliModelCatalogCodec
import com.hilex.runtime.cli.client.CliModelInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

internal class CopilotModelCatalog(
    private val vault: CliSubscriptionCredentialVault,
    client: OkHttpClient = OkHttpClient.Builder().dns(Dns { NativeNetwork.resolve(it) }).build(),
) : Closeable {
    companion object {
        const val USER_AGENT = "Helix"
    }

    private val calls = SubscriptionCancellation()
    private val client =
        client
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()

    fun fetch(): CliModelCatalog {
        calls.checkActive()
        val provider = CliSubscriptionProvider.COPILOT
        if (!vault.contains(provider)) return CliModelCatalog.Failed(ModelErrorCode.AUTH, false)
        return try {
            val initial = vault.snapshot(provider)
            if (initial.session.expiresAtEpochMillis <= System.currentTimeMillis() + 30_000) {
                val renewed =
                    OkHttpCopilotDeviceTransport(
                        client,
                    ).exchangeForCatalog(initial.session.refreshToken, calls)
                calls.checkActive()
                vault.renew(provider, initial, renewed)
            }
            val current = vault.snapshot(provider)
            check(initial.revision == current.revision)
            val result = request(current.session.accessToken)
            calls.checkActive()
            check(vault.contains(provider) && vault.snapshot(provider).revision == current.revision)
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: CopilotOAuthEndpointException) {
            failedStatus(failure.httpCode)
        } catch (_: java.nio.charset.CharacterCodingException) {
            CliModelCatalog.Failed(ModelErrorCode.PROTOCOL, false)
        } catch (_: IOException) {
            calls.checkActive()
            CliModelCatalog.Failed(ModelErrorCode.TRANSPORT, true)
        } catch (_: IllegalArgumentException) {
            CliModelCatalog.Failed(ModelErrorCode.PROTOCOL, false)
        } catch (_: NoSuchElementException) {
            CliModelCatalog.Failed(ModelErrorCode.PROTOCOL, false)
        } catch (_: IllegalStateException) {
            CliModelCatalog.Failed(ModelErrorCode.AUTH, false)
        }
    }

    private fun request(token: String): CliModelCatalog {
        val request =
            Request
                .Builder()
                .url("https://api.githubcopilot.com/models")
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .header("X-GitHub-Api-Version", "2026-08-01")
                .header("User-Agent", USER_AGENT)
                .build()
        val call = client.newCall(request)
        return calls.using(Closeable { call.cancel() }) {
            call.execute().use { response ->
                if (response.code == 200) {
                    val bytes = response.body.source().readBoundedByteArray(CodexSubscriptionSmoke.MAX_CATALOG_BYTES)
                    decode(Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject)
                } else {
                    failedStatus(response.code)
                }
            }
        }
    }

    override fun close() = calls.cancel()

    private fun failedStatus(status: Int): CliModelCatalog.Failed =
        when (status) {
            401, 403 -> CliModelCatalog.Failed(ModelErrorCode.AUTH, false)
            429 -> CliModelCatalog.Failed(ModelErrorCode.RATE_LIMITED, true)
            in 500..599 -> CliModelCatalog.Failed(ModelErrorCode.SERVER_ERROR, true)
            else -> CliModelCatalog.Failed(ModelErrorCode.HTTP_ERROR, false)
        }

    private fun decode(root: JsonObject): CliModelCatalog.Listed {
        val rows = root.getValue("data").jsonArray
        require(rows.size <= 1024)
        val models = rows.mapNotNull { selectableModel(it.jsonObject) }
        require(models.size <= CliModelCatalogCodec.MAX_MODELS && models.distinctBy { it.id }.size == models.size)
        return CliModelCatalog.Listed(models)
    }

    private fun offeredInPicker(row: JsonObject): Boolean {
        val picker = row["model_picker_enabled"]?.jsonPrimitive?.boolean == true
        val category = row["model_picker_category"]?.jsonPrimitive?.content.orEmpty()
        if (!picker && (category.isBlank() || row["vendor"]?.jsonPrimitive?.content == "Experimental")) return false
        val policy = row["policy"]?.jsonObject
        return if (policy == null) picker else policy["state"]?.jsonPrimitive?.content == "enabled"
    }

    private fun availableForChatCompletions(row: JsonObject): Boolean {
        val endpoints = row["supported_endpoints"]?.jsonArray.orEmpty()
        if (endpoints.isNotEmpty() && JsonPrimitive("/chat/completions") !in endpoints) return false
        // The runtime has no verified plan tier. Policy alone can be enabled for a different plan.
        return row["billing"]
            ?.jsonObject
            ?.get("restricted_to")
            ?.jsonArray
            .isNullOrEmpty()
    }

    private fun selectableModel(row: JsonObject): CliModelInfo? {
        val capabilities = row.getValue("capabilities").jsonObject
        val isChat = capabilities.getValue("type").jsonPrimitive.content == "chat"
        if (!isChat || !offeredInPicker(row) || !availableForChatCompletions(row)) return null
        val supports = capabilities["supports"]?.jsonObject
        val canStream = supports?.get("streaming")?.jsonPrimitive?.boolean != false
        return if (canStream) modelInfo(row, capabilities, supports) else null
    }

    private fun modelInfo(
        row: JsonObject,
        capabilities: JsonObject,
        supports: JsonObject?,
    ): CliModelInfo {
        val efforts =
            supports
                ?.get("reasoning_effort")
                ?.jsonArray
                ?.map { it.jsonPrimitive.content }
                ?.filter { CliModelInfo.validEffort(it) }
                ?.distinct()
        val limits = capabilities["limits"]?.jsonObject
        val id = row.getValue("id").jsonPrimitive
        require(id.isString)
        return CliModelInfo(id.content, false, efforts, limits?.get("max_context_window_tokens")?.jsonPrimitive?.long)
    }
}
