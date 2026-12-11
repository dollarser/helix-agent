package com.hilex.app.automation

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.core.view.isVisible
import com.hilex.app.R
import com.hilex.app.ui.boundedPreviewWidth
import com.hilex.app.ui.previewFrameWidth
import com.hilex.app.ui.previewMaximumWidth
import com.hilex.app.ui.previewMinimumWidth
import com.hilex.app.ui.previewToggleWidth
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The system input region is always the size of the viewport, not the screen. */
@RequiresApi(31)
@SuppressLint("ViewConstructor") // Programmatic window only; its owner supplies the live LayoutParams.
internal class CrossAppPreviewViewport(
    context: Context,
    private val labels: Context,
    private val manager: WindowManager,
    private val params: WindowManager.LayoutParams,
    close: () -> Unit,
) : FrameLayout(context) {
    private var requestedDp = 112f
    private var ratio = 240f / 426f
    private var xFraction = 1f
    private var yFraction = 0.75f
    private var roomX = 0
    private var roomY = 0
    private var maximum = requestedDp
    private val density get() = resources.displayMetrics.density
    var captureWidth = 240
        private set

    private val image =
        ImageView(context).apply {
            contentDescription = labels.getString(R.string.background_preview_title)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
    private val waiting =
        TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            text = labels.getString(R.string.background_preview_waiting)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    private val dismiss =
        Button(context).apply {
            text = labels.getString(R.string.background_preview_hide)
            setOnClickListener { close() }
            visibility = View.GONE
        }

    init {
        setBackgroundColor(Color.BLACK)
        addView(image, -1, -1)
        addView(waiting, -1, -1)
        addView(dismiss, LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        image.setOnClickListener {
            dismiss.isVisible = !dismiss.isVisible
        }
        installGestures()
        layoutWindow()
    }

    @SuppressLint("ClickableViewAccessibility") // Touch and accessibility share performClick().
    private fun installGestures() {
        val detector =
            GestureDetector(
                context,
                object : GestureDetector.SimpleOnGestureListener() {
                    private var startX = 0
                    private var startY = 0

                    override fun onDown(e: MotionEvent): Boolean {
                        startX = (roomX * xFraction).roundToInt()
                        startY = (roomY * yFraction).roundToInt()
                        return true
                    }

                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean = image.performClick()

                    override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                        if (e.actionMasked != MotionEvent.ACTION_UP) return true
                        val minimum = previewMinimumWidth(ratio)
                        val current = boundedPreviewWidth(requestedDp, maximum, minimum)
                        requestedDp = previewToggleWidth(current, maximum, minimum)
                        layoutWindow()
                        return true
                    }

                    override fun onScroll(
                        e1: MotionEvent?,
                        e2: MotionEvent,
                        distanceX: Float,
                        distanceY: Float,
                    ): Boolean {
                        if (e1 == null) return false
                        if (roomX > 0) xFraction = ((startX + e2.rawX - e1.rawX) / roomX).coerceIn(0f, 1f)
                        if (roomY > 0) yFraction = ((startY + e2.rawY - e1.rawY) / roomY).coerceIn(0f, 1f)
                        layoutWindow()
                        return true
                    }
                },
            )
        var multiTouch = false
        var previousSpan = 0f
        image.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) multiTouch = false
            if (event.pointerCount > 1 && !multiTouch) {
                multiTouch = true
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                detector.onTouchEvent(cancel)
                cancel.recycle()
            }
            if (multiTouch) {
                previousSpan = resizeFromSpan(event, previousSpan)
                true
            } else {
                detector.onTouchEvent(event)
            }
        }
    }

    // Distance is translation invariant even as WindowManager moves the viewport beneath the fingers.
    private fun resizeFromSpan(
        event: MotionEvent,
        previous: Float,
    ): Float {
        if (event.pointerCount != 2 || event.actionMasked == MotionEvent.ACTION_POINTER_UP) return 0f
        val span = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0))
        if (event.actionMasked == MotionEvent.ACTION_MOVE && previous > 0f && span > 0f) {
            val minimum = previewMinimumWidth(ratio)
            val current = boundedPreviewWidth(requestedDp, maximum, minimum)
            requestedDp = boundedPreviewWidth(current * span / previous, maximum, minimum)
            layoutWindow()
        }
        return span
    }

    var unavailable = false
        private set

    fun render(
        frame: Bitmap?,
        unavailable: Boolean = false,
    ) {
        if (this.unavailable != unavailable) {
            this.unavailable = unavailable
            waiting.text =
                labels.getString(
                    if (unavailable) R.string.background_preview_unavailable else R.string.background_preview_waiting,
                )
        }
        image.setImageBitmap(frame)
        waiting.isVisible = frame == null
        if (frame != null && ratio != frame.width.toFloat() / frame.height) {
            ratio = frame.width.toFloat() / frame.height
            layoutWindow()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        layoutWindow()
    }

    private fun layoutWindow() {
        val metrics = manager.currentWindowMetrics
        val insetTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(insetTypes)
        val margin = (8 * density).roundToInt()
        val availableWidth = (metrics.bounds.width() - bars.left - bars.right - 2 * margin).coerceAtLeast(1)
        val availableHeight = (metrics.bounds.height() - bars.top - bars.bottom - 2 * margin).coerceAtLeast(1)
        maximum = previewMaximumWidth(availableWidth / density, availableHeight / density, ratio)
        val width = boundedPreviewWidth(requestedDp, maximum, previewMinimumWidth(ratio))
        params.width = (width * density).roundToInt().coerceIn(1, availableWidth)
        params.height = (params.width / ratio).roundToInt().coerceIn(1, availableHeight)
        roomX = availableWidth - params.width
        roomY = availableHeight - params.height
        // Center gravity keeps physical drag offsets independent of language direction.
        params.x = (roomX * (xFraction - 0.5f)).roundToInt()
        params.y = margin + (roomY * yFraction).roundToInt()
        captureWidth = previewFrameWidth(params.width.toFloat(), captureWidth)
        if (isAttachedToWindow) manager.updateViewLayout(this, params)
    }
}
