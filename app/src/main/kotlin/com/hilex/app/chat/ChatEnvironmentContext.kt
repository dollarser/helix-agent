package com.hilex.app.chat

import com.hilex.core.model.AgentMode
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.workspace.FileScopePath

/** Only packaged, allowlisted templates can become harness system instructions. */
internal object ChatEnvironmentContext {
    fun messages(
        directory: FileScopePath,
        mode: AgentMode,
        fileToolsAvailable: Boolean,
    ): List<ModelMessage> {
        val selected =
            buildList {
                add("base")
                if (fileToolsAvailable) add("files")
                if (mode == AgentMode.PLAN) add("plan")
                if (fileToolsAvailable) add("directory")
            }
        return selected.map { name ->
            val text =
                checkNotNull(javaClass.getResourceAsStream("/prompts/$name.md")) {
                    "Missing packaged prompt: $name"
                }.bufferedReader().use { it.readText() }
            ModelMessage(ModelRole.SYSTEM, text.replace("{{working_directory}}", directory.toModelReference()))
        }
    }
}
