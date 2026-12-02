package com.helix.runtime.cli.app

import com.helix.core.model.ModelErrorCode
import com.helix.core.policy.network.NativeNetwork
import com.helix.runtime.cli.client.CliModelCatalog
import com.helix.runtime.cli.client.CliModelCatalogCodec
import com.helix.runtime.cli.client.CliModelInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

internal class GrokModelCatalog(
    private val vault: CliSubscriptionCredentialVault,
    private val refresh: () -> Unit,
    client: OkHttpClient = OkHttpClient.Builder().dns(Dns { NativeNetwork.resolve(it) }).build(),
) : Closeable {
    private val provider = CliSubscriptionProvider.GROK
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
        return try {
            val initial = snapshot()
            if (initial.session.expiresAtEpochMillis <= System.currentTimeMillis() + 30_000) refresh()
            val current = snapshot()
            check(
                current.revision == initial.revision &&
                    current.session.expiresAtEpochMillis > System.currentTimeMillis(),
            )
            val result = request(current.session.accessToken)
            calls.checkActive()
            check(snapshot().revision == current.revision)
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: GrokOAuthEndpointException) {
            if (failure.permanentlyInvalid) failedStatus(401) else failedStatus(failure.httpCode)
        } catch (_: IllegalStateException) {
            failedStatus(401)
        } catch (_: CharacterCodingException) {
            CliModelCatalog.Failed(ModelErrorCode.PROTOCOL, false)
        } catch (_: IllegalArgumentException) {
            CliModelCatalog.Failed(ModelErrorCode.PROTOCOL, false)
        } catch (_: IOException) {
            calls.checkActive()
            CliModelCatalog.Failed(ModelErrorCode.TRANSPORT, true)
        }
    }

    private fun snapshot(): CliCredentialSnapshot {
        check(vault.contains(provider))
        return try {
            vault.snapshot(provider)
        } catch (_: NoSuchElementException) {
            throw SubscriptionAccountChanged()
        }
    }

    private fun request(token: String): CliModelCatalog {
        val request =
            Request
                .Builder()
                .url("${GrokSubscriptionModel.BASE_URL}/models")
                .apply { GrokSubscriptionModel.HEADERS.forEach { (name, value) -> header(name, value) } }
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $token")
                .build()
        val call = client.newCall(request)
        return calls.using(Closeable { call.cancel() }) {
            call.execute().use { response ->
                if (response.code != 200) return@use failedStatus(response.code)
                val bytes = response.body.source().readBoundedByteArray(CodexSubscriptionSmoke.MAX_CATALOG_BYTES)
                decode(bytes)
            }
        }
    }

    private fun decode(bytes: ByteArray): CliModelCatalog.Listed {
        val root = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        val rows = requireNotNull(root["data"]).jsonArray
        require(rows.size <= 1024)
        val models = rows.mapNotNull { model(it.jsonObject) }
        require(models.distinctBy { it.id }.size == models.size)
        return CliModelCatalog.Listed(models).also { CliModelCatalogCodec.encode(it) }
    }

    private fun model(row: JsonObject): CliModelInfo? {
        val backend = row["api_backend"]?.takeUnless { it == JsonNull }?.jsonPrimitive
        require(backend == null || backend.isString)
        if (backend != null && backend.content != "responses") return null
        val id = requireNotNull(row["id"]).jsonPrimitive
        require(id.isString)
        val efforts =
            row["reasoning_efforts"]
                ?.takeUnless { it == JsonNull }
                ?.jsonArray
                ?.map {
                    val value = requireNotNull(it.jsonObject["value"]).jsonPrimitive
                    require(value.isString)
                    value.content
                }?.filter(CliModelInfo::validEffort)
                ?.distinct()
        val context = row["context_window"]?.takeUnless { it == JsonNull }?.jsonPrimitive
        require(context == null || !context.isString)
        return CliModelInfo(id.content, false, efforts, context?.long)
    }

    private fun failedStatus(status: Int): CliModelCatalog.Failed =
        when (status) {
            401, 403 -> CliModelCatalog.Failed(ModelErrorCode.AUTH, false)
            429 -> CliModelCatalog.Failed(ModelErrorCode.RATE_LIMITED, true)
            in 500..599 -> CliModelCatalog.Failed(ModelErrorCode.SERVER_ERROR, true)
            else -> CliModelCatalog.Failed(ModelErrorCode.HTTP_ERROR, false)
        }

    override fun close() = calls.cancel()
}
