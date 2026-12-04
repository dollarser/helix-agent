package com.hilex.app.provider.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

/** Retain an unfinished form across rotation, without serializing credentials into saved state. */
internal class ProviderEditorState(
    private val scope: kotlinx.coroutines.CoroutineScope? = null,
) : ViewModel() {
    var requestedSetup by mutableStateOf<com.hilex.app.provider.ProviderSetup?>(null)

    fun startNew(
        template: com.hilex.provider.catalog.ProviderTemplate,
        session: com.hilex.app.provider.ProviderDraftSaveSession,
        prefill: com.hilex.app.provider.ProviderSetup.Custom? = null,
    ) {
        row = null
        models =
            ProviderModelsEditorState(
                com.hilex.app.provider
                    .ProviderModelSelection(),
            ).apply {
                addingModel = true
                manual = prefill?.model.orEmpty()
            }
        saveSession = session
        form =
            ProviderForm(
                providerId = null,
                template = template,
                protocol = prefill?.protocol ?: template.protocol,
                fields =
                    ProviderForm.FormFields(
                        name = prefill?.name ?: template.displayName,
                        endpoint = prefill?.endpoint ?: template.defaultEndpoint?.full.orEmpty(),
                        model = "",
                        headerName = "",
                        headerValue = "",
                        apiKey = "",
                    ),
                preservedHeaders = template.defaultHeaders,
                hasStoredKey = false,
                error = null,
            )
    }

    var form by mutableStateOf<ProviderForm?>(null)
    var row: com.hilex.app.provider.ProviderRowUi? = null
    var models: ProviderModelsEditorState? = null
    var saveSession: com.hilex.app.provider.ProviderDraftSaveSession? = null
    var saving by mutableStateOf(false)
        private set

    fun close() {
        if (saving) return
        form = null
        row = null
        models = null
        saveSession = null
    }

    fun save(
        target: ProviderForm,
        persist: suspend (ProviderForm) -> SaveResult,
    ) {
        if (saving || form != target) return
        saving = true
        (scope ?: viewModelScope).launch {
            try {
                val result = persist(target)
                if (form == target) {
                    form =
                        when (result) {
                            SaveResult.Saved -> {
                                row = null
                                models = null
                                saveSession = null
                                null
                            }

                            is SaveResult.Rejected -> {
                                target.copy(error = result)
                            }
                        }
                }
            } finally {
                saving = false
            }
        }
    }
}
