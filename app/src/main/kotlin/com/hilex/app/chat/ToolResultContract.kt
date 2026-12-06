package com.hilex.app.chat

import com.hilex.app.proot.ProotToolModule
import com.hilex.app.tool.ToolPipeline
import com.hilex.core.storage.HelixStorage

/** Exact built-in execution contracts; external names and content never select a projection policy. */
internal object ToolResultContract {
    val executionTools = setOf("bash", "skills_run")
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
        toolName in executionTools && readerVisible() &&
            ProotToolModule.hasSavedLogs(storage, turnId, callId)
}
