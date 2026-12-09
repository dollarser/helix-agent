package com.hilex.app.knowledge

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.os.bundleOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.language.AppLanguageStore
import com.hilex.ui.shared.HelixTheme
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** Owns the incoming URI grants and Android's back stack entry for this specific share. */
class KnowledgeCaptureActivity : ComponentActivity() {
    class CaptureState(
        private val saved: SavedStateHandle,
    ) : ViewModel() {
        val receipt = saved.getStateFlow<Bundle?>("receipt", null)
        var started = false

        fun received(
            id: String,
            message: Int,
        ) {
            saved["receipt"] = bundleOf("id" to id, "message" to message)
        }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguageStore.wrapForLocale(base, AppLanguageStore.effectiveLocaleList(base)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val state = ViewModelProvider(this)[CaptureState::class.java]
        if (!state.started && state.receipt.value == null) {
            state.started = true
            if (savedInstanceState == null) {
                (application as HelixApplication).knowledge.capture(
                    intent,
                    callingPackage ?: referrer?.host ?: "Android share (source not supplied)",
                    state::received,
                )
            } else {
                // Process death before a receipt: expose the library for recovery without replaying the share.
                state.received("error", R.string.knowledge_capture_failed)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                state.receipt.filterNotNull().collect { receipt ->
                    if (receipt.getInt("message") == R.string.knowledge_capture_failed) openInHelix(receipt)
                }
            }
        }
        setContent {
            val knowledge = (application as HelixApplication).knowledge
            val sources by knowledge.items.collectAsStateWithLifecycle()
            val receipt by state.receipt.collectAsStateWithLifecycle()
            HelixTheme {
                Surface(Modifier.fillMaxSize()) {
                    val result = receipt
                    if (result == null || result.getInt("message") == R.string.knowledge_capture_failed) {
                        BackHandler { /* Keep temporary grants until materialization finishes. */ }
                        Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        sources.firstOrNull { it.id == result.getString("id") }?.let { source ->
                            KnowledgeSourceContent(source, knowledge, Modifier.fillMaxSize().safeDrawingPadding())
                        }
                        AlertDialog(
                            onDismissRequest = ::finish,
                            title = { Text(stringResource(result.getInt("message"))) },
                            confirmButton = {
                                TextButton(
                                    onClick = { openInHelix(result) },
                                    modifier = Modifier.testTag("share-stay"),
                                ) {
                                    Text(stringResource(R.string.knowledge_share_stay))
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = ::finish, modifier = Modifier.testTag("share-return")) {
                                    Text(stringResource(R.string.knowledge_share_return))
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    private fun openInHelix(receipt: Bundle) {
        if (isFinishing) return
        val knowledge = (application as HelixApplication).knowledge
        knowledge.captureError.value = receipt.getInt("message") == R.string.knowledge_capture_failed
        knowledge.openRequests.value = receipt.getString("id")
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
        finish()
    }
}
