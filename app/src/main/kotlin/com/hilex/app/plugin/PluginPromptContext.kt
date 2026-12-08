package com.hilex.app.plugin

import com.hilex.extensions.plugin.PluginContentContribution

/** One request's presentation facts, never passed to execution admission. */
data class PluginPromptContext(
    val contributions: List<PluginContentContribution>,
    val readiness: PluginReadinessContext,
    val readableSkills: List<com.hilex.extensions.skills.SkillKey>,
)
