package com.hilex.app.plugin

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.seconds

internal object PluginInstallationTools {
    fun register(
        registry: ToolRegistry,
        service: PluginInstallationService,
    ) {
        for (install in listOf(false, true)) {
            val descriptor =
                ToolDescriptor(
                    name = ToolName(if (install) "plugins_install" else "plugins_preview"),
                    version = ToolVersion(1),
                    description =
                        if (install) {
                            "Install the complete plugin package reviewed by plugins_preview using its exact hash. " +
                                "A package may contain MCP connectors, skills and metadata; " +
                                "installation does not connect endpoints."
                        } else {
                            "Inspect a workspace plugin directory/JSON/ZIP without installing it. " +
                                "Returns the package hash, MCP connectors, skills and diagnostics for review."
                        },
                    inputSchema = Json.parseToJsonElement(if (install) INPUT else PREVIEW_INPUT).jsonObject,
                    outputSchema = Json.parseToJsonElement(if (install) OUTPUT else PREVIEW_OUTPUT).jsonObject,
                    operationClass = if (install) ToolOperationClass.LOCAL_MUTATION else ToolOperationClass.READ_ONLY,
                    timeout = 30.seconds,
                    maxOutputBytes = 256L * 1024,
                    requiredCapabilities = emptySet(),
                    idempotency = Idempotency.IDEMPOTENT,
                    executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                    origin = ToolOrigin.BuiltInOrigin,
                    discovery = ToolDiscoveryHints(category = "plugins"),
                ).withModelInputShape(fieldDescriptions = true)

            registry.register(
                descriptor,
                object : ToolExecutor {
                    @Suppress("TooGenericExceptionCaught") // Do not expose package text or credentials.
                    override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                        try {
                            val path =
                                call.args
                                    .getValue("path")
                                    .jsonPrimitive.content
                            val output =
                                if (install) {
                                    val record =
                                        service.install(
                                            path,
                                            call.args
                                                .getValue("expectedHash")
                                                .jsonPrimitive.content,
                                        ) {
                                            call.cancel.isCancelled()
                                        }
                                    buildJsonObject {
                                        put("id", JsonPrimitive(record.id))
                                        put("name", JsonPrimitive(record.name))
                                        put("hash", JsonPrimitive(record.hash))
                                        put("installed", JsonPrimitive(true))
                                        put(
                                            "diagnostics",
                                            kotlinx.serialization.json.JsonArray(
                                                record.componentDiagnostics.map { it.modelFacts() },
                                            ),
                                        )
                                    }
                                } else {
                                    val bundle = service.preview(path) { call.cancel.isCancelled() }
                                    previewOutput(bundle, path, service.installedId(bundle))
                                }
                            ToolExecutorResult.Completed(output)
                        } catch (failure: Exception) {
                            val reason =
                                if (failure.message == MCP_NAMESPACE_CONFLICT) {
                                    "$MCP_NAMESPACE_CONFLICT: update or remove the plugin that owns this MCP namespace"
                                } else {
                                    "PLUGIN_NOT_CONFIRMED: inspect the package with plugins_preview " +
                                        "and retry with its exact hash"
                                }
                            ToolExecutorResult.Failed(reason)
                        }
                },
            )
        }
    }

    private fun previewOutput(
        bundle: com.hilex.extensions.plugin.PluginPackage,
        path: String,
        installedId: String?,
    ) = buildJsonObject {
        put("name", JsonPrimitive(bundle.name))
        put("hash", JsonPrimitive(bundle.contentHash))
        put("source", JsonPrimitive(bundle.source))
        put("installedId", JsonPrimitive(installedId.orEmpty()))
        put("path", JsonPrimitive(path))
        put(
            "endpoints",
            kotlinx.serialization.json.JsonArray(
                bundle.endpoints.map { endpoint ->
                    buildJsonObject {
                        put("name", JsonPrimitive(endpoint.name))
                        put("url", JsonPrimitive(endpoint.url))
                        put("needsCredential", JsonPrimitive(endpoint.needsCredential))
                    }
                },
            ),
        )
        put(
            "skills",
            kotlinx.serialization.json.JsonArray(
                bundle.skills.map { skill ->
                    buildJsonObject {
                        put("name", JsonPrimitive(skill.directory))
                        put(
                            "files",
                            kotlinx.serialization.json.JsonArray(
                                skill.files.toSortedMap().map { (name, bytes) ->
                                    buildJsonObject {
                                        put("path", JsonPrimitive(name))
                                        put("sizeBytes", JsonPrimitive(bytes.size))
                                    }
                                },
                            ),
                        )
                    }
                },
            ),
        )
        put("diagnostics", kotlinx.serialization.json.JsonArray(bundle.componentDiagnostics.map { it.modelFacts() }))
    }

    private const val DIAGNOSTICS_SCHEMA = """{"type":"array","items":{"type":"object","properties":{
      "domain":{"type":"string","enum":["PACKAGE_SUPPORT"]},
      "code":{"type":"string"},"kind":{"type":"string"},"path":{"type":"string"},
      "state":{"type":"string"},"action":{"type":"string"},"omitted":{"type":"boolean"},
      "requirement":{"type":"string"}},
      "required":["domain","code","kind","path","state","action","omitted","requirement"],
      "additionalProperties":false}}"""

    private const val INPUT = """{
      "type":"object","properties":{
        "path":{"type":"string","minLength":1,"maxLength":512,"description":"Workspace plugin package path: directory, JSON or ZIP."},
        "expectedHash":{"type":"string","pattern":"^[a-f0-9]{64}$","description":"Exact hash returned by plugins_preview for the reviewed package."}},
      "required":["path","expectedHash"],"additionalProperties":false
    }"""
    private const val OUTPUT = """{
      "type":"object","properties":{
        "id":{"type":"string"},"name":{"type":"string"},"hash":{"type":"string"},"installed":{"type":"boolean"},
        "diagnostics":$DIAGNOSTICS_SCHEMA
      },"required":["id","name","hash","installed","diagnostics"],"additionalProperties":false
    }"""
    private const val PREVIEW_INPUT = """{
      "type":"object","properties":{"path":{"type":"string","minLength":1,"maxLength":512,"description":"Workspace plugin package path: directory, JSON or ZIP."}},
      "required":["path"],"additionalProperties":false
    }"""
    private const val PREVIEW_OUTPUT = """{
      "type":"object","properties":{
        "name":{"type":"string"},"hash":{"type":"string"},"source":{"type":"string"},"path":{"type":"string"},
        "installedId":{"type":"string"},
        "endpoints":{"type":"array","items":{"type":"object","properties":{
          "name":{"type":"string"},"url":{"type":"string"},"needsCredential":{"type":"boolean"}},
          "required":["name","url","needsCredential"],"additionalProperties":false}},
        "skills":{"type":"array","items":{"type":"object","properties":{
          "name":{"type":"string"},"files":{"type":"array","items":{"type":"object","properties":{
            "path":{"type":"string"},"sizeBytes":{"type":"integer"}},"required":["path","sizeBytes"]}}},
          "required":["name","files"]}},
        "diagnostics":$DIAGNOSTICS_SCHEMA
      },"required":["name","hash","source","path","endpoints","skills","diagnostics"],"additionalProperties":false
    }"""
}
