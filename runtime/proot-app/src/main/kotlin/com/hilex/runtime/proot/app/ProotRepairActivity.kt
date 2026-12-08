package com.hilex.runtime.proot.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hilex.runtime.proot.core.InstallFacts
import com.hilex.runtime.proot.core.InstallOutcome
import com.hilex.runtime.proot.core.RollbackOutcome
import com.hilex.runtime.proot.core.RootFsInstaller
import com.hilex.runtime.proot.core.RuntimeInstallation
import com.hilex.runtime.proot.core.RuntimeInstallationState
import com.hilex.runtime.proot.core.SmokeStatus
import com.hilex.runtime.proot.ipc.ProotRuntimeProtocol
import com.hilex.ui.shared.HelixTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** User maintenance of the bundled Linux environment, entirely within the private :proot process. */
class ProotRepairActivity : ComponentActivity() {
    private lateinit var ui: Context
    private var page by mutableStateOf<RepairPage?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ui = runtimeUiContext()
        setContent {
            CompositionLocalProvider(LocalContext provides ui, LocalConfiguration provides ui.resources.configuration) {
                HelixTheme { RepairScreen(page, ::finish, ::openLegal, ::execute) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                ProotMaintenancePresentation.revisions.collectLatest {
                    val fresh = withContext(Dispatchers.IO) { loadPage() }
                    if (page?.receipt?.busy == true && !fresh.receipt.busy && !fresh.receipt.needsAttention) {
                        android.widget.Toast
                            .makeText(
                                ui,
                                fresh.receipt.message,
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                    }
                    page = fresh
                }
            }
        }
    }

    private fun openLegal() {
        startActivity(
            Intent(this, ProotLegalActivity::class.java).apply {
                putExtra(
                    ProotRuntimeProtocol.EXTRA_UI_LANGUAGE_TAGS,
                    ui.resources.configuration.locales
                        .toLanguageTags(),
                )
            },
        )
    }

    private fun loadPage(): RepairPage {
        val root = ProotRuntimeInstaller.runtimeRoot(this)
        val installed = inspect()
        val rollback =
            runCatching {
                val active = RootFsInstaller.currentActive(root) ?: return@runCatching false
                val previous = RootFsInstaller.currentRollback(root) ?: return@runCatching false

                fun saved(id: String): Boolean {
                    val directory = File(root, id)
                    val noFollow = java.nio.file.LinkOption.NOFOLLOW_LINKS
                    return directory.canonicalFile.parentFile == root.canonicalFile &&
                        java.nio.file.Files
                            .isDirectory(directory.toPath(), noFollow) &&
                        java.nio.file.Files
                            .isRegularFile(File(directory, "manifest.json").toPath(), noFollow)
                }
                active.installId != previous.installId && saved(active.installId) && saved(previous.installId)
            }.getOrDefault(false)
        return RepairPage(installed, rollback, root.exists(), ProotMaintenancePresentation.receipt(ui))
    }

    private fun inspect(): RuntimeInstallation =
        runCatching {
            RuntimeInstallation.inspect(
                ProotRuntimeInstaller.runtimeRoot(this),
                ProotRuntimeInstaller.loadEmbeddedLock(this),
            )
        }.getOrElse { RuntimeInstallation(RuntimeInstallationState.DAMAGED, diagnostic = it.message) }

    private fun execute(
        action: RepairAction,
        expected: RuntimeInstallation,
    ) {
        if (!ProotMaintenancePresentation.begin(ui, action.progress)) return
        page = page?.copy(receipt = ProotMaintenancePresentation.receipt(ui))
        Thread {
            val outcome =
                runCatching {
                    ProotRuntimeMaintenance.run(this) { perform(action, expected) }
                }
            val failure = outcome.exceptionOrNull()
            val message =
                when (failure) {
                    null -> action.success
                    is ProotEnvironmentInUse -> R.string.proot_environment_in_use
                    else -> R.string.proot_environment_action_failed
                }
            ProotMaintenancePresentation.finish(ui, message, failure)
        }.start()
    }

    private fun perform(
        action: RepairAction,
        expected: RuntimeInstallation,
    ) {
        val root = ProotRuntimeInstaller.runtimeRoot(this)
        check(inspect() == expected) { ui.getString(R.string.proot_environment_changed) }
        when (action) {
            RepairAction.PREPARE, RepairAction.UPDATE, RepairAction.REPAIR -> {
                install()
            }

            RepairAction.RECOVER -> {
                RuntimeInstallation.recoverActivation(
                    root,
                    ProotRuntimeInstaller.loadEmbeddedLock(this),
                    facts(),
                    requireNotNull(expected.manifest).installId,
                    requireNotNull(expected.recoverySource),
                )
            }

            RepairAction.RESET -> {
                check(
                    expected.state == RuntimeInstallationState.RESET_REQUIRED,
                ) { ui.getString(R.string.proot_environment_changed) }
                remove(root)
                install()
            }

            RepairAction.REMOVE -> {
                remove(root)
            }

            RepairAction.CHECK -> {
                val result = RuntimeInstallation.check(root, ProotRuntimeInstaller.loadEmbeddedLock(this), facts())
                check(result.status == SmokeStatus.PASSED) { result.failures.joinToString("; ") }
            }

            RepairAction.ROLLBACK -> {
                when (val result = RootFsInstaller.activateRollback(root, System.currentTimeMillis())) {
                    is RollbackOutcome.Done -> Unit
                    is RollbackOutcome.Failed -> error(result.reason)
                    else -> error(ui.getString(R.string.proot_rollback_no_saved))
                }
            }
        }
    }

    private fun remove(root: File) {
        check(ProotRuntimeRemoval.remove(root).removed) { ui.getString(R.string.proot_remove_failure) }
    }

    private fun facts() = InstallFacts(ProotNative.pageSizeBytes(), System.currentTimeMillis())

    private fun install() {
        val request =
            ProotRuntimeInstaller.buildInstallRequest(
                this,
                ProotRuntimeInstaller.loadEmbeddedLock(this),
                ProotNative.pageSizeBytes(),
                System.currentTimeMillis(),
            )
        when (val result = RootFsInstaller.install(request)) {
            is InstallOutcome.Success -> Unit
            is InstallOutcome.Failure -> error("${result.stage}: ${result.reason}")
        }
    }
}
