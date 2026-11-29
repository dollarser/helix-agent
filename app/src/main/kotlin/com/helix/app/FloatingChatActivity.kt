package com.helix.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.core.view.doOnDetach
import androidx.lifecycle.lifecycleScope
import com.helix.app.language.AppLanguageStore
import com.helix.extensions.plugin.PluginTaskIdentity
import com.helix.ui.shared.HelixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A user-opened application window, not a service-hosted imitation of the composer or approval UI. */
class FloatingChatActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguageStore.wrapForLocale(base, AppLanguageStore.effectiveLocaleList(base)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as HelixApplication
        val container = app.readyAppContainerOrNull()
        val target = requested
        val canShow =
            app.startupOnboarding.value == StartupOnboarding.COMPLETE &&
                !getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked
        val validLaunch = intent.getLongExtra(TICKET, -1) == generation && canShow
        if (!validLaunch || target == null || container == null) {
            finishAndRemoveTask()
            return
        }
        owner = this
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        )
        val metrics = resources.displayMetrics
        val config = resources.configuration
        window.setLayout(
            (minOf(config.screenWidthDp * 0.94f, 680f) * metrics.density).roundToInt(),
            (config.screenHeightDp * 0.78f * metrics.density).roundToInt(),
        )
        val chat = container.chatService
        // On rotation the user may already have chosen another conversation from the drawer.
        lifecycleScope.launch {
            if (savedInstanceState == null) {
                if (chat.screen.value.openSessionId != target) {
                    if (chat.sessions.value.none { it.id == target } ||
                        chat.screen.value.preparingDraft
                    ) {
                        finishAndRemoveTask()
                        return@launch
                    }
                    chat.openSession(target)
                    chat.screen.first { it.openSessionId == target }
                }
            }
            setContent {
                BackHandler(onBack = ::finishAndRemoveTask)
                HelixTheme {
                    Column {
                        TextButton(
                            onClick = ::finishAndRemoveTask,
                            modifier =
                                androidx.compose.ui.Modifier
                                    .align(Alignment.End),
                        ) {
                            Text(stringResource(R.string.floating_chat_collapse))
                        }
                        HelixApp(container, floating = true)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (owner !== this) return
        if (isChangingConfigurations && requested != null) {
            owner = null
        } else {
            // Activity destruction can precede WindowManager's actual removal of the decor.
            window.decorView.doOnDetach {
                if (owner === this) clear()
            }
            if (!window.decorView.isAttachedToWindow) clear()
        }
    }

    companion object {
        private const val TICKET = "floating_launch"
        private val openState = MutableStateFlow(false)
        internal val expanded = openState.asStateFlow()
        private var requested: String? = null
        private var owner: FloatingChatActivity? = null
        private var generation by mutableLongStateOf(0L)
        internal val editorGeneration get() = generation

        /** Only the native user click starts an activity. A queued or restored stale intent is inert. */
        internal fun open(
            context: Context,
            task: PluginTaskIdentity,
        ) = launch(context, task.conversationId)

        private fun launch(
            context: Context,
            session: String,
        ) {
            check(Looper.myLooper() == Looper.getMainLooper())
            if (openState.value) return
            val ticket = ++generation
            requested = session
            openState.value = true
            try {
                context.startActivity(
                    Intent(context, FloatingChatActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                        putExtra(TICKET, ticket)
                    },
                )
            } catch (denied: SecurityException) {
                android.util.Log.w("FloatingChat", "Activity launch denied by Android", denied)
                clear()
            } finally {
                // Android may silently decline a background activity launch.
                Handler(Looper.getMainLooper()).postDelayed({
                    if (generation == ticket &&
                        owner == null
                    ) {
                        clear()
                    }
                }, 3000)
            }
        }

        /** Navigation only: capture a session, not a Turn or permission. Never hold the destroyed Activity. */
        internal fun yieldToDevice(context: Context): (() -> Unit)? {
            val activity = owner
            val session =
                if (activity?.isFinishing == true) {
                    null
                } else {
                    requested?.let {
                        (context.applicationContext as HelixApplication)
                            .readyAppContainerOrNull()
                            ?.chatService
                            ?.screen
                            ?.value
                            ?.openSessionId
                            ?: it
                    }
                }
            collapse()
            return session?.let { { launch(context, it) } }
        }

        internal fun collapse() {
            check(Looper.myLooper() == Looper.getMainLooper())
            requested = null
            val activity = owner
            if (activity == null) clear() else activity.finishAndRemoveTask()
        }

        private fun clear() {
            owner = null
            requested = null
            openState.value = false
        }
    }
}
