package com.helix.runtime.cli.app

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.helix.core.model.ModelEvent
import com.helix.core.model.ModelRequest
import com.helix.runtime.cli.client.CliModelCatalog
import com.helix.runtime.cli.client.CliModelProvider
import java.io.Closeable

class CliRuntimeService : Service() {
    private lateinit var runner: CodexPayloadJobRunner
    private lateinit var networkForeground: SubscriptionNetworkForeground
    private val oauthTransport = lazy { OkHttpCodexOAuthTransport() }
    private val claudeTransport = lazy { OkHttpClaudeOAuthTransport() }
    private val grokTransport = lazy { OkHttpGrokDeviceTransport() }
    private val copilotTransport = lazy { OkHttpCopilotDeviceTransport() }

    override fun onCreate() {
        super.onCreate()
        AntigravityWireDiagnostic.sink = { android.util.Log.w("HelixAntigravity", "wire_${it.name}") }
        com.helix.core.policy.network.NativeNetwork
            .initialize(filesDir)
        clearModelEventSpool(java.io.File(cacheDir, "model-events"))
        networkForeground = SubscriptionNetworkForeground(this) { runner.close() }
        val secretStore = AndroidCliSecretStore(this)
        val executeModel: (
            ByteArray,
            SubscriptionCancellation,
            (List<ModelEvent>) -> Unit,
        ) -> CodexModelExecution = executeModel@{ bytes, stop, onEvents ->
            stop.checkActive()
            val envelope =
                com.helix.runtime.cli.client.CliModelRequestCodec
                    .decodeEnvelope(bytes)
            val request = envelope.request
            fixtureExecution(request, stop)?.let { return@executeModel it }
            stop.checkActive()
            networkForeground.begin()
            val vault = CliSubscriptionCredentialVault(secretStore, envelope.accountRevision)
            try {
                executeSubscription(envelope, stop, onEvents, vault)
            } catch (_: SubscriptionAccountChanged) {
                CodexModelExecution(
                    request.model,
                    listOf(ModelEvent.Error(com.helix.core.model.ModelErrorCode.AUTH, false)),
                )
            }
        }
        runner =
            CodexPayloadJobRunner(
                store = CodexPayloadJobStore(filesDir),
                execute = { bytes, stop -> executeModel(bytes, stop) {} },
                executeStreaming = executeModel,
            )
    }

    private fun executeSubscription(
        envelope: com.helix.runtime.cli.client.CliModelEnvelope,
        stop: SubscriptionCancellation,
        onEvents: (List<ModelEvent>) -> Unit,
        vault: CliSubscriptionCredentialVault,
    ): CodexModelExecution {
        val request = envelope.request
        val events = java.io.File(cacheDir, "model-events")
        return when (envelope.provider) {
            CliModelProvider.ANTIGRAVITY -> {
                stop.using(
                    AntigravitySubscriptionModel(
                        vault,
                        AntigravityReplayStore(
                            java.io.File(filesDir, "antigravity-replay"),
                            requireNotNull(envelope.replayOwner),
                        ),
                        envelope.images,
                        eventDirectory = events,
                    ),
                ) { it.run(request, onEvents) }
            }

            CliModelProvider.CLAUDE -> {
                val oauth = ClaudeLoginController(vault, claudeTransport.value)
                stop.using(ClaudeSubscriptionModel(vault, oauth::refresh)) { it.run(request) }
            }

            CliModelProvider.GROK -> {
                val oauth = GrokLoginController(vault, grokTransport.value)
                stop.using(GrokSubscriptionModel(vault, oauth::refresh)) { it.run(request) }
            }

            CliModelProvider.COPILOT -> {
                val oauth = CopilotLoginController(vault, copilotTransport.value)
                stop.using(CopilotSubscriptionModel(vault, oauth::refresh)) { it.run(request) }
            }

            CliModelProvider.CODEX -> {
                val oauth = CodexLoginController(vault, oauthTransport.value)
                stop.using(CodexSubscriptionModel(vault, oauth, images = envelope.images, eventDirectory = events)) {
                    it.run(request, onEvents)
                }
            }
        }
    }

    private fun fixtureExecution(
        request: ModelRequest,
        stop: SubscriptionCancellation,
    ): CodexModelExecution? =
        if (!BuildConfig.DEBUG) {
            null
        } else {
            when (request.model) {
                "helix-fixture" -> {
                    CodexModelExecution(
                        request.model,
                        listOf(ModelEvent.TextDelta("HELIX_OK"), ModelEvent.Usage(2, 1), ModelEvent.Completed("stop")),
                    )
                }

                "helix-fixture-wait" -> {
                    waitForFixtureCancellation(request.model, stop)
                }

                else -> {
                    null
                }
            }
        }

    private fun waitForFixtureCancellation(
        model: String,
        stop: SubscriptionCancellation,
    ): CodexModelExecution {
        val release = java.util.concurrent.CountDownLatch(1)
        val cancellation = Closeable { release.countDown() }
        stop.using(cancellation) { release.await(30, java.util.concurrent.TimeUnit.SECONDS) }
        return CodexModelExecution(model, listOf(ModelEvent.Completed("stop")))
    }

    override fun onBind(intent: Intent): IBinder =
        CliRuntimeServiceBinder(
            statusProvider = { CliEmbeddedBaseline.status(this) },
            callerVerifier = { uid -> CliCallerVerifier.verify(this, uid) },
            jobRunner = runner,
            accountProvider = CliSubscriptionCredentialVault(this)::publicAccount,
            replayMaintenance =
                CliReplayMaintenanceBinder(
                    AntigravityReplayMaintenance(java.io.File(filesDir, "antigravity-replay")),
                    runner,
                ),
            catalogProvider = ::subscriptionCatalog,
        )

    private fun subscriptionCatalog(provider: CliModelProvider): CliModelCatalog {
        val vault = CliSubscriptionCredentialVault(this)
        return when (provider) {
            CliModelProvider.CODEX -> {
                networkForeground.begin()
                CodexModelCatalog(
                    vault,
                    CodexLoginController(vault, oauthTransport.value),
                    codexClientSettings(this).current(),
                ).fetch()
            }

            CliModelProvider.ANTIGRAVITY -> {
                networkForeground.begin()
                AntigravitySubscriptionModel(
                    vault,
                    AntigravityReplayStore(java.io.File(filesDir, "antigravity-replay")),
                ).use { it.catalog() }
            }

            CliModelProvider.CLAUDE -> {
                networkForeground.begin()
                ClaudeModelCatalog(vault).use { it.fetch() }
            }

            CliModelProvider.COPILOT -> {
                networkForeground.begin()
                CopilotModelCatalog(vault).use { it.fetch() }
            }

            CliModelProvider.GROK -> {
                networkForeground.begin()
                val oauth = GrokLoginController(vault, grokTransport.value)
                GrokModelCatalog(vault, oauth::refresh).use { it.fetch() }
            }
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        networkForeground.handle(intent)
        return START_NOT_STICKY
    }

    override fun onUnbind(intent: Intent): Boolean {
        networkForeground.close()
        return false
    }

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        networkForeground.stop()
    }

    override fun onDestroy() {
        networkForeground.close()
        runner.close()
        if (oauthTransport.isInitialized()) oauthTransport.value.close()
        if (claudeTransport.isInitialized()) claudeTransport.value.close()
        if (grokTransport.isInitialized()) grokTransport.value.close()
        if (copilotTransport.isInitialized()) copilotTransport.value.close()
        super.onDestroy()
    }
}

private fun clearModelEventSpool(directory: java.io.File) {
    check(!directory.exists() || directory.deleteRecursively()) { "stale model event cleanup failed" }
}
