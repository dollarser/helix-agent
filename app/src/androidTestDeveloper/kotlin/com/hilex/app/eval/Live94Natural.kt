package com.hilex.app.eval

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry

internal val natural94: Boolean
    get() = InstrumentationRegistry.getArguments().getString("natural94") == "true"

internal val detailed94: Boolean
    get() = natural94 && InstrumentationRegistry.getArguments().getString("detailed94") == "true"

internal fun evidence94(fact: String) {
    if (natural94) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("live94", fact) })
    }
}
