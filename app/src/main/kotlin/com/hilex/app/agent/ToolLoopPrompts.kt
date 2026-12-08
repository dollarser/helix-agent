package com.hilex.app.agent

/** Packaged host prompts; pure Core only reports progress decisions. */
internal object ToolLoopPrompts {
    val EXHAUSTED =
        com.hilex.app.infrastructure.prompt.packagedPromptTemplates
            .text("loop-exhausted")
            .trim()

    val WARNING =
        com.hilex.app.infrastructure.prompt.packagedPromptTemplates
            .text("loop-warning")
            .trim()

    val REASSESS =
        com.hilex.app.infrastructure.prompt.packagedPromptTemplates
            .text("loop-reassess")
            .trim()
}
