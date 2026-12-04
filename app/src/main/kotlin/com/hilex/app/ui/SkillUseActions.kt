package com.hilex.app.ui

import com.hilex.extensions.skills.UserSkillActivation

internal data class SkillUseActions(
    val context: SkillUseContext,
    val invoke: (suspend (UserSkillActivation) -> Boolean)?,
    val dismiss: () -> Unit,
    val completed: () -> Unit = dismiss,
)
