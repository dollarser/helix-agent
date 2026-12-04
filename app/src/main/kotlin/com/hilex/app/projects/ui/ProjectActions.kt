package com.hilex.app.projects.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.hilex.app.R
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.ui.WorkspaceTreePicker
import com.hilex.app.ui.rememberWorkspaceStoragePermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hilex.ui.shared.R as SharedR

internal class ProjectActions(
    private val scope: CoroutineScope,
) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set

    val directoryError: Int? get() =
        error?.let {
            if (it ==
                SharedR.string.project_failed
            ) {
                R.string.project_directory_failed
            } else {
                it
            }
        }

    @Suppress("TooGenericExceptionCaught")
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error =
                    when (failure.message) {
                        "PROJECT_SESSION_BUSY" -> R.string.project_busy
                        "PROJECT_CHANGED" -> R.string.project_changed
                        "PROJECT_STORAGE_PERMISSION" -> R.string.project_directory_failed
                        else -> SharedR.string.project_failed
                    }
            } finally {
                busy = false
            }
        }
    }
}

/** Only the initiating operation is resumed; cancelling DocumentsUI leaves its form untouched. */
@Composable
internal fun rememberProjectAccess(
    parent: ProjectParentDirectory,
    actions: ProjectActions,
    proceed: suspend (String) -> Unit,
): suspend (String, String?, Boolean) -> Unit {
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingReference by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingWrite by rememberSaveable { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(WorkspaceTreePicker()) { result ->
            val operation = pending
            pending = null
            if (result != null && operation != null) {
                actions.run {
                    withContext(Dispatchers.IO) { parent.confirmRoot(result) }
                    proceed(operation)
                }
            }
        }
    val requestStorage =
        rememberWorkspaceStoragePermission {
            val operation = pending
            val reference = pendingReference
            pending = null
            if (operation != null) {
                actions.run {
                    check(
                        !withContext(Dispatchers.IO) { parent.needsRoot(reference, pendingWrite) },
                    ) { "PROJECT_STORAGE_PERMISSION" }
                    proceed(operation)
                }
            }
        }
    return { operation, reference, write ->
        if (withContext(Dispatchers.IO) { parent.needsRoot(reference, write) }) {
            pending = operation
            pendingReference = reference
            pendingWrite = write
            try {
                requestStorage()
            } catch (unavailable: ActivityNotFoundException) {
                if (!withContext(Dispatchers.IO) { parent.isInRoot(reference) }) throw unavailable
                picker.launch(parent.rootPickerStart())
            }
        } else {
            proceed(operation)
        }
    }
}

@Composable
internal fun rememberProjectActions(): ProjectActions {
    val scope = rememberCoroutineScope()
    return remember(scope) { ProjectActions(scope) }
}
