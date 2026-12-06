package com.hilex.app

import android.content.Context
import android.os.Process
import android.util.Log
import com.hilex.app.diagnostics.ProcessDiagnostics
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.voice.ReadAloudService
import com.hilex.app.voice.SpeechServiceSettings
import com.hilex.core.model.SystemClock
import kotlinx.coroutines.flow.asStateFlow

@Suppress("TooManyFunctions") // Application lifecycle and lazy service ownership stay in one boundary.
class HelixApplication : RuntimeStorageApplication() {
    @Volatile private var startupNoticeStore: FirstLaunchStore? = null
    private val mutableOnboarding = kotlinx.coroutines.flow.MutableStateFlow<StartupOnboarding?>(null)
    internal val startupOnboarding = mutableOnboarding.asStateFlow()

    internal fun refreshStartupOnboarding() {
        startupNoticeStore?.let { mutableOnboarding.value = it.onboarding }
    }

    internal fun acceptStartupNotice() {
        requireNotNull(startupNoticeStore).acceptNotice()
        refreshStartupOnboarding()
    }

    internal fun finishStartupPermissions() {
        requireNotNull(startupNoticeStore).markSeen()
        refreshStartupOnboarding()
    }

    private val profileRestore by lazy {
        com.hilex.app.backup
            .ProfileRestoreCoordinator(this)
    }
    private val profileInitialization by lazy {
        BackgroundInitialization("helix-profile-init") {
            startupPhase("profile-restore") { profileRestore.recoverBeforeConsumers() }
            com.hilex.core.policy.network.NativeNetwork
                .initialize(filesDir)
        }
    }

    private fun awaitPortableProfile() {
        check(!Process.isIsolated() && getProcessName() == packageName)
        profileInitialization.await()
    }

    @Synchronized
    internal fun leaveReadAloudIfInitialized() {
        readAloudService?.leave()
    }

    val account by lazy {
        awaitPortableProfile()
        com.hilex.app.account.AccountSession(
            com.hilex.app.account
                .AccountSecretStorage(
                    com.hilex.core.storage.AndroidKeystoreSecretStore
                        .create(this),
                ),
            noticeScheduleFile = java.io.File(noBackupFilesDir, "notice-checks.properties"),
            noticeMonotonicMillis = android.os.SystemClock::elapsedRealtime,
        )
    }

    internal val runtimeRecoveryReady = kotlinx.coroutines.CompletableDeferred<Unit>()
    val speechSettings by lazy {
        awaitPortableProfile()
        com.hilex.app.voice
            .SpeechSettingsStore(
                this,
                com.hilex.app.voice
                    .ConfiguredSpeechProviders { appContainer.storage },
            )
    }
    val speechConsent by lazy {
        awaitPortableProfile()
        com.hilex.app.voice
            .SpeechConsentStore(this)
    }
    private var readAloudSettings: com.hilex.app.voice.SpeechServiceSettings? = null
    private var readAloudIdentity: String? = null
    private var readAloudService: com.hilex.app.voice.ReadAloudService? = null
    private val speechSynthesis = kotlinx.coroutines.sync.Mutex()

    suspend fun stopSpeechForInput() {
        val active = synchronized(this) { readAloudService }
        active?.stopAndAwait()
    }

    val readAloud: com.hilex.app.voice.ReadAloudService
        @Synchronized get() {
            val settings = speechSettings.forAccount(account.status.value)
            if (settings != readAloudSettings || (settings.requiresAccount && readAloudIdentity != account.identity)) {
                readAloudService?.close()
                readAloudService = createReadAloud(settings)
                readAloudSettings = settings
                readAloudIdentity = account.identity
            }
            return requireNotNull(readAloudService)
        }

    val offlineAsr by lazy {
        com.hilex.app.voice
            .OfflineAsrModel(
                com.hilex.app.voice.LocalSpeechModel
                    .asr(this),
            )
    }

    val replyAudioSettings by lazy {
        com.hilex.app.voice
            .ReplyAudioSettings(this)
    }

    private fun createReadAloud(settings: SpeechServiceSettings): ReadAloudService {
        val identity = account.identity
        val audio =
            com.hilex.app.voice
                .SpeechAudio(this)
        return com.hilex.app.voice.ReadAloudService(
            com.hilex.app.voice
                .LocalSpeechModel(this),
            { directory ->
                com.hilex.app.voice
                    .MeloSpeechEngine(directory)
            },
            audio::focus,
            audio::sink,
            cloudEngine =
                if (settings.httpEnabled) {
                    {
                        settings.validate()
                        if (settings.useAccountLogin) check(account.signedIn.value && account.identity == identity)
                        speechSettings.tts(settings, account)
                    }
                } else {
                    null
                },
            uploadDestination = settings.ttsEndpoint.takeIf { settings.httpEnabled },
            segmentedHttp = settings.httpEnabled && !settings.ttsWebSocket,
            accountIdentity = identity.takeIf { settings.requiresAccount },
            synthesis = speechSynthesis,
        )
    }

    internal val auxiliaryPreview by lazy { AuxiliaryPreviewMaintenance(this) }

    val reminders by lazy {
        awaitPortableProfile()
        com.hilex.app.reminder.ReminderService(
            com.hilex.core.storage.reminder
                .ReminderStore(this),
            com.hilex.app.reminder
                .ReminderPlatform(this),
        )
    }
    val knowledge by lazy {
        awaitPortableProfile()
        com.hilex.app.knowledge
            .KnowledgeService(this) { message ->
                android.widget.Toast
                    .makeText(this, message, android.widget.Toast.LENGTH_SHORT)
                    .show()
            }
    }
    private val containerInitialization by lazy {
        check(!Process.isIsolated() && getProcessName() == packageName) {
            "AppContainer belongs to the main process"
        }
        AppInitialization<DefaultAppContainer>(
            factory = {
                com.hilex.app.backup.ProfileReplacement.consumersStarted = true
                // Initialization runs off main. Restore local identity before model admission/UI rows.
                try {
                    kotlinx.coroutines.runBlocking { account.restore() }
                } catch (_: java.io.IOException) {
                    Log.w("HelixAccount", "Account restoration unavailable; built-in models remain locked")
                }
                startupPhase("container") { DefaultAppContainer(this, account, knowledge) }
            },
            onReady = {
                val restoring =
                    com.hilex.app.backup.ProfileReplacement
                        .pending(this)
                if (restoring) {
                    kotlinx.coroutines.runBlocking {
                        reminders.reconcile()
                        it.scheduledAgents.reconcile()
                    }
                }
                // Fence the old process's durable work before any consumer can admit a new request.
                val recovered = recoverBeforeAdmission(it, restoring)
                it.start()
                if (recovered) it.chatService.onRecoveryCompleted()
                if (restoring) finishRecovery(it, synchronous = true)
                profileRestore.completeAfterConsumers()
                reminders.recoverAsync()
                com.hilex.app.reminder.ReminderRecovery
                    .periodic(this)
                if (!restoring && recovered) finishRecovery(it)
            },
            onFailure = {
                profileRestore.markConsumerFailure()
                Log.e("HelixStartup", "Application initialization failed", it)
            },
            failureState = {
                if (com.hilex.app.backup.ProfileReplacement
                        .pending(this) ||
                    com.hilex.app.backup.ProfileReplacement.restoreAttempted
                ) {
                    AppStartupState.RestoreFailed
                } else {
                    AppStartupState.Failed
                }
            },
            beforeReset = {
                com.hilex.app.goal.GoalReminderScheduler
                    .cancelForDatabaseReset(this)
            },
            preflight = {
                startupPhase("preflight") {
                    awaitPortableProfile()
                    startupNoticeStore =
                        FirstLaunchStore(
                            com.hilex.app.internal
                                .PrefsLineStore(this, "helix-ui", synchronous = true),
                        )
                    refreshStartupOnboarding()
                    com.hilex.core.storage.HelixStorage
                        .requireCurrentPreview(this)
                    auxiliaryPreview.inspectAll()
                }
            },
        )
    }

    /** Room initialization always runs off main, even when an Activity wins first access. */
    val appContainer: AppContainer
        get() = containerInitialization.await()

    suspend fun awaitAppContainer(): AppContainer = containerInitialization.awaitAsync()

    internal val startupState get() = containerInitialization.state

    internal fun confirmPreviewReset(request: com.hilex.core.storage.PreviewDatabaseResetRequired) =
        containerInitialization.confirmReset(request)

    internal fun recheckPreviewState() = containerInitialization.recheck()

    internal fun readyAppContainerOrNull(): AppContainer? = containerInitialization.readyOrNull()

    private lateinit var processDiagnostics: ProcessDiagnostics

    /**
     * HXA-069: apply the app UI language to the application context (and thus every service and
     * resource built from it) before any resource is read. [AppLanguageStore.effectiveLocaleList]
     * is fail-closed — a read error degrades to the system default, never to an empty/invalid
     * locale.
     */
    override fun attachBaseContext(base: Context) {
        if (Process.isIsolated()) {
            super.attachBaseContext(base)
            return
        }
        super.attachBaseContext(
            AppLanguageStore.wrapForLocale(base, AppLanguageStore.effectiveLocaleList(base)),
        )
    }

    /**
     * Process-restart recovery (HXA-015). The storage-backed coordinator marks leftover active
     * Turns INTERRUPTED and parks RUNNING goals; it is a no-op on an already-recovered
     * database. It runs on a background thread because Room queries are not allowed on the
     * main thread. HXA-028: the coordinator shares the container's HelixStorage (one database
     * connection per process) instead of opening a second connection.
     *
     * The broad catch is intentional (suppressed below): a startup maintenance failure — any
     * persistence, validation or mapping error — must not take the app down on every cold
     * start; it is logged in full and recovery is re-attempted at the next start, with the
     * persisted state consistent either way (doc 9.2). Genuine Errors are not swallowed.
     */
    override fun onCreate() {
        super.onCreate()
        if (!Process.isIsolated() && getProcessName() != packageName) {
            check(
                !com.hilex.app.backup.ProfileReplacement
                    .pending(this),
            ) { "RESTORE_RESTART_REQUIRED" }
            com.hilex.core.policy.network.NativeNetwork
                .initialize(filesDir)
        }
        if (Process.isIsolated()) return
        val processName = getProcessName()
        if (processName != packageName) {
            if (processName in
                setOf("$packageName:model_runtime", "$packageName:proot", "$packageName:subscriptions")
            ) {
                com.hilex.app.diagnostics.DiagnosticArchives
                    .install(this, writerOnly = true)
            }
            return
        }
        com.hilex.app.diagnostics.ClientRequestDiagnostics
            .install(this)
        com.hilex.app.diagnostics.DiagnosticArchives
            .install(this)
        processDiagnostics = ProcessDiagnostics.install(this)
        // Schedule before recovery/UI access, preserving the private Runtime process guard.
        containerInitialization
    }

    @Suppress("TooGenericExceptionCaught")
    private fun recoverBeforeAdmission(
        container: DefaultAppContainer,
        restoring: Boolean,
    ): Boolean =
        try {
            val report = container.turnEngine.recoverOnStartup()
            if (report.unreadableTurns.isNotEmpty()) {
                Log.w(TAG, "Unrecognized persisted state in ${report.unreadableTurns.size} turns")
                check(!restoring) { "RESTORE_TURNS_UNREADABLE" }
            }
            true
        } catch (failure: Exception) {
            runtimeRecoveryReady.completeExceptionally(failure)
            Log.e(TAG, "Turn recovery failed; will retry at next start", failure)
            if (restoring) throw failure
            false
        }

    @Suppress("TooGenericExceptionCaught")
    private fun finishRecovery(
        container: AppContainer,
        synchronous: Boolean = false,
    ) {
        val action =
            Runnable {
                try {
                    com.hilex.app.goal
                        .GoalReminderReconciler(
                            container.storage,
                            com.hilex.app.goal.GoalReminderScheduler
                                .create(this),
                            SystemClock(),
                        ).reconcileAll()
                    // Install the scheduled request guard before opening any background admission.
                    container.scheduledAgents
                    runtimeRecoveryReady.complete(Unit)
                    com.hilex.app.scheduled.ScheduledAgentRecovery
                        .enqueue(this)
                    com.hilex.app.scheduled.ScheduledAgentRecovery
                        .periodic(this)
                } catch (t: Exception) {
                    runtimeRecoveryReady.completeExceptionally(t)
                    Log.e(TAG, "process recovery failed; will retry at next start", t)
                    if (synchronous) throw t
                }
            }
        if (synchronous) action.run() else Thread(action, RECOVERY_THREAD_NAME).start()
    }

    private companion object {
        const val TAG = "HelixRecovery"
        const val RECOVERY_THREAD_NAME = "helix-recovery"
    }
}
