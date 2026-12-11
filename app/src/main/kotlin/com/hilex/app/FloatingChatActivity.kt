package com.hilex.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.doOnDetach
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.hilex.app.language.AppLanguageStore
import com.hilex.extensions.plugin.PluginConversationLaunchResult
import com.hilex.extensions.plugin.PluginConversationReturn
import com.hilex.extensions.plugin.PluginTaskIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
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
        if (intent.getLongExtra(TICKET, -1) != generation || target == null) {
            // A late intent must not remove a newer Activity sharing this task affinity.
            finish()
            return
        }
        owner = this
        if (!canShow || container == null) {
            finishAndRemoveTask()
            return
        }
        lifecycleScope.launch { openPanel(container, target) }
    }

    private suspend fun openPanel(
        container: AppContainer,
        target: String,
    ) {
        val chat = container.chatService
        // A presented panel can rotate after drawer navigation. A pending one keeps its revision.
        val opening = pending != null
        val selection =
            if (opening) {
                openingTarget ?: chat.selectSessionForPresentation(target)?.let { revision ->
                    FloatingSessionTarget(target, revision).also { openingTarget = it }
                }
            } else {
                null
            }
        val ready = selection?.awaitScreen(chat.navigationRevision, chat.screen.map { it.openSessionId }) ?: !opening
        if (ready) {
            lifecycle.withResumed { presentPanel(container, selection) }
        } else if (owner === this) {
            if (visitCurrent?.invoke() == false) settle(PluginConversationLaunchResult.WITHDRAWN)
            finishAndRemoveTask()
        }
    }

    private fun presentPanel(
        container: AppContainer,
        selection: FloatingSessionTarget?,
    ) {
        if (owner !== this || requested == null || isFinishing) return
        val chat = container.chatService
        val withdrawn = visitCurrent?.invoke() == false
        val changed = selection?.matches(chat.navigationRevision.value, chat.screen.value.openSessionId) == false
        if (withdrawn || changed) {
            settle(if (withdrawn) PluginConversationLaunchResult.WITHDRAWN else PluginConversationLaunchResult.FAILED)
            finishAndRemoveTask()
            return
        }
        setContent {
            BackHandler(onBack = ::finishAndRemoveTask)
            FloatingChatContent(container)
        }
        configurePanelWindow()
        settle(PluginConversationLaunchResult.OPENED)
    }

    private fun configurePanelWindow() {
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        )
        val metrics = resources.displayMetrics
        val config = resources.configuration
        val width = (minOf(config.screenWidthDp * 0.94f, 680f) * metrics.density).roundToInt()
        val preferred =
            (
                config.screenHeightDp * metrics.density *
                    if (config.screenHeightDp <
                        600
                    ) {
                        1f
                    } else {
                        0.78f
                    }
            ).roundToInt()
        window.setLayout(width, preferred)
        val decor = window.decorView
        val visible = android.graphics.Rect()

        fun resize() {
            decor.getWindowVisibleDisplayFrame(visible)
            val target =
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    val metrics = windowManager.currentWindowMetrics
                    val insets =
                        metrics.windowInsets.getInsets(
                            android.view.WindowInsets.Type
                                .systemBars() or
                                android.view.WindowInsets.Type
                                    .ime(),
                        )
                    minOf(preferred, metrics.bounds.height() - insets.top - insets.bottom)
                } else {
                    minOf(preferred, visible.height())
                }
            if (target > 0 && window.attributes.height != target) window.setLayout(width, target)
        }
        decor.viewTreeObserver.addOnGlobalLayoutListener(::resize)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(decor) { view, insets ->
            view.post(::resize)
            androidx.core.view.ViewCompat
                .onApplyWindowInsets(view, insets)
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
        private var pending: ((PluginConversationLaunchResult) -> Unit)? = null
        private var openingTarget: FloatingSessionTarget? = null
        private var requested: String? = null
        private var owner: FloatingChatActivity? = null
        private var generation by mutableLongStateOf(0L)
        internal val editorGeneration get() = generation

        /** Only the native user click starts an activity. A queued or restored stale intent is inert. */
        internal fun open(
            context: Context,
            task: PluginTaskIdentity,
            onResult: (PluginConversationLaunchResult) -> Unit = {},
        ) = launch(context, task.conversationId, onResult)

        private var visitCurrent: (() -> Boolean)? = null

        internal fun openSelectedConversation(
            context: Context,
            target: FloatingSessionTarget,
            current: () -> Boolean,
            onResult: (PluginConversationLaunchResult) -> Unit,
        ) = launch(context, target.session, onResult, target, current)

        private fun launch(
            context: Context,
            session: String,
            onResult: (PluginConversationLaunchResult) -> Unit,
            selection: FloatingSessionTarget? = null,
            current: (() -> Boolean)? = null,
        ) {
            check(Looper.myLooper() == Looper.getMainLooper())
            if (openState.value) return onResult(PluginConversationLaunchResult.WITHDRAWN)
            pending = onResult
            openingTarget = selection
            visitCurrent = current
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

                // A returned startActivity is not evidence that Android actually presented the panel.
                Handler(Looper.getMainLooper()).postDelayed({
                    if (generation == ticket && pending != null) {
                        owner?.finishAndRemoveTask() ?: clear()
                    }
                }, 3000)
            } catch (denied: SecurityException) {
                android.util.Log.w("FloatingChat", "Activity launch denied by Android", denied)
                clear()
            } catch (missing: ActivityNotFoundException) {
                android.util.Log.w("FloatingChat", "Activity unavailable", missing)
                clear()
            }
        }

        /** Navigation only: capture a session, not a Turn or permission. Never hold the destroyed Activity. */
        internal fun yieldToDevice(context: Context): PluginConversationReturn? {
            val activity = owner
            val session =
                when {
                    activity?.isFinishing == true -> {
                        null
                    }

                    activity == null || pending != null -> {
                        requested
                    }

                    else -> {
                        (context.applicationContext as HelixApplication)
                            .readyAppContainerOrNull()
                            ?.chatService
                            ?.screen
                            ?.value
                            ?.openSessionId ?: requested
                    }
                }
            collapse()
            return session?.let { PluginConversationReturn { result -> launch(context, it, result) } }
        }

        internal fun collapse() {
            check(Looper.myLooper() == Looper.getMainLooper())
            settle(PluginConversationLaunchResult.WITHDRAWN)
            requested = null
            val activity = owner
            if (activity == null) clear() else activity.finishAndRemoveTask()
        }

        private fun clear() {
            owner = null
            requested = null
            openState.value = false
            settle(PluginConversationLaunchResult.FAILED)
        }

        private fun settle(result: PluginConversationLaunchResult) {
            val callback = pending
            pending = null
            openingTarget = null
            visitCurrent = null
            callback?.invoke(result)
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun FloatingChatContent(container: AppContainer) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val minimum = 300.dp
        val scroll = rememberScrollState()
        val short = maxHeight < minimum
        androidx.compose.runtime.LaunchedEffect(short, scroll.maxValue) {
            if (short) scroll.scrollTo(scroll.maxValue)
        }
        val viewport = if (short) Modifier.verticalScroll(scroll) else Modifier
        // In the scrolled layout the composer and its controls must not consume the history's
        // entire weighted height. Keep a readable timeline above them, including at large font sizes.
        val contentHeight = if (short) minimum + 144.dp else maxHeight
        Box(viewport.height(contentHeight)) { HelixApp(container, floating = true) }
    }
}

@Composable
@Suppress("FunctionName")
internal fun FloatingChatCollapseAction(beforeCollapse: (() -> Unit) -> Unit = { it() }) {
    val panel = androidx.activity.compose.LocalActivity.current as? FloatingChatActivity ?: return
    IconButton(onClick = { beforeCollapse(panel::finishAndRemoveTask) }) {
        Icon(
            painterResource(com.hilex.ui.shared.R.drawable.ic_expand_summary),
            stringResource(R.string.floating_chat_collapse),
        )
    }
}
