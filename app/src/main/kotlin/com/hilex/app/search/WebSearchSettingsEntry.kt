@file:Suppress("FunctionName", "FunctionNaming")

package com.hilex.app.search

import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.hilex.app.HelixApplication
import com.hilex.app.R
import com.hilex.app.ui.SettingsDisclosure
import com.hilex.tools.android.WebSearchProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class SavedStandalone(
    settings: WebSearchSettings,
) {
    val provider = settings.provider
    val enabled = settings.enabled
    val savedKeys = WebSearchProvider.entries.associateWith(settings::hasKey)
}

private class SearchSettingsState(
    val settings: WebSearchSettings,
) {
    val nativeSave = SearchSave()
    val standaloneSave = SearchSave()
    var standalone by mutableStateOf(SavedStandalone(settings))
    var nativeEnabled by mutableStateOf(settings.nativeOpenAiEnabled)
}

private class SearchSave {
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun <T> submit(
        scope: CoroutineScope,
        write: () -> T,
        onSaved: (T) -> Unit,
    ) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                searchSettingsAttempt { write() }.onSuccess(onSaved).onFailure { failed = true }
            } finally {
                busy = false
            }
        }
    }
}

private val WebSearchProvider.brand: String
    get() =
        when (this) {
            WebSearchProvider.TAVILY -> "Tavily"
            WebSearchProvider.DEEPSEEK -> "DeepSeek"
        }

@Composable
internal fun WebSearchSettingsEntry() {
    val app = LocalContext.current.applicationContext as HelixApplication
    WebSearchSettingsEntry { WebSearchSettings.create(app, app.awaitAppContainer().storage.secrets) }
}

@Composable
internal fun WebSearchSettingsEntry(loadSettings: suspend () -> WebSearchSettings) {
    var saved by remember(loadSettings) { mutableStateOf<SearchSettingsState?>(null) }
    var failed by remember(loadSettings) { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(loadSettings, reload) {
        failed = false
        searchSettingsAttempt { SearchSettingsState(loadSettings()) }
            .onSuccess { saved = it }
            .onFailure { failed = true }
    }
    val state = saved
    val summary =
        state?.let {
            stringResource(
                R.string.web_search_summary,
                if (it.standalone.enabled) it.standalone.provider.brand else stringResource(R.string.web_search_off),
                stringResource(if (it.nativeEnabled) R.string.web_search_on else R.string.web_search_off),
            )
        }
    // A submitted write can finish and update the summary after the editor is collapsed.
    val scope = rememberCoroutineScope()
    SettingsDisclosure(stringResource(R.string.web_search_title), "settings-web-search", summary) {
        when {
            state != null -> {
                SearchEditors(state, scope)
            }

            failed -> {
                Text(stringResource(R.string.web_search_save_error))
                TextButton(onClick = { reload++ }) { Text(stringResource(R.string.web_search_retry)) }
            }

            else -> {
                Text(stringResource(R.string.web_search_loading))
            }
        }
    }
}

@Composable
private fun SearchEditors(
    state: SearchSettingsState,
    scope: CoroutineScope,
) {
    val context = LocalContext.current
    val savedMessage = stringResource(R.string.web_search_saved)

    fun showSaved() = Toast.makeText(context, savedMessage, Toast.LENGTH_SHORT).show()

    NativeSearchEditor(state.nativeEnabled, state.nativeSave.busy, state.nativeSave.failed) { enabled ->
        if (enabled != state.nativeEnabled) {
            state.nativeSave.submit(scope, { state.settings.saveNativeOpenAi(enabled) }) {
                state.nativeEnabled = enabled
                showSaved()
            }
        }
    }
    StandaloneSearchEditor(state.standalone, state.standaloneSave.busy, state.standaloneSave.failed) {
        provider,
        enabled,
        key,
        remove,
        ->
        state.standaloneSave.submit(scope, {
            if (remove) state.settings.removeKey(provider) else state.settings.save(enabled, key, provider)
            SavedStandalone(state.settings)
        }) {
            state.standalone = it
            showSaved()
        }
    }
}

@Composable
private fun NativeSearchEditor(
    saved: Boolean,
    busy: Boolean,
    failed: Boolean,
    onSave: (Boolean) -> Unit,
) {
    var enabled by remember(saved) { mutableStateOf(saved) }
    Row {
        Text(stringResource(R.string.native_search_enabled))
        Switch(
            enabled = !busy,
            checked = enabled,
            onCheckedChange = { enabled = it },
            modifier = Modifier.testTag("native-openai-search"),
        )
    }
    Text(stringResource(R.string.native_search_help))
    if (failed) Text(stringResource(R.string.web_search_save_error))
    Button(enabled = !busy && enabled != saved, onClick = { onSave(enabled) }) {
        Text(stringResource(R.string.native_search_save))
    }
}

@Composable
private fun StandaloneSearchEditor(
    saved: SavedStandalone,
    busy: Boolean,
    failed: Boolean,
    onApply: (WebSearchProvider, Boolean, String, Boolean) -> Unit,
) {
    var provider by remember(saved) { mutableStateOf(saved.provider) }
    var enabled by remember(saved) { mutableStateOf(saved.enabled) }
    var key by remember(saved) { mutableStateOf("") }
    val hasKey = saved.savedKeys[provider] == true
    Row {
        Text(stringResource(R.string.web_search_enabled))
        Switch(
            enabled = !busy,
            checked = enabled,
            onCheckedChange = { enabled = it },
            modifier = Modifier.testTag("web-search-enabled"),
        )
    }
    Text(stringResource(R.string.web_search_help))
    Row {
        WebSearchProvider.entries.forEach { option ->
            TextButton(enabled = !busy, onClick = {
                if (provider != option) {
                    provider = option
                    enabled = false
                    key = ""
                }
            }) {
                Text((if (provider == option) "✓ " else "") + option.brand)
            }
        }
    }
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        enabled = !busy,
        label = { Text(stringResource(if (hasKey) R.string.web_search_replace_key else R.string.web_search_key)) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        singleLine = true,
        modifier = Modifier.testTag("web-search-key"),
    )
    if (failed) Text(stringResource(R.string.web_search_save_error))
    val changed = provider != saved.provider || enabled != saved.enabled || key.isNotEmpty()
    Button(
        enabled = !busy && changed && (!enabled || hasKey || key.isNotBlank()),
        onClick = { onApply(provider, enabled, key, false) },
    ) { Text(stringResource(R.string.web_search_save)) }
    TextButton(enabled = !busy && hasKey, onClick = { onApply(provider, false, "", true) }) {
        Text(stringResource(R.string.web_search_remove_key))
    }
}

private suspend fun <T> searchSettingsAttempt(action: suspend () -> T): Result<T> =
    withContext(Dispatchers.IO) {
        runCatching { action() }.onFailure { failure ->
            if (failure is CancellationException || failure !is Exception) throw failure
        }
    }
