package com.hilex.app.ui

import androidx.compose.runtime.saveable.listSaver
import com.hilex.app.plugin.PluginService
import com.hilex.app.plugin.PluginSetupReason
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource

internal val skillKeySaver =
    listSaver<SkillKey?, String>(
        save = { key -> key?.let { listOf(it.source.name, it.name, it.snapshotHash, it.ownerId) }.orEmpty() },
        restore = { if (it.isEmpty()) null else SkillKey(SkillSource.valueOf(it[0]), it[1], it[2], it[3]) },
    )

internal data class SkillUseContext(
    val initial: SkillKey? = null,
    val plugins: PluginService? = null,
    val configure: (String, PluginSetupReason?) -> Unit = { _, _ -> },
    val canApply: () -> Boolean = { true },
)

internal data class StandaloneSkillUseHost(
    val repository: com.hilex.extensions.skills.SkillRepository?,
    val plugins: PluginService,
    val invoke: (suspend (String, com.hilex.extensions.skills.UserSkillActivation) -> Boolean)?,
    val configure: (String, PluginSetupReason?) -> Unit,
)
