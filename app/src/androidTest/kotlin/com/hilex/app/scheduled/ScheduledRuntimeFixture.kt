package com.hilex.app.scheduled

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.approval.SessionPermissionService
import com.hilex.app.approval.StorageApprovalBroker
import com.hilex.app.approval.StorageAuditSink
import com.hilex.app.composition.ConversationComposition
import com.hilex.app.infrastructure.agent.createRoomTurnEngine
import com.hilex.app.infrastructure.chat.AttachmentStagingSupport
import com.hilex.app.internal.InMemoryLineStore
import com.hilex.app.profile.ChannelSafetyProfileStore
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.provider.BuiltInModelCatalog
import com.hilex.app.provider.BuiltInModelRegistration
import com.hilex.app.provider.ProviderFactory
import com.hilex.app.provider.ProviderService
import com.hilex.app.provider.ProviderTestStatusStore
import com.hilex.app.tool.ToolPipeline
import com.hilex.core.agent.runtime.TurnEngine
import com.hilex.core.model.SystemClock
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.scheduled.ScheduledAgentRule
import com.hilex.core.storage.scheduled.ScheduledAgentStore
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.files.AttachmentImporter
import com.hilex.feature.files.SafImportPipeline
import com.hilex.feature.files.SafSourceOpener
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import com.hilex.tools.framework.TimeNowTool
import com.hilex.tools.framework.ToolDispatcher
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** All conversation/history/workspace/tool state is isolated. The sole optional network is builtin Qwen. */
internal class ScheduledRuntimeFixture(
    wire: WireClient? = null,
    accountIdentity: (() -> String)? = null,
    catalog: BuiltInModelCatalog? = null,
    private val capabilityCenter: com.hilex.core.policy.CapabilityCenter? = null,
    val databaseName: String = "scheduled-runtime-${UUID.randomUUID()}.db",
    private val retainStorage: Boolean = false,
    reopenExisting: Boolean = false,
    beforeModelWire: (suspend (String, com.hilex.core.model.ModelRequest) -> Unit)? = null,
) : AutoCloseable {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = databaseName
    private val ledgerName = "scheduled-ledger-$name"
    private val root = File(context.cacheDir, name).apply { mkdirs() }
    val storage = HelixStorage.open(context, name, File(root, "content"))
    val ledger = ScheduledAgentStore(context, ledgerName)
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val clock = SystemClock()

    @Volatile private var reviewingAt: Long? = null
    val engine =
        createRoomTurnEngine(storage, clock, ::newId)
    var afterTool: () -> Unit = {}
    val catalogRequests = CopyOnWriteArrayList<String>()
    val pipeline = pipeline()
    val providers: ProviderService
    val chat: ChatService
    val execution: RuntimeScheduledAgentExecution
    val service: ScheduledAgentService

    init {
        BuiltInModelRegistration.ensureRegistered(storage)
        // Only a supplied mock wire gets a synthetic account binding. The optional real-wire
        // path retains the signed-out default and must satisfy real account authorization.
        val status =
            if (wire == null) {
                ProviderTestStatusStore(InMemoryLineStore())
            } else {
                ProviderTestStatusStore(
                    InMemoryLineStore(),
                    accountIdentity = accountIdentity ?: { "synthetic-scheduled-account" },
                )
            }
        status.builtInCatalog.save(
            catalog ?: BuiltInModelCatalog(
                System.currentTimeMillis() - if (wire != null) BuiltInModelCatalog.SUCCESS_TTL else 0L,
                listOf(BuiltInModel.MODEL_ID),
                purposes = mapOf(BuiltInModel.MODEL_ID to setOf(com.hilex.provider.api.ModelPurpose.CHAT)),
            ),
        )
        if (wire != null) {
            check(status.builtInCatalog.accountAvailable()) { "Mock scheduled fixture requires its synthetic identity" }
            check(BuiltInModel.MODEL_ID in status.builtInCatalog.read().models) {
                "Mock catalog must be bound to the same synthetic identity"
            }
        }
        val factory =
            if (wire == null) {
                ProviderFactory({ error("No user credentials") }, ProviderFactory.defaultWire(), { error("No images") })
            } else {
                val modelWire = mockModelWire(wire, status.builtInCatalog.read().models)
                ProviderFactory(
                    { error("No user credentials") },
                    modelWire,
                    { error("No images") },
                    builtInWire = modelWire,
                )
            }
        providers = ProviderService(storage, factory, status, idGenerator = ::newId, scope = scope)
        listOf("bound", "foreground").forEach {
            if (reopenExisting) {
                checkNotNull(storage.sessions.find(it)) { "Missing owned recovery session: $it" }
                return@forEach
            }
            storage.sessions.create(
                it,
                "Synthetic $it",
                BuiltInModel.PROVIDER_ID,
                BuiltInModel.MODEL_ID,
                System.currentTimeMillis(),
            )
        }
        val staging =
            AttachmentStagingSupport(
                AttachmentImporter(
                    SafImportPipeline(ScopeRootResolver { root.toPath() }, SafSourceOpener { error("No attachments") }),
                ),
                "fixture",
                { error("No attachments") },
                { root.toPath().resolve(it.relativePath) },
            )
        val modelGuard = ScheduledModelRequestGuard()
        chat =
            ConversationComposition(
                storage,
                providers,
                ChannelSafetyProfileStore(com.hilex.core.model.SafetyProfile.STANDARD),
                toolPipeline = pipeline,
                idGenerator = ::newId,
                turnEngine = engine,
                scope = scope,
                attachmentStaging = staging,
                scheduledModelGuard =
                    if (beforeModelWire == null) {
                        modelGuard
                    } else {
                        ScheduledModelRequestGuard().apply {
                            install { turnId, callId, provider, request ->
                                modelGuard.verify(turnId, callId, provider, request)
                                beforeModelWire(turnId, request)
                            }
                        }
                    },
            ).also { it.start() }.chatService
        execution =
            RuntimeScheduledAgentExecution(
                storage,
                providers,
                chat.agentRuntime,
                modelGuard,
                chat::stopScheduledTurn,
                engine,
                pipeline,
                ledger,
            )
        service =
            ScheduledAgentService(ledger, execution, ScheduledFakeWake()) {
                reviewingAt ?: System.currentTimeMillis()
            }
        providers.refresh()
        com.hilex.app.test
            .discoverFixtureTool(pipeline, "bound", "time_now")
    }

    suspend fun ready() {
        withTimeout(15_000) {
            providers.rows.first { rows ->
                rows.any {
                    it.id == BuiltInModel.PROVIDER_ID &&
                        it.modelSelectable(BuiltInModel.MODEL_ID)
                }
            }
        }
        chat.openSession("foreground")
        withTimeout(10_000) { chat.screen.first { it.openSessionId == "foreground" } }
    }

    /** Metadata reads are separate HTTP exchanges and must not consume scripted inference responses. */
    private fun mockModelWire(
        delegate: WireClient,
        models: List<String>,
    ): WireClient =
        object : WireClient {
            override suspend fun open(request: WireRequest): WireResponse {
                if (request.method == "GET" && request.url == BuiltInModel.CATALOG_URL) {
                    check(request.body == null)
                    catalogRequests += request.url
                    val architecture = org.json.JSONObject().put("output_modalities", org.json.JSONArray().put("text"))
                    val data = org.json.JSONArray()
                    models.forEach { model ->
                        data.put(
                            org.json
                                .JSONObject()
                                .put("id", model)
                                .put("context_length", 32768)
                                .put("architecture", architecture),
                        )
                    }
                    val body =
                        org.json
                            .JSONObject()
                            .put("data", data)
                            .toString()
                            .toByteArray()
                    return WireResponse(
                        200,
                        mapOf("content-type" to listOf("application/json")),
                        com.hilex.app.chat
                            .SseBody(body),
                    )
                }
                check(
                    request.method == "POST" &&
                        request.url in setOf(BuiltInModel.GENERATION_URL, BuiltInModel.RESPONSES_URL),
                ) {
                    "Unexpected synthetic scheduled transport ${request.method} ${java.net.URI(request.url).path}"
                }
                return delegate.open(request)
            }
        }

    suspend fun execute(
        prompt: String,
        maxRuntimeMillis: Long = ScheduledRuntimeBudget.DEFAULT_MILLIS,
    ): com.hilex.core.storage.scheduled.ScheduledAttempt {
        ready()
        val reviewTime = System.currentTimeMillis()
        val due = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(reviewTime + 1), ZoneOffset.UTC)
        val draft =
            ScheduledAgentRule(
                newId(),
                "Synthetic runtime",
                prompt,
                "",
                "",
                "bound",
                due.toString(),
                "UTC",
                "ONCE",
                enabled = true,
            )
        reviewingAt = reviewTime
        try {
            service.save(service.prepare(draft, maxRuntimeMillis))
        } finally {
            reviewingAt = null
        }
        val rule = requireNotNull(ledger.dao.rule(draft.id))
        delay(maxOf(0, requireNotNull(rule.nextAt) - System.currentTimeMillis()) + 10)
        withTimeout(110_000) { service.fire(rule.id, rule.revision, requireNotNull(rule.nextAt)) }
        return ledger.dao
            .observeAttempts()
            .first()
            .single()
    }

    private fun pipeline(): ToolPipeline {
        val delegate = TimeNowTool.executor(clock)
        val registry =
            ToolRegistry().apply {
                register(
                    TimeNowTool.descriptor(),
                    object : com.hilex.tools.framework.ToolExecutor {
                        override fun execute(call: com.hilex.tools.framework.ExecutableToolCall) =
                            delegate.execute(call).also { afterTool() }
                    },
                )
            }
        val broker =
            StorageApprovalBroker(storage.approvals, clock, ::newId, cardSink = {
                _,
                _,
                ->
                error("Synthetic safe tools need no approval")
            })
        val audit = StorageAuditSink(storage)
        val workspace: (String) -> String? = { storage.sessions.find(it)?.directoryRef ?: "app" }
        val permissions =
            SessionPermissionService(storage.sessionPermissionConfigs, storage.toolAvailability, workspace)
        val dispatcher =
            ToolDispatcher(
                clock,
                registry,
                capabilityCenter ?: (context.applicationContext as HelixApplication).appContainer.capabilityCenter,
                com.hilex.core.policy
                    .PolicyEngine(clock),
                broker,
                audit,
                sessionPermissions = permissions,
                toolAvailability = permissions,
                effectClassifier =
                    com.hilex.app.tool
                        .SessionToolEffectClassifier(workspace),
            )
        return ToolPipeline(
            registry,
            dispatcher,
            broker,
            audit,
            ToolScheduler(clock, dispatcher, registry),
            disabledToolFilter = { session, descriptor ->
                val states =
                    permissions.statesFor(
                        descriptor.origin.canonicalOf(),
                        descriptor.name.value,
                        session,
                        null,
                    )
                com.hilex.core.policy
                    .effectiveAvailability(states.global, states.workspace, states.session) !=
                    com.hilex.core.model.ToolAvailabilityState.DISABLED
            },
        )
    }

    override fun close() {
        service.close()
        runBlocking { job.cancelAndJoin() }
        ledger.close()
        storage.close()
        if (!retainStorage) {
            context.deleteDatabase(name)
            context.deleteDatabase(ledgerName)
            root.deleteRecursively()
        }
    }

    private fun newId() = UUID.randomUUID().toString()
}
