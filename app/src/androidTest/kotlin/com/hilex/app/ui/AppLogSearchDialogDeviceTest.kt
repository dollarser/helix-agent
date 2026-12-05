package com.hilex.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.R
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class AppLogSearchDialogDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun clearsLinesOnStopAndClosesEachSubscription() {
        val owner =
            object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry.createUnsafe(this)
            }
        val visible = mutableStateOf(true)
        val started = AtomicInteger()
        val stopped = AtomicInteger()
        val logs =
            flow {
                try {
                    emit(listOf("stream-${started.incrementAndGet()}"))
                    awaitCancellation()
                } finally {
                    stopped.incrementAndGet()
                }
            }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                if (visible.value) AppLogSearchDialog(logs) { visible.value = false }
            }
        }
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        compose.onNodeWithText("stream-1").assertExists()
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        compose.onNodeWithText("stream-1").assertDoesNotExist()
        assertEquals(1, stopped.get())
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        compose.onNodeWithText("stream-2").assertExists()
        compose.onNodeWithText(string(R.string.command_detail_back)).performClick()
        compose.waitForIdle()
        assertEquals(2, stopped.get())
    }

    @Test
    fun failedReaderCanBeRetried() {
        val attempts = AtomicInteger()
        val logs =
            flow {
                if (attempts.incrementAndGet() == 1) throw IOException("closed pipe")
                emit(listOf("live after retry"))
                awaitCancellation()
            }
        compose.setContent { AppLogSearchDialog(logs) {} }
        compose.onNodeWithText(string(R.string.app_log_failed)).assertExists()
        compose.onNodeWithText(string(R.string.app_log_retry)).performClick()
        compose.onNodeWithText("live after retry").assertExists()
    }

    private fun string(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}
