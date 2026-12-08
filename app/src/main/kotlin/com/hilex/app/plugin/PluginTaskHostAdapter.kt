package com.hilex.app.plugin

import android.content.Context
import com.hilex.app.FloatingChatActivity
import com.hilex.extensions.plugin.PluginConversationLaunchResult
import com.hilex.extensions.plugin.PluginTaskHost
import com.hilex.extensions.plugin.PluginTaskIdentity
import com.hilex.extensions.plugin.PluginTaskSnapshot
import com.hilex.feature.conversation.presentation.ApprovalCardUi

/** Shared native-plugin task controls; no knowledge of Mobile Use, windows, or device actions. */
internal class PluginTaskHostAdapter(
    private val context: Context,
    private val awaitingDataDisclosure: (String, String) -> Boolean = { _, _ -> false },
    private val access: PluginTaskAccess,
) : PluginTaskHost {
    private var displayedCards = emptyList<com.hilex.feature.conversation.presentation.ApprovalCardUi>()
    private var displayedLocale = ""
    private var displayedApprovals = emptyList<com.hilex.extensions.plugin.PluginTaskApproval>()

    @Synchronized
    private fun display(
        cards: List<com.hilex.feature.conversation.presentation.ApprovalCardUi>,
    ): List<com.hilex.extensions.plugin.PluginTaskApproval> {
        val locale =
            context.resources.configuration.locales
                .toLanguageTags()
        if (cards != displayedCards || locale != displayedLocale) {
            displayedApprovals = cards.map { NativeApprovalDisplay.map(context, it) }
            displayedCards = cards
            displayedLocale = locale
        }
        return displayedApprovals
    }

    private fun task(identity: PluginTaskIdentity) = access.task(identity)

    override val conversationVisible: Boolean get() = access.conversationVisible()

    override fun snapshot(task: PluginTaskIdentity): PluginTaskSnapshot? =
        task(task)?.let {
            val cards = if (it.running) it.approvals else emptyList()
            PluginTaskSnapshot(
                it.state,
                cards.isNotEmpty(),
                display(cards),
                it.running && awaitingDataDisclosure(task.conversationId, task.turnId),
            )
        }

    override fun reviewApproval(
        task: PluginTaskIdentity,
        approvalId: String,
        approve: Boolean,
    ) {
        task(task)?.takeIf { it.running } ?: return
        access.reviewApproval(task, approvalId, approve)
    }

    override fun requestStop(task: PluginTaskIdentity) {
        task(task)?.takeIf { it.running } ?: return
        access.requestStop(task)
    }

    override fun openConversation(
        task: PluginTaskIdentity,
        onResult: (PluginConversationLaunchResult) -> Unit,
    ) {
        if (task(task) !=
            null
        ) {
            FloatingChatActivity.open(context, task, onResult)
        } else {
            onResult(PluginConversationLaunchResult.WITHDRAWN)
        }
    }

    override val floatingConversationOpen: Boolean get() = FloatingChatActivity.expanded.value

    override fun yieldFloatingConversation() = FloatingChatActivity.yieldToDevice(context)

    override fun dismissFloatingConversation() = FloatingChatActivity.collapse()
}

/** Only the task projection and exact-identity actions needed by a native extension surface. */
internal class PluginTaskAccess(
    val task: (PluginTaskIdentity) -> PluginTaskState?,
    val conversationVisible: () -> Boolean,
    val reviewApproval: (PluginTaskIdentity, String, Boolean) -> Unit,
    val requestStop: (PluginTaskIdentity) -> Unit,
)

internal data class PluginTaskState(
    val state: com.hilex.core.model.TurnState,
    val running: Boolean,
    val approvals: List<ApprovalCardUi>,
)
