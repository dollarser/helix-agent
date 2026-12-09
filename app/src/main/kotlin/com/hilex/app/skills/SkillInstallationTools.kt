package com.hilex.app.skills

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

internal object SkillInstallationTools {
    fun register(
        registry: ToolRegistry,
        service: SkillInstallationService,
    ) {
        val descriptor =
            ToolDescriptor(
                name = ToolName("skills_install"),
                version = ToolVersion(1),
                description = "Install a reviewed Workspace Skill using its preview hash. New snapshots stay disabled.",
                inputSchema = Json.parseToJsonElement(INPUT).jsonObject,
                outputSchema = Json.parseToJsonElement(OUTPUT).jsonObject,
                operationClass = ToolOperationClass.LOCAL_MUTATION,
                timeout = 30.seconds,
                maxOutputBytes = 256L * 1024,
                requiredCapabilities = emptySet(),
                idempotency = Idempotency.IDEMPOTENT,
                executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                origin = ToolOrigin.BuiltInOrigin,
                discovery = ToolDiscoveryHints(category = "skills"),
            ).withModelInputShape(fieldDescriptions = true)

        registry.register(
            descriptor,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                    try {
                        val path =
                            call.args
                                .getValue("path")
                                .jsonPrimitive.content
                        val key =
                            service.install(
                                path,
                                call.args
                                    .getValue("expectedHash")
                                    .jsonPrimitive.content,
                            ) {
                                call.cancel.isCancelled()
                            }
                        ToolExecutorResult.Completed(
                            buildJsonObject {
                                put("source", JsonPrimitive(key.source.name))
                                put("name", JsonPrimitive(key.name))
                                put("snapshotHash", JsonPrimitive(key.snapshotHash))
                                put("ownerId", JsonPrimitive(key.ownerId))
                                put("installed", JsonPrimitive(true))
                                put("enabled", JsonPrimitive(service.isEnabled(key)))
                            },
                        )
                    } catch (_: Exception) {
                        ToolExecutorResult.Failed(
                            "SKILL_INSTALL_NOT_CONFIRMED: query skills_list by hash; refresh preview before retry",
                        )
                    }
            },
        )
    }

    private const val INPUT = """{
      "type":"object","properties":{
        "path":{"type":"string","minLength":1,"maxLength":512},
        "expectedHash":{"type":"string","pattern":"^[a-f0-9]{64}$"}},
      "required":["path","expectedHash"],"additionalProperties":false
    }"""
    private const val OUTPUT = """{
      "type":"object","properties":{
        "source":{"type":"string"},"name":{"type":"string"},"snapshotHash":{"type":"string"},"ownerId":{"type":"string"},
        "installed":{"type":"boolean"},"enabled":{"type":"boolean"}
      },"required":["source","name","snapshotHash","ownerId","installed","enabled"],"additionalProperties":false
    }"""
}
