package com.hilex.app.terminal

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.proot.ProotToolModule
import com.hilex.core.model.SafetyProfile
import com.hilex.ui.shared.HelixTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** User-operated terminal; neither exported nor registered as an Agent tool. */
class ManualTerminalActivity : ComponentActivity() {
    private val environmentEntry get() = intent.getBooleanExtra(ManualTerminalModule.OPEN_LINUX_ENVIRONMENT, false)
    private var restored = false
    private var restoredSessionId: String? = null
    private val directory get() = intent.getStringExtra(DIRECTORY)
    private lateinit var model: ManualTerminalViewModel

    override fun attachBaseContext(base: Context) {
        val locale = AppLanguageStore.effectiveLocaleList(base)
        super.attachBaseContext(AppLanguageStore.wrapForLocale(base, locale))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restored = savedInstanceState != null
        restoredSessionId = savedInstanceState?.getString(SELECTED_SESSION)
        lifecycleScope.launch { initialize() }
    }

    @Suppress("TooGenericExceptionCaught") // Startup failure must return to the foreground warning, never reset here.
    private suspend fun initialize() {
        val container =
            try {
                (application as HelixApplication).awaitAppContainer()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                startActivity(Intent(this, MainActivity::class.java))
                finish()
                return
            }
        if (environmentEntry) {
            openEnvironment(container)
            finish()
        } else {
            showTerminal(container)
        }
    }

    private fun showTerminal(container: AppContainer) {
        val terminal = checkNotNull(container.manualTerminal)
        model = ViewModelProvider(this, Factory(terminal))[ManualTerminalViewModel::class.java]
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) enterTerminal()
        setContent {
            HelixTheme {
                ManualTerminalScreen(
                    model,
                    directory,
                    onBack = { finish() },
                    onRuntimeSettings = { openEnvironment(container) },
                )
            }
        }
    }

    private fun openEnvironment(container: AppContainer) {
        if (container.profileStore.profile != SafetyProfile.ADVANCED || !ProotToolModule.openEnvironment(this)) {
            Toast.makeText(this, R.string.runtime_entry_failed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() {
        super.onStart()
        if (::model.isInitialized) {
            enterTerminal()
        }
    }

    private fun enterTerminal() = model.enter(directory, restored, restoredSessionId)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val selected = if (::model.isInitialized) model.state.value.activeSessionId else restoredSessionId
        outState.putString(SELECTED_SESSION, selected)
    }

    override fun onStop() {
        super.onStop()
        if (::model.isInitialized && !isChangingConfigurations) model.disconnect()
    }

    private class Factory(
        private val terminal: ManualTerminal,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            modelClass.cast(ManualTerminalViewModel(terminal))!!
    }

    companion object {
        private const val SELECTED_SESSION = "selectedTerminal"
        const val DIRECTORY = "directory"
    }
}
