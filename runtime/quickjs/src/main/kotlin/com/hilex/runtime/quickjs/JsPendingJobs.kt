@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE") // Pinned Zipline context; see config/quickjs.

package com.hilex.runtime.quickjs

import androidx.annotation.Keep
import app.cash.zipline.QuickJs

/** Called only on the thread that owns the open engine. False means the job queue is empty. */
@Keep
internal object JsPendingJobs {
    fun executeOne(js: QuickJs): Boolean = executeOneJob(js.context)

    private external fun executeOneJob(context: Long): Boolean
}
