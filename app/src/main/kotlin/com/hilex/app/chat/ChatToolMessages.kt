package com.hilex.app.chat

import com.hilex.app.agent.ToolLoopPrompts
import com.hilex.app.tool.ToolPipeline
import com.hilex.core.agent.LocalToolCallBatch
import com.hilex.core.agent.SettledCall
import com.hilex.core.agent.ToolLoopProgress
import com.hilex.core.agent.ToolMessageMaterializer
import com.hilex.core.agent.TurnMessageDraft
import com.hilex.core.model.ModelRole
import com.hilex.core.storage.HelixStorage

/** Host-side history representation and current result-reader visibility, never a dispatcher. */
internal class ChatToolMessages(
    private val storage: HelixStorage,
    private val pipeline: ToolPipeline,
    strings: (Int, Array<out Any>) -> String,
) : ToolMessageMaterializer {
    private val encoder = ChatToolMessageEncoder(strings)

    override fun assistantToolStepJson(batch: LocalToolCallBatch): String = encoder.assistantToolStepJson(batch)

    override fun toolResultDraft(settled: SettledCall): TurnMessageDraft {
        val reference = settled.resultReference ?: return encoder.toolResultDraft(settled)
        val turnId = reference.substringBefore('/')
        val session = storage.turns.resolve(turnId).sessionId
        return encoder.toolResultDraft(
            settled,
            readerEnabled = ToolResultContract.visible(pipeline, session, ToolResultReadTool.NAME),
            logAvailable =
                ToolResultContract.logAvailable(storage, turnId, reference.substringAfter('/'), settled.toolName) {
                    ToolResultContract.visible(pipeline, session, ToolResultContract.LOG_READ_TOOL)
                },
        )
    }

    override fun progressDraft(decision: ToolLoopProgress.Decision): TurnMessageDraft? =
        when (decision) {
            ToolLoopProgress.Decision.CONTINUE -> {
                null
            }

            ToolLoopProgress.Decision.WARN -> {
                TurnMessageDraft(
                    ModelRole.SYSTEM,
                    "loop_warning",
                    ToolLoopPrompts.WARNING,
                )
            }

            ToolLoopProgress.Decision.REASSESS -> {
                TurnMessageDraft(ModelRole.SYSTEM, "loop_reassess", ToolLoopPrompts.REASSESS)
            }

            ToolLoopProgress.Decision.STOP -> {
                TurnMessageDraft(
                    ModelRole.SYSTEM,
                    "loop_exhausted",
                    ToolLoopPrompts.EXHAUSTED,
                )
            }
        }
}
