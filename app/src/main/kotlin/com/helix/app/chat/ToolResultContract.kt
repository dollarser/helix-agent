package com.helix.app.chat

import com.helix.app.proot.ProotToolModule
import com.helix.app.tool.ToolPipeline
import com.helix.core.storage.HelixStorage

/** Exact built-in execution contracts; external names and content never select a projection policy. */
internal object ToolResultContract {
    val executionTools = setOf("bash", "code_linux_run", "skills_run")
    val capturedLogTools = executionTools + "code_linux_job_start"
    const val LOG_READ_TOOL = "code_linux_job_read_log"

    fun visible(
        pipeline: ToolPipeline,
        sessionId: String,
        name: String,
    ): Boolean = pipeline.resolveLatest(name)?.let(pipeline.modelAvailability(sessionId)) == true

    fun logAvailable(
        storage: HelixStorage,
        turnId: String,
        callId: String,
        toolName: String,
        readerVisible: () -> Boolean,
    ): Boolean =
        toolName in capturedLogTools && readerVisible() &&
            ProotToolModule.hasSavedLogs(storage, turnId, callId)
}
