package com.hilex.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.hilex.app.R
import com.hilex.app.tool.DevicePermissionStatusTool
import com.hilex.app.tool.DevicePermissionTool
import com.hilex.app.tool.PermissionRequestStatus
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Only launch and host attachment run on main. The original worker owns the wait and the fresh lookup. */
internal class PermissionRequestHost(
    private val onMain: (() -> ToolExecutorResult?) -> ToolExecutorResult? = { it() },
) {
    private class Attempt(
        val key: String,
    ) {
        val returned = CountDownLatch(1)
        var unsubscribe: (() -> Unit)? = null
        var closed = false
        var submitted = false
    }

    private val active = AtomicReference<Attempt?>()
    private var launch: ((PermissionFlow, String) -> PermissionRequestStatus)? = null

    fun attach(handler: (PermissionFlow, String) -> PermissionRequestStatus): () -> Unit {
        launch = handler
        return { if (launch === handler) launch = null }
    }

    fun owns(key: String): Boolean = active.get()?.key == key

    fun complete(key: String) {
        active
            .get()
            ?.takeIf { it.key == key }
            ?.returned
            ?.countDown()
    }

    fun dispatch(
        flow: PermissionFlow,
        call: ExecutableToolCall,
        recheck: () -> PermissionFlow,
    ): ToolExecutorResult {
        DevicePermissionTool.stopBeforeLaunch(call)?.let { return it }
        return if (flow is PermissionFlow.NoLaunch) {
            DevicePermissionTool.result(flow.status, flow.recovery)
        } else {
            request(flow, call, recheck)
        }
    }

    private fun request(
        flow: PermissionFlow,
        call: ExecutableToolCall,
        recheck: () -> PermissionFlow,
    ): ToolExecutorResult {
        val kind =
            when {
                flow is PermissionFlow.Runtime -> "runtime"
                flow is PermissionFlow.SettingsPage && flow.observePermission != null -> "sdk"
                else -> "settings"
            }
        val attempt = Attempt("$kind:${UUID.randomUUID()}")
        val dispatch = if (kind == "settings") "settings-launched" else "request-launched"
        return try {
            onMain {
                synchronized(attempt) {
                    if (attempt.closed) ToolExecutorResult.Cancelled else start(flow, call, attempt)
                }
            } ?: awaitResult(attempt, call, dispatch, recheck)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            synchronized(attempt) {
                attempt.closed = true
                interrupted(dispatch, true, confirmed = attempt.submitted)
            }
        } finally {
            synchronized(attempt) {
                attempt.closed = true
                active.compareAndSet(attempt, null)
                attempt.unsubscribe?.invoke()
            }
        }
    }

    private fun awaitResult(
        attempt: Attempt,
        call: ExecutableToolCall,
        dispatch: String,
        recheck: () -> PermissionFlow,
    ): ToolExecutorResult {
        // Leave one polling interval for the dispatcher's watchdog to receive the confirmed dispatch fact.
        while (attempt.returned.count != 0L) {
            val cancelled = call.cancel.isCancelled()
            if (cancelled || !Instant.now().plusMillis(100).isBefore(call.deadline)) {
                return interrupted(dispatch, cancelled)
            }
            attempt.returned.await(50, TimeUnit.MILLISECONDS)
        }
        return DevicePermissionStatusTool.observed(DevicePermissionStatusTool.resolveSafely(recheck), dispatch)
    }

    private fun start(
        flow: PermissionFlow,
        call: ExecutableToolCall,
        attempt: Attempt,
    ): ToolExecutorResult? {
        val handler = launch ?: return DevicePermissionTool.result(PermissionRequestStatus.BACKGROUND, flow.recovery)
        return when {
            !active.compareAndSet(null, attempt) -> {
                DevicePermissionTool.result(PermissionRequestStatus.BUSY, flow.recovery)
            }

            else -> {
                if (flow is PermissionFlow.SettingsPage) {
                    attempt.unsubscribe = flow.observePermission?.invoke(flow.intent) { complete(attempt.key) }
                }
                DevicePermissionTool.stopBeforeLaunch(call) ?: call.beginDeadlineEffect?.invoke() ?: run {
                    val status = handler(flow, attempt.key)
                    if (status == PermissionRequestStatus.REQUESTED) {
                        attempt.submitted = true
                        null
                    } else {
                        DevicePermissionTool.result(status, flow.recovery)
                    }
                }
            }
        }
    }

    private fun interrupted(
        dispatch: String,
        cancelled: Boolean,
        confirmed: Boolean = true,
    ): ToolExecutorResult {
        val fact = if (confirmed) dispatch else "dispatch uncertain"
        val reason = if (cancelled) "interrupted" else "timed out"
        val detail = "Permission $fact; wait $reason. Grant unconfirmed. Check hilex_permission_status; do not replay."
        return if (cancelled) {
            ToolExecutorResult.CancelledWithEffectTruth(detail, sideEffectFree = false, requiresReview = true)
        } else {
            ToolExecutorResult.TimedOutWithEffectTruth(detail, sideEffectFree = false, requiresReview = true)
        }
    }
}

private val foregroundHost =
    PermissionRequestHost { start ->
        runBlocking { withContext(Dispatchers.Main.immediate) { start() } }
    }

internal fun requestSystemPermission(
    context: Context,
    name: String,
    call: ExecutableToolCall,
): ToolExecutorResult {
    fun resolve() = SystemPermissionRequest(context).resolve(name)
    return foregroundHost.dispatch(DevicePermissionStatusTool.resolveSafely(::resolve), call, ::resolve)
}

/** Register by attempt, not by permission. Never bind an abandoned Android result to the next launch. */
private class PermissionLaunchers(
    private val registry: ActivityResultRegistry,
) {
    private var launcher: ActivityResultLauncher<*>? = null

    fun clear() {
        launcher?.unregister()
        launcher = null
    }

    fun register(
        key: String,
        finish: (String) -> Unit,
        flow: PermissionFlow? = null,
    ): PermissionRequestStatus {
        clear()
        return if (key.startsWith("runtime:")) {
            val runtime = registry.register(key, ActivityResultContracts.RequestMultiplePermissions()) { finish(key) }
            launcher = runtime
            if (flow is PermissionFlow.Runtime) {
                submitPermissionRequest { runtime.launch(flow.names.toTypedArray()) }
            } else {
                PermissionRequestStatus.REQUESTED
            }
        } else {
            val settings =
                registry.register(key, ActivityResultContracts.StartActivityForResult()) { result ->
                    if (!key.startsWith("sdk:") || result.resultCode != Activity.RESULT_FIRST_USER) finish(key)
                }
            launcher = settings
            // Re-registration restores the matching key only, never the effect.
            (flow as? PermissionFlow.SettingsPage)?.launch { settings.launch(it) } ?: PermissionRequestStatus.REQUESTED
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun ForegroundPermissionRequests(host: PermissionRequestHost = foregroundHost) {
    val activity = requireNotNull(LocalActivity.current)
    val registry = requireNotNull(LocalActivityResultRegistryOwner.current).activityResultRegistry
    val launchers = remember(registry) { PermissionLaunchers(registry) }
    var key by rememberSaveable { mutableStateOf<String?>(null) }
    var runtimeNames by rememberSaveable { mutableStateOf(emptyArray<String>()) }
    var recovery by rememberSaveable { mutableStateOf<String?>(null) }
    var manualRecovery by rememberSaveable { mutableStateOf<String?>(null) }

    fun notGranted(name: String) = activity.checkSelfPermission(name) != PackageManager.PERMISSION_GRANTED

    fun finish(returned: String) {
        if (key != returned) return
        if (host.owns(returned)) {
            recovery = runtimeNames.firstOrNull(::notGranted)
            host.complete(returned)
        }
        runtimeNames = emptyArray()
        key = null
    }

    val details =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            manualRecovery?.let { name ->
                recovery = name.takeIf(::notGranted)
                manualRecovery = null
            }
        }
    DisposableEffect(launchers) {
        key?.let { launchers.register(it, ::finish) }
        onDispose { launchers.clear() }
    }
    LifecycleResumeEffect(launchers) {
        recovery = recovery?.takeIf(::notGranted)
        val detach =
            host.attach { flow, id ->
                key = id
                runtimeNames = (flow as? PermissionFlow.Runtime)?.names.orEmpty().toTypedArray()
                val previous = recovery
                recovery = null
                manualRecovery = null
                val status = launchers.register(id, ::finish, flow)
                if (status != PermissionRequestStatus.REQUESTED) {
                    recovery = previous
                    key = null
                    runtimeNames = emptyArray()
                    launchers.clear()
                }
                status
            }
        onPauseOrDispose { detach() }
    }
    recovery?.let { name ->
        PermissionRecoveryDialog(activity, name, onDismiss = { recovery = null }) {
            if (!notGranted(name)) {
                recovery = null
            } else if (manualRecovery == null && recovery == name) {
                val intent =
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri())
                if (submitPermissionRequest { details.launch(intent) } == PermissionRequestStatus.UNAVAILABLE) {
                    Toast.makeText(activity, R.string.permissions_settings_unavailable, Toast.LENGTH_LONG).show()
                } else {
                    manualRecovery = name
                    recovery = null
                }
            }
        }
    }
}

internal inline fun submitPermissionRequest(submit: () -> Unit): PermissionRequestStatus =
    try {
        submit()
        PermissionRequestStatus.REQUESTED
    } catch (_: ActivityNotFoundException) {
        PermissionRequestStatus.UNAVAILABLE
    } catch (_: SecurityException) {
        PermissionRequestStatus.UNAVAILABLE
    }

@Composable
@Suppress("FunctionName")
private fun PermissionRecoveryDialog(
    context: Context,
    name: String,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val pm = context.packageManager
    val label =
        try {
            pm.getPermissionInfo(name, 0).loadLabel(pm).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            name
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = { Text(stringResource(R.string.permissions_not_granted)) },
        confirmButton = {
            TextButton(onClick = onOpenSettings, modifier = Modifier.testTag("permissionRecoveryOpenSettings")) {
                Text(stringResource(R.string.permissions_open_app_settings))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("permissionRecoveryDismiss")) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}
