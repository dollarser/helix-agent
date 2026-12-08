package com.hilex.runtime.proot.app

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.hilex.runtime.proot.core.RuntimeLockCodec

/**
 * The OFFLINE legal / build-manifest page (roadmap HXA-087 法律页; architecture doc
 * section 9 + doc 10 必测: 所有第三方许可证和源码信息可离线查看).
 *
 * The main app opens this non-exported activity by explicit component from the legal entry.
 *
 * Deliberately plain views (no UI framework dependency): a title, one scrollable
 * text block (offline notice + build manifest + per-component source/license +
 * full license texts), one close button. The content comes exclusively from this
 * APK's embedded assets; this page does not fetch network content.
 */
class ProotLegalActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = runtimeUiContext()
        val root =
            LinearLayout(ui).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
        val title =
            TextView(ui).apply {
                setText(R.string.proot_legal_title)
                textSize = 20f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(16))
            }
        val body =
            TextView(ui).apply {
                textSize = 14f
                setTextIsSelectable(true)
            }
        val scrollView =
            ScrollView(ui).apply {
                addView(body)
                isVerticalScrollBarEnabled = true
            }
        val closeButton =
            Button(ui).apply {
                setText(R.string.proot_legal_done)
                gravity = Gravity.CENTER
                setOnClickListener { finish() }
            }
        root.addView(title)
        root.addView(scrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(closeButton)
        styleSurface(root, title, body, closeButton)
        setContentView(root)
        root.requestApplyInsets()

        // Synchronous: reading a few small text assets is cheap, and a failure must
        // be VISIBLE on this page (a legal page that silently shows nothing is worse
        // than one that says it is unavailable) — never a blank screen.
        body.text =
            runCatching {
                val lock =
                    RuntimeLockCodec.parse(
                        assets.open("runtime/runtime-lock.json").bufferedReader().use { it.readText() },
                    )
                ProotLegalPage.build(ui, lock)
            }.fold(
                onSuccess = { it },
                onFailure = {
                    ui.getString(R.string.proot_legal_unavailable, it.message?.take(120))
                },
            )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun styleSurface(
        root: LinearLayout,
        title: TextView,
        body: TextView,
        close: Button,
    ) {
        val dark =
            resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        val foreground = (if (dark) "#E6E0E9" else "#1D1B20").toColorInt()
        val surface = (if (dark) "#141218" else "#FFFBFE").toColorInt()
        root.setBackgroundColor(surface)
        title.setTextColor(foreground)
        body.setTextColor(foreground)
        close.isAllCaps = false
        close.minHeight = dp(48)
        root.setOnApplyWindowInsetsListener { view, insets ->
            @Suppress("DEPRECATION")
            view.setPadding(
                dp(16) + insets.systemWindowInsetLeft,
                dp(16) + insets.systemWindowInsetTop,
                dp(16) + insets.systemWindowInsetRight,
                dp(16) + insets.systemWindowInsetBottom,
            )
            insets
        }
    }
}
