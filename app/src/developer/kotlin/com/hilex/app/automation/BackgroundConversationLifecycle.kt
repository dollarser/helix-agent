package com.hilex.app.automation

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import com.hilex.app.FloatingChatActivity
import com.hilex.app.FloatingSessionTarget
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.extensions.mobileuse.MobileUsePlugin
import com.hilex.extensions.plugin.PluginConversationLaunchResult
import com.hilex.extensions.plugin.PluginConversationReturn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class BackgroundConversationLifecycle(
    private val application: HelixApplication,
    private val plugin: () -> MobileUsePlugin?,
) : Application.ActivityLifecycleCallbacks {
    private val started = mutableSetOf<Activity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var visit = 0L

    override fun onActivityStarted(activity: Activity) {
        if (activity is FloatingChatActivity) return
        if (started.isEmpty()) {
            visit++
            plugin()?.backgroundConversation(null, null)
        }
        started.add(activity)
    }

    override fun onActivityStopped(activity: Activity) {
        if (!started.remove(activity) || started.isNotEmpty() || activity !is MainActivity) return
        if (activity.isChangingConfigurations || activity.isFinishing || FloatingChatActivity.expanded.value) return
        val target = activity.backgroundConversationTarget?.invoke()
        if (target != null) plugin()?.let { publish(++visit, target, it) }
    }

    private fun publish(
        ticket: Long,
        target: FloatingSessionTarget,
        runtime: MobileUsePlugin,
    ) {
        val chat = application.readyAppContainerOrNull()?.chatService ?: return

        fun current() =
            visit == ticket && started.isEmpty() && plugin() === runtime &&
                chat.isCurrentConversation(target.session) &&
                target.matches(chat.navigationRevision.value, chat.screen.value.openSessionId)

        scope.launch {
            val identity = selectionIdentity(runtime, target.session) ?: return@launch
            if (!current()) return@launch
            runtime.backgroundConversation(
                target.session,
                PluginConversationReturn { result ->
                    scope.launch {
                        if (!current() || selectionIdentity(runtime, target.session) != identity || !current()) {
                            result(PluginConversationLaunchResult.WITHDRAWN)
                            if (visit == ticket) runtime.backgroundConversation(null, null)
                        } else {
                            FloatingChatActivity.openSelectedConversation(application, target, ::current, result)
                        }
                    }
                },
            )
        }
    }

    @Suppress("TooGenericExceptionCaught") // A failed durable selection read withdraws this navigation entry.
    private suspend fun selectionIdentity(runtime: MobileUsePlugin, session: String): String? =
        withContext(Dispatchers.IO) {
            try {
                runtime.permissionCenter
                    .conversationGrant(session)
                    ?.takeUnless { it.backgroundDisplay }
                    ?.scope
                    ?.grantId
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: RuntimeException) {
                Log.w("MobileUseNavigation", "Could not verify conversation selection", error)
                null
            }
        }

    override fun onActivityCreated(
        activity: Activity,
        state: Bundle?,
    ) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(
        activity: Activity,
        state: Bundle,
    ) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
