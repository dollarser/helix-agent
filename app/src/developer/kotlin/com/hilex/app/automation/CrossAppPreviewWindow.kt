package com.hilex.app.automation

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.hilex.app.R
import com.hilex.feature.conversation.presentation.DisplayExecutionUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the close button consumes an action; the image never forwards user input. */
@RequiresApi(31)
internal class CrossAppPreviewWindow(
    owner: Context,
    configuration: Configuration,
    private val original: DisplayExecutionUi,
) {
    private val type =
        if (owner is AccessibilityService) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
    private val context =
        if (owner is AccessibilityService) {
            owner
        } else {
            val screen = owner.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            owner.createWindowContext(screen, type, null)
        }
    private val manager = context.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val labels = context.createConfigurationContext(configuration)
    private val screenOff =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = close()
        }
    private var closed: (() -> Unit)? = null

    internal val parameters =
        WindowManager
            .LayoutParams(
                1,
                1,
                type,
                WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                setTitle(labels.getString(R.string.background_preview_title))
            }

    private val panel =
        CrossAppPreviewViewport(context, labels, manager, parameters, ::close).apply {
            addOnAttachStateChangeListener(
                object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) = Unit

                    override fun onViewDetachedFromWindow(v: View) = finish(remove = false)
                },
            )
        }

    @Suppress("ReturnCount") // A rejected window never acquires a receiver or frame loop.
    fun show(
        displays: StateFlow<List<DisplayExecutionUi>>,
        permitted: () -> Boolean,
        read: (DisplayExecutionUi, Int) -> Bitmap?,
        onClosed: () -> Unit,
    ): Boolean {
        if (original.activePreviewIn(displays.value) == null || !permitted()) return false
        try {
            manager.addView(panel, parameters)
        } catch (_: WindowManager.BadTokenException) {
            return false
        } catch (_: SecurityException) {
            return false
        } catch (_: WindowManager.InvalidDisplayException) {
            return false
        }
        ContextCompat.registerReceiver(
            context,
            screenOff,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        closed = onClosed
        scope.launch {
            while (permitted()) delay(250)
            close()
        }
        scope.launch {
            displays
                .map { original.activePreviewIn(it) }
                .distinctUntilChanged()
                .onEach { active ->
                    panel.render(null)
                    if (active == null) close()
                }.collectLatest { active ->
                    if (active != null) {
                        while (permitted()) {
                            val width = panel.captureWidth
                            val frame = if (panel.isShown) withContext(Dispatchers.IO) { read(active, width) } else null
                            val valid = original.activePreviewIn(displays.value) == active && permitted()
                            panel.render(frame.takeIf { valid })
                            delay(250)
                        }
                        close()
                    }
                }
        }
        return true
    }

    fun close() = finish(remove = true)

    private fun finish(remove: Boolean) {
        val notify = closed ?: return
        closed = null
        scope.cancel()
        panel.render(null)
        context.unregisterReceiver(screenOff)
        if (remove) manager.removeViewImmediate(panel)
        notify()
    }
}
