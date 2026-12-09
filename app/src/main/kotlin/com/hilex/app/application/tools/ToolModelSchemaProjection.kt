package com.hilex.app.application.tools

import com.hilex.core.model.ModelToolSchema
import com.hilex.extensions.skills.SkillTools
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolOrigin

/** One model-facing contract for exposure accounting and request assembly; never an execution binding. */
internal object ToolModelSchemaProjection {
    fun project(
        descriptor: ToolDescriptor,
        skills: Map<String, com.hilex.extensions.skills.SkillKey> = emptyMap(),
    ): ModelToolSchema {
        val schema = FileToolArguments.modelSchema(descriptor)
        val model =
            when {
                SkillReadArguments.handles(descriptor) -> {
                    SkillReadArguments.project(schema, skills)
                }

                descriptor.origin == ToolOrigin.BuiltInOrigin && descriptor.name.value == SkillTools.LIST -> {
                    schema.copy(skillReadBindings = SkillReadArguments.bindings(skills))
                }

                else -> {
                    schema
                }
            }
        return ToolPresentationMetadata.project(descriptor, model)
    }
}
