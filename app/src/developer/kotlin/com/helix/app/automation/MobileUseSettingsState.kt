package com.helix.app.automation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import com.helix.extensions.mobileuse.config.MobileUseGrantStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Draft UI state never grants a scope. Stored settings override the product default after a successful write.
 */
@Suppress("TooGenericExceptionCaught") // UI storage boundary reports failure; cancellation still propagates.
internal class MobileUseSettingsState(
    private val store: MobileUseGrantStore,
) {
    var packages by mutableStateOf(emptyList<String>())
    var wholePhone by mutableStateOf(true)
    var background by mutableStateOf(false)
        private set
    var backgroundError by mutableStateOf<Int?>(null)
        private set
    var allowMoveFromMain by mutableStateOf(false)
    private var baselineBackground by mutableStateOf(false)
    private var baselineAllowMove by mutableStateOf(false)
    var loaded by mutableStateOf(false)
    private var checkingBackground by mutableStateOf(false)
    private var storageBusy by mutableStateOf(false)
    val busy get() = storageBusy || checkingBackground
    val saving get() = storageBusy && loaded
    var failed by mutableStateOf(false)
    var requiresReset by mutableStateOf(false)
    private var scopeAvailable by mutableStateOf(false)
    private var baselinePackages by mutableStateOf(emptyList<String>())
    private var baselineWholePhone by mutableStateOf(true)

    val dirty get() =
        background != baselineBackground || allowMoveFromMain != baselineAllowMove ||
            wholePhone != baselineWholePhone ||
            (!wholePhone && packages.toSet() != baselinePackages.toSet())
    val applied get() = scopeAvailable && !dirty && !failed
    val canSave get() = loaded && !busy && (wholePhone || packages.isNotEmpty())

    suspend fun selectBackground(
        enabled: Boolean,
        unavailableReason: () -> Int?,
    ) {
        if (!loaded || busy) return
        backgroundError = null
        if (!enabled) {
            background = false
            return
        }
        checkingBackground = true
        try {
            backgroundError = withContext(Dispatchers.IO) { unavailableReason() }
            background = backgroundError == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            backgroundError = com.helix.app.R.string.mobile_use_shell_unavailable
        } finally {
            checkingBackground = false
        }
    }

    fun discard() {
        backgroundError = null
        packages = baselinePackages
        wholePhone = baselineWholePhone
        background = baselineBackground
        allowMoveFromMain = baselineAllowMove
        failed = requiresReset
    }

    suspend fun load() {
        if (loaded || busy) return
        storageBusy = true
        failed = false
        requiresReset = false
        try {
            val (config, display) =
                withContext(Dispatchers.IO) {
                    store.globalConfiguration() to store.executionSettings()
                }
            packages =
                config
                    ?.scope
                    ?.allowedPackages
                    .orEmpty()
                    .toList()
            wholePhone = config?.scope?.allApplications != false
            background = config?.backgroundDisplay ?: display.first
            allowMoveFromMain = config?.allowMoveFromMain == true
            baselineBackground = background
            baselineAllowMove = allowMoveFromMain
            scopeAvailable = config != null
            baselinePackages = packages
            baselineWholePhone = wholePhone
            loaded = true
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: com.helix.extensions.mobileuse.config.MobileUseConfigurationUnreadable) {
            requiresReset = true
            recordFailure(failure, com.helix.app.diagnostics.OperationFailureLog.Stage.MOBILE_SCOPE_LOAD)
        } catch (failure: RuntimeException) {
            com.helix.app.diagnostics.OperationFailureLog.record(
                com.helix.app.diagnostics.OperationFailureLog.Stage.MOBILE_SCOPE_LOAD,
                failure,
            )
            failed = true
        } finally {
            storageBusy = false
        }
    }

    suspend fun save(): Boolean {
        if (!canSave) return false
        storageBusy = true
        failed = false
        val selected = packages.toSet()
        val all = wholePhone
        val useBackground = background
        val move = allowMoveFromMain
        return try {
            withContext(Dispatchers.IO) {
                store.configureGlobal(selected, all)
                store.configureExecution(useBackground, move)
            }
            baselinePackages = selected.toList()
            baselineWholePhone = all
            baselineBackground = useBackground
            baselineAllowMove = move
            scopeAvailable = true
            true
        } catch (cancel: CancellationException) {
            // A database write may have committed. Re-read its authoritative result on return.
            loaded = false
            throw cancel
        } catch (failure: com.helix.extensions.mobileuse.config.MobileUseConfigurationUnreadable) {
            requiresReset = true
            recordFailure(failure, com.helix.app.diagnostics.OperationFailureLog.Stage.MOBILE_SCOPE_SAVE)
            false
        } catch (failure: RuntimeException) {
            com.helix.app.diagnostics.OperationFailureLog.record(
                com.helix.app.diagnostics.OperationFailureLog.Stage.MOBILE_SCOPE_SAVE,
                failure,
            )
            failed = true
            false
        } finally {
            storageBusy = false
        }
    }

    private fun recordFailure(
        failure: RuntimeException,
        stage: com.helix.app.diagnostics.OperationFailureLog.Stage,
    ) {
        com.helix.app.diagnostics.OperationFailureLog
            .record(stage, failure)
        failed = true
    }

    companion object {
        fun saver(store: MobileUseGrantStore) =
            listSaver<MobileUseSettingsState, Any>(
                save = {
                    listOf(
                        it.packages.joinToString("\n"),
                        it.wholePhone,
                        it.loaded && !it.storageBusy,
                        it.scopeAvailable,
                        it.baselinePackages.joinToString("\n"),
                        it.baselineWholePhone,
                        it.background,
                        it.allowMoveFromMain,
                        it.baselineBackground,
                        it.baselineAllowMove,
                    )
                },
                restore = { values ->
                    MobileUseSettingsState(store).apply {
                        packages = (values[0] as String).lines().filter(String::isNotEmpty)
                        wholePhone = values[1] as Boolean
                        loaded = values[2] as Boolean
                        scopeAvailable = values[3] as Boolean
                        baselinePackages = (values[4] as String).lines().filter(String::isNotEmpty)
                        baselineWholePhone = values[5] as Boolean
                        background = values[6] as Boolean
                        allowMoveFromMain = values[7] as Boolean
                        baselineBackground = values[8] as Boolean
                        baselineAllowMove = values[9] as Boolean
                    }
                },
            )
    }
}
