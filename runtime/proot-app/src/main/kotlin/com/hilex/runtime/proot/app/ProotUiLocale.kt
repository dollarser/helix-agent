package com.hilex.runtime.proot.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.view.ContextThemeWrapper
import com.hilex.runtime.proot.ipc.ProotRuntimeProtocol

/**
 * The host resolves the per-app locale and ships all supported languages in the base APK
 * (`:app` sets `bundle.language.enableSplit = false`); no language download is necessary.
 */
@SuppressLint("AppBundleLocaleChanges")
internal fun Activity.runtimeUiContext(): Context {
    val tags = intent.getStringExtra(ProotRuntimeProtocol.EXTRA_UI_LANGUAGE_TAGS).orEmpty()
    val locales = LocaleList.forLanguageTags(tags)
    if (locales.isEmpty) return this
    // Activity resources may already have been accessed by the framework before onCreate.
    return ContextThemeWrapper(this, theme).apply {
        applyOverrideConfiguration(Configuration().apply { setLocales(locales) })
    }
}
