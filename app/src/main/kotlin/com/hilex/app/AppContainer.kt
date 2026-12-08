package com.hilex.app

import com.hilex.app.a2a.A2aAppService
import com.hilex.app.approval.SessionPermissionEditService
import com.hilex.app.audit.CommandOutputSearch
import com.hilex.app.files.FileManagerService
import com.hilex.app.mcp.McpAppService
import com.hilex.app.privacy.PrivacyDeletionService
import com.hilex.app.profile.SafetyProfileStore
import com.hilex.app.provider.ProviderService
import com.hilex.app.runcontrol.RunControlStore
import com.hilex.app.tool.ToolPipeline
import com.hilex.core.agent.AgentRuntime
import com.hilex.core.policy.CapabilityCenter
import com.hilex.core.storage.HelixStorage
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.extensions.plugin.PluginRegistry
import com.hilex.extensions.skills.SkillImportService
import com.hilex.extensions.skills.SkillRepository
import com.hilex.feature.browser.BrowserController
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.files.SafGrantStore
import com.hilex.feature.files.SafTreeScopeService

/**
 * The app's own private workspace scope id (HXA-042); the only file scope wired yet. Internal
 * (not a companion constant) so the HXA-068 Advanced egress-rule UI — which must bind new rules
 * to the SAME scope the app's tools address — can reference it without duplicating the literal.
 */
internal const val APP_SCOPE_ID = "app"

/**
 * The app's manual DI container (M0 pattern; no framework). HXA-028 adds the
 * production provider/chat stack: one shared [HelixStorage] (recovery +
 * providers + sessions), the safety-profile store, and the two services the
 * UI talks to. HXA-032 adds the [CapabilityCenter]: live system-state
 * resolver plus the write-only `capability_grants` audit recorder. The UI
 * never sees DAOs, OkHttp or the Keystore directly (AGENTS.md; doc 02
 * section 16).
 */
interface AppContainer {
    val scheduledAgents: com.hilex.app.scheduled.ScheduledAgentService? get() = null
    val userQuestions: com.hilex.app.chat.UserQuestionService? get() = null
    val storageUsage: com.hilex.app.storage.StorageUsageService? get() = null
    val diagnosticReport: com.hilex.app.diagnostics.DiagnosticReportService? get() = null

    val projects: com.hilex.app.projects.ProjectService? get() = null

    val memory: com.hilex.app.memory.MemoryService? get() = null

    val manualTerminal: com.hilex.app.terminal.ManualTerminal?
        get() = null

    val executionOwnership: com.hilex.tools.framework.ExecutionOwnership?
        get() = null

    val shellRepository: ShellRepository

    val storage: HelixStorage

    val egressRules: com.hilex.app.egress.EgressRuleService
        get() =
            com.hilex.app.egress
                .EgressRuleService(storage.highSensitivityRules)

    val profileStore: SafetyProfileStore
    val lanScopeStore: com.hilex.app.network.LanScopeStore

    val runControlStore: RunControlStore

    val firstLaunch: FirstLaunchStore

    val providerService: ProviderService

    val toolExecution: com.hilex.app.application.tools.ToolExecution

    val sessionAccessService: com.hilex.app.session.SessionAccessService
    val sessionDelegationService: com.hilex.app.session.SessionDelegationService
    val sessionCreationService: com.hilex.app.session.SessionCreationService
    val chatService: ChatService

    val conversationDetails: com.hilex.app.infrastructure.conversation.ConversationWorkspaceDetails
    val conversationExperts: com.hilex.app.infrastructure.conversation.ConversationExperts
    val taskDashboard: com.hilex.app.chat.TaskDashboardProjection

    val toolVisionConsent: com.hilex.app.vision.ToolVisionConsent

    val sessionExport: com.hilex.app.export.SessionExportService?
        get() = null

    /**
     * The unified agent entry point (research doc section 34; HX2-01). Every producer (Chat /
     * Goal / Share / Voice / Widget / Channel) drives an agent turn ONLY through this — never the
     * model provider or the tool pipeline directly.
     */
    val agentRuntime: AgentRuntime

    /** Wave-1 durable lifecycle owner. UI still reaches turns through AgentRuntime/services. */
    val turnEngine: com.hilex.core.agent.runtime.TurnEngine?
        get() = null

    val capabilityCenter: CapabilityCenter

    /**
     * The tool pipeline (roadmap HXA-036): registered tool contracts + registry,
     * the dispatcher (doc 11 single entry point) and the storage-backed approval broker.
     * UI actions use conversation/application services, never the dispatcher or broker
     * directly (AGENTS: UI never touches the execution layer).
     */
    val toolPipeline: ToolPipeline

    /**
     * The session-authorization WRITE service (HXA-209 D, ADR-PERMISSIONS-001 section 5): the
     * settings UI operates through it — never the DAOs. Every change is a USER action that
     * appends an independent config-change audit event (mode, rule-set version, change time,
     * binding); a storage failure propagates, so a refused write is never audited or shown as
     * saved.
     */
    val sessionPermissionEdit: SessionPermissionEditService

    val toolEffectReviewService: com.hilex.app.review.ToolEffectReviewService?
        get() = null

    val pluginService: com.hilex.app.plugin.PluginService
        get() = error("Connector service is unavailable in this container")

    val mcpService: McpAppService
    val mcpOAuthCoordinator: com.hilex.app.mcp.oauth.McpOAuthCoordinator?
        get() = null

    val a2aService: A2aAppService

    val connectorInstallationService: com.hilex.app.plugin.PluginInstallationService?
        get() = null

    val skillInstallationService: com.hilex.app.skills.SkillInstallationService?
        get() = null

    val marketplaceService: com.hilex.app.marketplace.MarketplaceService?
        get() = null

    val skillAuthoringService: com.hilex.app.skills.SkillAuthoringService?
        get() = null

    val skillImportService: SkillImportService

    val skillRepository: SkillRepository

    /** App-scoped registry of installed/bundled Plugin identities and host-native tool contributions. */
    val pluginRegistry: PluginRegistry

    /** The audit log page's service (bounded, redacted records only). */
    val commandOutputSearch: CommandOutputSearch

    /** Explicit user-action privacy deletion; never exposed to the model Tool Registry. */
    val privacyDeletionService: PrivacyDeletionService

    /**
     * The SAF adapter bundle (HXA-044): persisted tree grants, the ContentResolver adapters and
     * the fail-closed import/export pipelines. The UI drives it; the model never sees a
     * `content://` URI from it (doc 10).
     */
    val featureFiles: FeatureFiles

    /**
     * The file-manager facade (HXA-046): the user-facing browse / sort / preview / mutate / trash /
     * share seam over the same [WorkspaceArtifactStore] the `files.*` tools use. The user drives it
     * directly (their own files — not a model ToolCall, so no per-call approval gate); the model
     * never sees it, and it resolves paths through the same containment-enforced scope boundary.
     */
    val fileManager: FileManagerService

    /**
     * The browser facade (HXA-060): the hardened WebView tab state, the URL-policy choke
     * point and the download queue. The UI binds to it; nothing else in the app touches
     * the WebView (AGENTS: WebView is owned by the browser feature).
     */
    val browser: BrowserController

    /**
     * The SAF tree scope service (HXA-057): persisted tree grants (the SAME [SafGrantStore] the
     * import/export bundle uses) + real-time re-verification (grant / provider identity / root
     * document / read-write mode). The file manager browses these scopes read-only; the model and
     * tools see only the model-opaque `scopeId` + relative path (doc 10: 模型只看到 scopeId).
     */
    val safTree: SafTreeScopeService
}
