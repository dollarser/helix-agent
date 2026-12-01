package com.helix.app.chat

import com.helix.app.agent.ToolLoopPrompts
import com.helix.app.tool.ToolPipeline
import com.helix.core.agent.LocalToolCallBatch
import com.helix.core.agent.SettledCall
import com.helix.core.agent.ToolLoopProgress
import com.helix.core.agent.ToolMessageMaterializer
import com.helix.core.agent.TurnMessageDraft
import com.helix.core.model.ModelRole
import com.helix.core.storage.HelixStorage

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
