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
import java.nio.charset.CharacterCodingException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

internal class ClaudeModelCatalog(
    private val vault: CliSubscriptionCredentialVault,
    client: OkHttpClient = OkHttpClient.Builder().dns(Dns { NativeNetwork.resolve(it) }).build(),
) : Closeable {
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
        val provider = CliSubscriptionProvider.CLAUDE
        if (!vault.contains(provider)) return CliModelCatalog.Failed(ModelErrorCode.AUTH, false)
        return try {
            fetchCurrent(provider)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ClaudeOAuthEndpointException) {
            endpointFailure(failure)
        } catch (_: CharacterCodingException) {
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

    private fun fetchCurrent(provider: CliSubscriptionProvider): CliModelCatalog {
        val initial = vault.snapshot(provider)
        if (initial.session.expiresAtEpochMillis <= System.currentTimeMillis() + 30_000) refresh(provider, initial)
        val current = vault.snapshot(provider)
        check(current.revision == initial.revision)
        val result = fetchSelector(current.session.accessToken)
        calls.checkActive()
        check(vault.contains(provider) && vault.snapshot(provider).revision == current.revision)
        return result
    }

    private fun refresh(
        provider: CliSubscriptionProvider,
        initial: CliCredentialSnapshot,
    ) {
        val transport = OkHttpClaudeOAuthTransport(client.newBuilder().dispatcher(okhttp3.Dispatcher()).build())
        calls.using(transport) {
            try {
                val renewed = it.refresh(initial.session)
                calls.checkActive()
                vault.renew(provider, initial, renewed)
            } catch (failure: ClaudeOAuthEndpointException) {
                if (failure.permanentlyInvalid) vault.logoutIfCurrent(provider, initial)
                throw failure
            }
        }
    }

    private fun fetchSelector(token: String): CliModelCatalog {
        val profile = get(request(ClaudeOAuthProtocol.PROFILE_URL, token).build(), 65536L)
        val org =
            profile
                .getValue("organization")
                .jsonObject
                .getValue("uuid")
                .jsonPrimitive
        require(org.isString && UUID.matches(org.content))
        val orgId = org.content.lowercase()
        val selector =
            request("https://api.anthropic.com/api/organizations/$orgId/model_selector/cc", token)
                .header("x-organization-uuid", orgId)
                .header("anthropic-version", "2023-06-01")
                .header("Content-Type", "application/json")
                .build()
        return decode(get(selector, 2L * 1024 * 1024), orgId)
    }

    private fun request(
        url: String,
        token: String,
    ) = Request.Builder().url(url).header("Authorization", "Bearer $token")

    private fun get(
        request: Request,
        limit: Long,
    ): JsonObject {
        val call = client.newCall(request)
        return calls.using(Closeable { call.cancel() }) {
            call.execute().use { response ->
                if (response.code != 200) throw ClaudeOAuthEndpointException(response.code, null)
                val bytes = response.body.source().readBoundedByteArray(limit)
                Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            }
        }
    }

    private fun decode(
        root: JsonObject,
        orgId: String,
    ): CliModelCatalog {
        root["organization_uuid"]?.let { require(it.jsonPrimitive.content.equals(orgId, ignoreCase = true)) }
        val configs =
            root.getValue("model_selector_config").jsonArray.map { it.jsonObject }.filter {
                it["id"] ==
                    JsonPrimitive("cc")
            }
        if (configs.isEmpty()) return CliModelCatalog.Unsupported
        val rows = configs.single().getValue("models").jsonArray
        val models = rows.mapNotNull { model(it.jsonObject) }
        require(models.size <= CliModelCatalogCodec.MAX_MODELS && models.distinctBy { it.id }.size == models.size)
        return CliModelCatalog.Listed(models)
    }

    private fun selectable(row: JsonObject): Boolean {
        val restricted =
            listOf("disabled", "confidential", "requires_auto_mode").any {
                row[it]?.jsonPrimitive?.boolean ==
                    true
            }
        val versionRestricted =
            row["min_claude_code_version"]?.let { it != kotlinx.serialization.json.JsonNull } == true
        val available = !restricted && !versionRestricted && row["section"] != JsonPrimitive("deprecated")
        val offered = row["offered_on"]
        val firstParty =
            offered == null || offered is kotlinx.serialization.json.JsonNull ||
                JsonPrimitive("first_party") in offered.jsonArray
        return available && firstParty
    }

    private fun model(row: JsonObject): CliModelInfo? {
        if (!selectable(row)) return null
        val id = row.getValue("id").jsonPrimitive
        require(id.isString)
        val runtime = row["runtime"]?.jsonObject
        val efforts =
            runtime
                ?.get("effort_levels")
                ?.jsonArray
                ?.map {
                    it.jsonPrimitive.content
                }?.filter(CliModelInfo::validEffort)
        return CliModelInfo(id.content, false, efforts, runtime?.get("max_input_tokens")?.jsonPrimitive?.long)
    }

    override fun close() = calls.cancel()

    private companion object {
        val UUID = Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")
    }
}

private fun endpointFailure(failure: ClaudeOAuthEndpointException): CliModelCatalog.Failed {
    val code =
        when (failure.httpCode) {
            401, 403 -> ModelErrorCode.AUTH
            429 -> ModelErrorCode.RATE_LIMITED
            in 500..599 -> ModelErrorCode.SERVER_ERROR
            else -> if (failure.permanentlyInvalid) ModelErrorCode.AUTH else ModelErrorCode.HTTP_ERROR
        }
    return CliModelCatalog.Failed(code, code == ModelErrorCode.RATE_LIMITED || code == ModelErrorCode.SERVER_ERROR)
}
