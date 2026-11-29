package com.helix.extensions.mobileuse

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.helix.extensions.plugin.PluginTaskApproval

/** Two small trusted windows: the entire status surface passes touches through. Main-thread only. */
@Suppress("TooManyFunctions") // Keep native window layout, lifecycle and approval controls under the same owner.
internal class MobileUseOverlayWindows(
    private val windowOwner: Context,
    takeOver: () -> Unit,
    returnToConversation: () -> Unit,
    private val review: (String, Boolean) -> Unit,
    locales: android.os.LocaleList = windowOwner.resources.configuration.locales,
) {
    // The host app bundles all locales (app/build.gradle.kts disables language splits).
    @field:android.annotation.SuppressLint("AppBundleLocaleChanges")
    private val service =
        windowOwner.createConfigurationContext(
            android.content.res.Configuration().apply {
                setLocales(locales)
            },
        )
    private val manager = windowOwner.getSystemService(WindowManager::class.java)
    private val status =
        TextView(service).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            maxLines = 2
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background =
                GradientDrawable().apply {
                    setColor(0xee000000.toInt())
                    cornerRadius = dp(12).toFloat()
                }
        }
    private val controls = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
    private val takeOverButton =
        Button(service).apply {
            setText(R.string.mobile_overlay_take_over)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
            minimumHeight = dp(48)
            setOnClickListener { takeOver() }
        }
    private val dismissResumeButton =
        Button(service).apply {
            setText(android.R.string.cancel)
            minimumHeight = dp(48)
            visibility = View.GONE
        }
    private val returnButton =
        Button(service).apply {
            setText(R.string.mobile_overlay_view_chat)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
            minimumHeight = dp(48)
            setOnClickListener { returnToConversation() }
        }
    private var bottom = false
    private val moveButton =
        Button(service).apply {
            setText(R.string.mobile_overlay_move)
            setSingleLine()
            minimumHeight = dp(48)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { move() }
        }
    private var approval: PluginTaskApproval? = null
    private var submitted: String? = null
    private var expanded = false
    private val approvalTitle =
        TextView(service).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 2
        }
    private val approvalSummary =
        TextView(service).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 3
        }
    private val approvalDetails =
        TextView(service).apply {
            textSize = 13f
            setTextColor(Color.WHITE)
        }
    private val approvalContent = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
    private val contentScroll =
        object : ScrollView(service) {
            override fun onMeasure(
                widthMeasureSpec: Int,
                heightMeasureSpec: Int,
            ) {
                val limit = dp((service.resources.configuration.screenHeightDp - 328).coerceIn(48, 240))
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
            }
        }.apply { addView(approvalContent) }
    private val expandButton =
        Button(service).apply {
            setText(R.string.mobile_overlay_details)
            setOnClickListener {
                refreshDecisionGestures()
                expanded = !expanded
                approvalDetails.visibility = if (expanded) View.VISIBLE else View.GONE
                setText(if (expanded) R.string.mobile_overlay_collapse else R.string.mobile_overlay_details)
            }
        }
    private val actions = LinearLayout(service)
    private val approvalPanel =
        LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background =
                GradientDrawable().apply {
                    setColor(0xff202124.toInt())
                    cornerRadius = dp(12).toFloat()
                }
        }
    private var added = false

    @Volatile private var windowIds: Set<Int> = emptySet()

    init {
        approvalContent.addView(approvalTitle)
        approvalContent.addView(approvalSummary)
        approvalContent.addView(expandButton, LinearLayout.LayoutParams(-1, dp(48)))
        approvalContent.addView(approvalDetails)
        approvalPanel.addView(contentScroll, LinearLayout.LayoutParams(-1, -2))
        approvalPanel.addView(actions)
        controls.addView(approvalPanel, LinearLayout.LayoutParams(-1, -2))
        controls.addView(takeOverButton, LinearLayout.LayoutParams(-1, -2))
        controls.addView(returnButton, LinearLayout.LayoutParams(-1, -2))
        controls.addView(dismissResumeButton, LinearLayout.LayoutParams(-1, -2))
        controls.addView(moveButton, LinearLayout.LayoutParams(-1, -2))
    }

    // Remove a partially attached pair, then propagate the platform failure.
    @Suppress("TooGenericExceptionCaught")
    fun show(
        label: Int,
        stopping: Boolean,
        pending: List<PluginTaskApproval> = emptyList(),
        dismissResume: (() -> Unit)? = null,
    ) {
        takeOverButton.visibility = if (dismissResume == null) View.VISIBLE else View.GONE
        dismissResumeButton.visibility = if (dismissResume == null) View.GONE else View.VISIBLE
        dismissResumeButton.setOnClickListener { dismissResume?.invoke() }
        if (presentApproval(pending, stopping) &&
            added
        ) {
            manager.updateViewLayout(controls, parameters(statusLayer = false))
        }
        if (!added) {
            try {
                manager.addView(status, parameters(statusLayer = true))
                manager.addView(controls, parameters(statusLayer = false))
                added = true
            } catch (error: RuntimeException) {
                remove()
                throw error
            }
        }
        val text = service.getString(label)
        if (status.text.toString() != text) {
            status.text = text
            describeMove()
        }
        takeOverButton.isEnabled = !stopping
        status.visibility = if (dismissResume == null) View.VISIBLE else View.GONE
        controls.visibility = View.VISIBLE
        windowIds = setOf(windowId(status), windowId(controls)).filter { it >= 0 }.toSet()
    }

    private fun presentApproval(
        pending: List<PluginTaskApproval>,
        stopping: Boolean,
    ): Boolean {
        val next = pending.firstOrNull()
        val resize = (approval != null) != (next != null)
        if (approval?.id != next?.id) {
            // Removing the touched child cancels its gesture before the new request gets controls.
            actions.removeAllViews()
            if (next != null) {
                addDecisionButton(next.id, approve = false)
                addDecisionButton(next.id, approve = true)
            }
            submitted = null
            expanded = false
            expandButton.setText(R.string.mobile_overlay_details)
            contentScroll.scrollTo(0, 0)
        }
        approval = next
        approvalPanel.visibility = if (next == null) View.GONE else View.VISIBLE
        approvalDetails.visibility = if (expanded && next != null) View.VISIBLE else View.GONE
        updateText(
            approvalTitle,
            next
                ?.let {
                    service.getString(R.string.mobile_overlay_request, pending.size, it.title)
                }.orEmpty(),
        )
        updateText(approvalSummary, next?.summary.orEmpty())
        updateText(approvalDetails, next?.details.orEmpty())
        setDecisionButtonsEnabled(!stopping && next != null && submitted != next.id)
        returnButton.setText(R.string.mobile_overlay_view_chat)
        return resize
    }

    private fun move() {
        if (!added) return
        refreshDecisionGestures()
        bottom = !bottom
        manager.updateViewLayout(status, parameters(statusLayer = true))
        manager.updateViewLayout(controls, parameters(statusLayer = false))
        describeMove()
    }

    private fun describeMove() {
        // A non-touchable status window is not reliably traversable. Mirror its text on one reachable control.
        val action = if (bottom) R.string.mobile_overlay_move_top else R.string.mobile_overlay_move_bottom
        moveButton.contentDescription = service.getString(action, status.text)
    }

    private fun refreshDecisionGestures() {
        val id = approval?.id ?: return
        val enabled = actions.getChildAt(0)?.isEnabled == true
        actions.removeAllViews()
        addDecisionButton(id, approve = false)
        addDecisionButton(id, approve = true)
        setDecisionButtonsEnabled(enabled)
    }

    private fun updateText(
        view: TextView,
        value: String,
    ) {
        if (view.text.toString() != value) view.text = value
    }

    private fun addDecisionButton(
        approvalId: String,
        approve: Boolean,
    ) {
        val button = Button(service)
        button.setText(if (approve) R.string.mobile_overlay_approve else R.string.mobile_overlay_deny)
        button.isAllCaps = false
        if (approve) {
            button.setTextColor(Color.WHITE)
            button.backgroundTintList =
                android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_enabled), intArrayOf()),
                    intArrayOf(0xff2367c9.toInt(), 0xff566071.toInt()),
                )
        }
        button.setOnClickListener {
            if (button.parent === actions && button.isEnabled && approval?.id == approvalId) {
                submitted = approvalId
                setDecisionButtonsEnabled(false)
                review(approvalId, approve)
            }
        }
        actions.addView(button, LinearLayout.LayoutParams(0, dp(48), 1f))
    }

    private fun setDecisionButtonsEnabled(enabled: Boolean) {
        for (index in 0 until actions.childCount) actions.getChildAt(index).isEnabled = enabled
    }

    fun hide() {
        // Keep window identity while hidden; late events must not invalidate target observations.
        status.visibility = View.INVISIBLE
        controls.visibility = View.INVISIBLE
    }

    fun remove() {
        for (view in listOf(status, controls)) {
            if (view.isAttachedToWindow) manager.removeViewImmediate(view)
        }
        added = false
    }

    val attached: Boolean get() = status.isAttachedToWindow || controls.isAttachedToWindow

    fun ownsWindow(id: Int): Boolean {
        // Attachment can assign IDs after show() returns. Resolve again on the service's
        // main-thread event callback, retaining hidden-window IDs for late events.
        if (added && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            windowIds = windowIds + listOf(windowId(status), windowId(controls)).filter { it >= 0 }
        }
        return id >= 0 && id in windowIds
    }

    @Suppress("DEPRECATION")
    private fun windowId(view: View): Int {
        val node = view.createAccessibilityNodeInfo()
        return try {
            node.windowId
        } finally {
            node.recycle()
        }
    }

    internal fun parameters(statusLayer: Boolean): WindowManager.LayoutParams {
        val compactWidth = compactControlsWidth()
        val width =
            if (statusLayer) {
                (service.resources.configuration.screenWidthDp - compactWidth - 32).coerceAtLeast(80)
            } else if (approval !=
                null
            ) {
                (service.resources.configuration.screenWidthDp - 16).coerceIn(160, 320)
            } else {
                compactWidth
            }
        return WindowManager
            .LayoutParams(
                dp(width),
                WindowManager.LayoutParams.WRAP_CONTENT,
                if (windowOwner is AccessibilityService) {
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                } else {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                },
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    if (statusLayer) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0,
                PixelFormat.TRANSLUCENT,
            ).apply {
                // Android 12+ treats application overlays as untrusted touch occluders.
                if (statusLayer && windowOwner !is AccessibilityService && android.os.Build.VERSION.SDK_INT >= 31) {
                    alpha =
                        service
                            .getSystemService(android.hardware.input.InputManager::class.java)
                            .maximumObscuringOpacityForTouch
                            .coerceAtMost(0.8f)
                }
                gravity =
                    (if (bottom) Gravity.BOTTOM else Gravity.TOP) or if (statusLayer) Gravity.START else Gravity.END
                x = dp(8)
                y = dp(if (approval != null && !statusLayer) 96 else 48)
                val title =
                    if (statusLayer) R.string.mobile_overlay_status_window else R.string.mobile_overlay_controls_window
                setTitle(service.getString(title))
            }
    }

    private fun compactControlsWidth(): Int {
        // Measure both localized labels at the current user font scale, including native padding.
        val pixels =
            listOf(takeOverButton, returnButton, moveButton).maxOf { button ->
                val rendered = button.transformationMethod?.getTransformation(button.text, button) ?: button.text
                maxOf(
                    button.minimumWidth.toFloat(),
                    button.paint.measureText(rendered.toString()) +
                        button.compoundPaddingLeft + button.compoundPaddingRight,
                )
            }
        val measured = kotlin.math.ceil(pixels / service.resources.displayMetrics.density).toInt()
        val limit = (service.resources.configuration.screenWidthDp - 112).coerceAtLeast(80)
        return measured.coerceIn(80, limit)
    }

    private fun dp(value: Int): Int = (value * service.resources.displayMetrics.density).toInt()
}
