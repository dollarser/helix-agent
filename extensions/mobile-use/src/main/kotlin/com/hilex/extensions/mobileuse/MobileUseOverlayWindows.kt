package com.hilex.extensions.mobileuse

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.plugin.PluginTaskApproval

/** A content-sized trusted control window; outside touches go directly to the underlying app. */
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
            android.content.res.Configuration(windowOwner.resources.configuration).apply {
                setLocales(locales)
            },
        )
    private val manager = windowOwner.getSystemService(WindowManager::class.java)
    private val controls = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
    private val bar =
        LinearLayout(service).apply {
            gravity = Gravity.CENTER_VERTICAL
            background =
                GradientDrawable().apply {
                    setColor(0xff202124.toInt())
                    cornerRadius = dp(12).toFloat()
                }
        }
    private val takeOverButton =
        barButton(
            R.string.mobile_overlay_take_over,
        ).apply { setOnClickListener { takeOver() } }
    private val dismissResumeButton = barButton(R.string.mobile_overlay_close_entry)
    private val returnButton =
        barButton(R.string.mobile_overlay_view_chat).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { returnToConversation() }
        }
    private var bottom = false
    private val moveButton = barButton(R.string.mobile_overlay_move_bottom).apply { setOnClickListener { move() } }
    private val failure =
        TextView(service).apply {
            setText(R.string.mobile_overlay_open_failed)
            setTextColor(Color.WHITE)
            setBackgroundColor(0xff202124.toInt())
            setPadding(dp(8), dp(4), dp(8), dp(4))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }

    private fun barButton(label: Int) =
        Button(service, null, android.R.attr.borderlessButtonStyle).apply {
            setText(label)
            isAllCaps = false
            textSize = 14f
            setTextColor(
                android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_enabled), intArrayOf()),
                    intArrayOf(Color.WHITE, 0xffb2b4b8.toInt()),
                ),
            )
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(48)
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }

    private var approval: PluginTaskApproval? = null
    private var submitted: String? = null
    private var expanded = false
    private val approvalTitle =
        TextView(service).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
    private val approvalTarget =
        TextView(service).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
    private val approvalSummary =
        TextView(service).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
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
        approvalTitle.isAccessibilityHeading = true
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            approvalTitle.accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.setRequestInitialAccessibilityFocus(true)
                    }
                }
        }
        approvalContent.addView(approvalTarget)
        approvalContent.addView(approvalSummary)
        approvalContent.addView(expandButton, LinearLayout.LayoutParams(-1, dp(48)))
        approvalContent.addView(approvalDetails)
        approvalPanel.addView(contentScroll, LinearLayout.LayoutParams(-1, -2))
        approvalPanel.addView(actions)
        controls.addView(approvalPanel, LinearLayout.LayoutParams(-1, -2))
        controls.addView(failure, LinearLayout.LayoutParams(-1, -2))
        controls.addView(bar, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
        bar.addView(returnButton)
        bar.addView(takeOverButton)
        bar.addView(dismissResumeButton)
        bar.addView(moveButton, LinearLayout.LayoutParams(dp(48), -2))
        describeMove()
    }

    fun show(
        label: Int,
        stopping: Boolean,
        pending: List<PluginTaskApproval> = emptyList(),
        dismissResume: (() -> Unit)? = null,
        openFailed: Boolean = false,
    ) {
        val resume = dismissResume != null
        takeOverButton.visibility = if (resume) View.GONE else View.VISIBLE
        dismissResumeButton.visibility = if (resume) View.VISIBLE else View.GONE
        dismissResumeButton.setOnClickListener { dismissResume?.invoke() }
        failure.visibility = if (openFailed) View.VISIBLE else View.GONE
        val resize = presentApproval(pending, stopping)
        val chat = service.getString(R.string.mobile_overlay_view_chat)
        updateText(returnButton, if (resume) chat else "${service.getString(label)}\n$chat")
        // Leave room for both adjacent targets. Long states and larger fonts can wrap, not clip.
        val action = if (resume) dismissResumeButton else takeOverButton
        val available = dp(windowWidthDp() - 48)
        action.maxWidth = (available / 2).coerceAtLeast(dp(48))
        action.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        returnButton.maxWidth = (available - action.measuredWidth).coerceAtLeast(dp(48))
        takeOverButton.isEnabled = !stopping
        controls.alpha = 1f
        controls.visibility = View.VISIBLE
        if (!added) {
            manager.addView(controls, parameters())
            added = true
        } else if (resize) {
            manager.updateViewLayout(controls, parameters())
        }
        windowId(controls).takeIf { it >= 0 }?.let { windowIds = setOf(it) }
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
        approvalPanel.accessibilityPaneTitle = next?.let { approvalTitle.text }
        updateText(approvalTarget, next?.target.orEmpty())
        approvalTarget.visibility = if (next?.target.isNullOrEmpty()) View.GONE else View.VISIBLE
        updateText(approvalSummary, next?.summary.orEmpty())
        updateText(approvalDetails, next?.details.orEmpty())
        setDecisionButtonsEnabled(!stopping && next != null && submitted != next.id)
        return resize
    }

    private fun move() {
        if (!added) return
        refreshDecisionGestures()
        bottom = !bottom
        manager.updateViewLayout(controls, parameters())
        describeMove()
    }

    private fun describeMove() {
        moveButton.text = if (bottom) "↑" else "↓"
        moveButton.contentDescription =
            service.getString(if (bottom) R.string.mobile_overlay_move_top else R.string.mobile_overlay_move_bottom)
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

    // WindowManager may retain the last buffer after View detachment. Publish a clear buffer first.
    fun clearForOperation(onCommitted: () -> Unit) {
        if (!attached) {
            onCommitted()
        } else if (controls.isHardwareAccelerated) {
            controls.viewTreeObserver.registerFrameCommitCallback(onCommitted)
            controls.alpha = 0f
            controls.invalidate()
        }
        // Without a committed hardware frame the caller's existing bounded wait refuses the operation.
    }

    fun remove() {
        // addView registers the root before its first traversal attaches the View.
        if (added) manager.removeViewImmediate(controls)
        added = false
    }

    val registered: Boolean get() = added
    private val attached: Boolean get() = controls.isAttachedToWindow

    fun outsideControls(point: AutomationPoint): Boolean {
        val layoutStable = attached && controls.isLaidOut && !controls.isLayoutRequested
        if (!added || !layoutStable) return !added
        val location = IntArray(2)
        controls.getLocationOnScreen(location)
        return point.x < location[0] || point.y < location[1] ||
            point.x >= location[0] + controls.width || point.y >= location[1] + controls.height
    }

    fun ownsWindow(id: Int): Boolean {
        // Attachment can assign IDs after show() returns. Resolve again on the service's
        // main-thread event callback, retaining hidden-window IDs for late events.
        if (added && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            windowIds = windowIds + listOf(windowId(controls)).filter { it >= 0 }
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

    private fun windowWidthDp(): Int {
        val available = service.resources.configuration.screenWidthDp - 16
        return if (approval == null) available else available.coerceAtMost(320)
    }

    internal fun parameters() =
        WindowManager
            .LayoutParams(
                if (approval == null) WindowManager.LayoutParams.WRAP_CONTENT else dp(windowWidthDp()),
                WindowManager.LayoutParams.WRAP_CONTENT,
                if (windowOwner is AccessibilityService) {
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                } else {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                },
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = (if (bottom) Gravity.BOTTOM else Gravity.TOP) or Gravity.END
                x = dp(8)
                y = dp(48)
                setTitle(service.getString(R.string.mobile_overlay_controls_window))
            }

    private fun dp(value: Int): Int = (value * service.resources.displayMetrics.density).toInt()
}
