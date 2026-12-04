package com.hilex.app.automation

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import com.hilex.app.HelixApplication
import com.hilex.app.ui.activePreviewFor
import com.hilex.feature.conversation.presentation.DisplayExecutionState
import com.hilex.feature.conversation.presentation.DisplayExecutionUi
import java.lang.ref.WeakReference

/** One explicit user request owns one read-only window. Nothing survives process death. */
internal object CrossAppPreviewHost {
    val supported: Boolean get() = Build.VERSION.SDK_INT >= 31

    // The attached view and registered receiver own the window until finish(); this is only a lookup.
    private var window: WeakReference<CrossAppPreviewWindow>? = null

    fun available(context: Context): Boolean = supported && AutomationModule.overlayWindowOwner(context) != null

    @Suppress("ReturnCount") // Refuse unsupported, busy and ungranted requests before window construction.
    fun open(
        context: Context,
        display: DisplayExecutionUi,
        onClosed: () -> Unit,
    ): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (Build.VERSION.SDK_INT < 31 || window?.get() != null) return false
        val owner = AutomationModule.overlayWindowOwner(context) ?: return false
        val application = context.applicationContext as HelixApplication
        val chat = application.appContainer.chatService
        val candidate = CrossAppPreviewWindow(owner, context.resources.configuration, display)
        val shown =
            candidate.show(
                chat.displayExecutions,
                permitted = {
                    chat.screen.value.openSessionId == display.sessionId &&
                        AutomationModule.overlayWindowOwner(application) === owner &&
                        application.getSystemService(PowerManager::class.java).isInteractive &&
                        !application.getSystemService(KeyguardManager::class.java).isKeyguardLocked
                },
                read = AutomationModule::backgroundPreview,
                onClosed = {
                    window = null
                    onClosed()
                },
            )
        if (shown) window = WeakReference(candidate)
        return shown
    }

    fun close() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (Build.VERSION.SDK_INT >= 31) window?.get()?.close()
    }
}

internal fun DisplayExecutionUi.activePreviewIn(displays: List<DisplayExecutionUi>): DisplayExecutionUi? =
    displays
        .activePreviewFor(sessionId)
        ?.takeIf { state == DisplayExecutionState.ACTIVE && it.turnId == turnId && it.generation == generation }
