package com.hilex.app.automation

import android.content.Context
import com.hilex.feature.conversation.presentation.DisplayExecutionUi

@Suppress("UnusedParameter", "FunctionOnlyReturningConstant") // Standard has no background display.
internal object CrossAppPreviewHost {
    val supported: Boolean get() = false

    fun available(context: Context): Boolean = false

    fun open(
        context: Context,
        display: DisplayExecutionUi,
        onClosed: () -> Unit,
    ): Boolean = false

    fun close() = Unit
}
