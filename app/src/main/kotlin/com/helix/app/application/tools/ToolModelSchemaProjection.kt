package com.helix.app.application.tools

import com.helix.core.model.ModelToolSchema
import com.helix.tools.framework.ToolDescriptor

/** One model-facing contract for exposure accounting and request assembly; never an execution binding. */
internal object ToolModelSchemaProjection {
    fun project(
        descriptor: ToolDescriptor,
        skills: Map<String, com.helix.extensions.skills.SkillKey> = emptyMap(),
    ): ModelToolSchema {
        val schema = FileToolArguments.modelSchema(descriptor)
        val model = if (SkillReadArguments.handles(descriptor)) SkillReadArguments.project(schema, skills) else schema
        return ToolPresentationMetadata.project(descriptor, model)
    }
}
