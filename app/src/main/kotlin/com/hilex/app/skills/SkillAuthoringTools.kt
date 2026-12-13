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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.seconds

internal object SkillAuthoringTools {
    fun register(
        registry: ToolRegistry,
        service: SkillAuthoringService,
    ) {
        val descriptor =
            ToolDescriptor(
                name = ToolName("skills_preview"),
                version = ToolVersion(1),
                description =
                    "Validate an authored or imported Workspace Skill directory/ZIP. " +
                        "Return its previewId and file manifest for skills_install; does not install or enable.",
                inputSchema = Json.parseToJsonElement(INPUT).jsonObject,
                outputSchema = Json.parseToJsonElement(OUTPUT).jsonObject,
                operationClass = ToolOperationClass.READ_ONLY,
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
                        val prepared =
                            service.prepareInstall(
                                path,
                                requireNotNull(call.sessionId),
                            ) { call.cancel.isCancelled() }
                        val preview = prepared.preview
                        ToolExecutorResult.Completed(
                            buildJsonObject {
                                put("name", JsonPrimitive(preview.name))
                                put("description", JsonPrimitive(preview.description))
                                put("compatibility", JsonPrimitive(preview.compatibility.orEmpty()))
                                put("declaredAllowedTools", JsonPrimitive(preview.declaredAllowedTools.orEmpty()))
                                put("previewId", JsonPrimitive(prepared.previewId))
                                put("path", JsonPrimitive(path))
                                put(
                                    "files",
                                    JsonArray(
                                        preview.files.map { file ->
                                            buildJsonObject {
                                                put("path", JsonPrimitive(file.relativePath))
                                                put("sizeBytes", JsonPrimitive(file.sizeBytes))
                                                put("kind", JsonPrimitive(file.kind.name))
                                            }
                                        },
                                    ),
                                )
                            },
                        )
                    } catch (failure: com.hilex.extensions.skills.InvalidSkillException) {
                        ToolExecutorResult.Failed("SKILL_PREVIEW_FAILED: ${failure.message.orEmpty().take(512)}")
                    } catch (failure: com.hilex.extensions.skills.InvalidSkillImportException) {
                        if (call.cancel.isCancelled()) {
                            ToolExecutorResult.Cancelled
                        } else {
                            val validation = failure.cause as? com.hilex.extensions.skills.InvalidSkillException
                            ToolExecutorResult.Failed(
                                "SKILL_PREVIEW_FAILED: " +
                                    (
                                        validation?.message?.take(512)
                                            ?: "check source path, archive layout and byte limits"
                                    ),
                            )
                        }
                    } catch (_: Exception) {
                        if (call.cancel.isCancelled()) {
                            ToolExecutorResult.Cancelled
                        } else {
                            ToolExecutorResult.Failed(
                                "SKILL_PREVIEW_FAILED: check source path, archive layout and byte limits",
                            )
                        }
                    }
            },
        )
    }

    private const val INPUT = """{
      "type":"object","properties":{"path":{"type":"string","minLength":1,"maxLength":512}},
      "required":["path"],"additionalProperties":false
    }"""
    private const val OUTPUT = """{
      "type":"object","properties":{
        "name":{"type":"string"},"previewId":{"type":"string"},"path":{"type":"string"},
        "description":{"type":"string"},"compatibility":{"type":"string"},"declaredAllowedTools":{"type":"string"},
        "files":{"type":"array","items":{"type":"object","properties":{
          "path":{"type":"string"},"sizeBytes":{"type":"integer"},
          "kind":{"type":"string"}},"required":["path","sizeBytes","kind"]}}
      },"required":["name","previewId","path","files"],"additionalProperties":false
    }"""
}
