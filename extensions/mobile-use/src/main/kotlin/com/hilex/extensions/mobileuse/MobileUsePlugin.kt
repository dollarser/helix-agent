package com.hilex.extensions.mobileuse

import android.content.Context
import com.hilex.core.policy.UserScope
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.PermissionCenterAutomationToolPort
import com.hilex.extensions.mobileuse.tools.AutomationTools
import com.hilex.extensions.mobileuse.tools.workflowReviewInstructions
import com.hilex.extensions.plugin.PluginManifest
import com.hilex.extensions.plugin.PluginManifestReader
import com.hilex.extensions.plugin.PluginSessionReferences
import com.hilex.tools.framework.ToolBinding
import com.hilex.tools.framework.ToolOrigin

/**
 * The first Helix host-native Agent Plugin runtime. It owns no planning/turn state: the existing
 * Automation permission center supplies Android facts/actions and every call still executes via
 * the ordinary Helix ToolDispatcher.
 */
@Suppress("TooManyFunctions") // Plugin contracts include read-only saved/backend facts alongside execution hooks.
class MobileUsePlugin(
    context: Context,
    images: com.hilex.tools.framework.ToolImagePublication,
    val permissionCenter: AutomationPermissionCenter,
    private val taskHost: com.hilex.extensions.plugin.PluginTaskHost? = null,
    private val overlayContext: (() -> Context?)? = null,
    private val callActive: (String, String) -> Boolean = { _, _ -> false },
    private val overlayLocales: () -> android.os.LocaleList = { context.resources.configuration.locales },
    private val enabled: () -> Boolean = { true },
) : PluginSessionReferences,
    com.hilex.extensions.plugin.PluginApprovalPresentation,
    com.hilex.extensions.plugin.PluginResponseReview {
    override fun reviewInstructions(
        sessionId: String,
        calls: List<com.hilex.extensions.plugin.PluginReviewCall>,
    ): com.hilex.extensions.plugin.PluginReviewOffer? =
        workflowReviewInstructions(permissionCenter.conversationGrant(sessionId)?.scope, calls)

    override val manifest: PluginManifest =
        context.assets.open(MANIFEST_ASSET).use { PluginManifestReader.parse(it.readBytes()) }

    override val skills =
        listOf(
            com.hilex.extensions.skills.SkillLoader().loadBuiltIn(
                context.assets
                    .open("plugins/mobile-use/skills/android-ui-task/SKILL.md")
                    .bufferedReader()
                    .use { it.readText() },
                "android-ui-task",
                listOf(
                    "references/android-ui-reference.md",
                    "references/vision-and-gestures.md",
                    "references/completion-and-display.md",
                    "references/workflow-memory.md",
                ).associateWith { path ->
                    context.assets
                        .open("plugins/mobile-use/skills/android-ui-task/$path")
                        .bufferedReader()
                        .use { it.readText() }
                },
            ),
        )

    override fun sessionReferences(sessionId: String): List<com.hilex.extensions.skills.SkillDocument> =
        try {
            MobileUseWorkflowStore.open(appContext.noBackupFilesDir).skills()
        } catch (_: java.io.IOException) {
            emptyList()
        } catch (_: java.nio.file.DirectoryIteratorException) {
            emptyList()
        }

    override val requiredInstructions =
        context.assets
            .open("plugins/mobile-use/required.md")
            .bufferedReader()
            .use { it.readText() }

    private val origin =
        ToolOrigin.PluginOrigin(
            pluginId = manifest.name,
            pluginVersion = manifest.version,
            runtimeId = requireNotNull(manifest.helixRuntimeId) { "Mobile Use manifest has no Helix runtime binding" },
        )
    private val devicePort =
        com.hilex.extensions.mobileuse.automation
            .PermissionCenterDevicePort(permissionCenter)
    private val automation = AutomationTools(PermissionCenterAutomationToolPort(permissionCenter), origin, devicePort)
    private val device =
        com.hilex.extensions.mobileuse.tools.AutomationDeviceTools(
            devicePort,
            PermissionCenterAutomationToolPort(permissionCenter),
            com.hilex.tools.framework.ToolImagePublication { call, png, scope ->
                com.hilex.extensions.mobileuse.automation.backend.mobileUseStageTiming("image_publication") {
                    images.publish(call, png, scope)
                }
            },
            origin,
        )

    private val appContext = context.applicationContext

    @Volatile private var presentationResource:
        com.hilex.extensions.plugin.NativeResource<
            com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentation,
        >? = null

    init {
        permissionCenter.backgroundCallActive = callActive
        require(manifest.name == PLUGIN_ID) { "unexpected Mobile Use plugin id: ${manifest.name}" }
        require(manifest.helixRuntimeId == RUNTIME_ID) { "unexpected Mobile Use runtime binding" }
    }

    @Suppress("TooGenericExceptionCaught") // Clean this initialization and rethrow the original failure.
    override fun openRegistration(): AutoCloseable? {
        val host = taskHost ?: return null
        check(presentationResource?.state in setOf(null, com.hilex.extensions.plugin.NativeResource.State.CLOSED)) {
            "MOBILE_USE_PRESENTATION_NOT_RELEASED"
        }
        val shared =
            MobileUseOverlay(appContext, host, surface = {
                overlayContext?.invoke()
                    ?: if (overlayContext == null) permissionCenter.accessibilityOverlayContext() else null
            }, locales = overlayLocales, enabled = enabled)
        val resource =
            com.hilex.extensions.plugin.NativeResource<
                com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentation,
            >(shared) { it.close() }
        try {
            val registration =
                com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentationFactory
                    .register(resource)
            presentationResource = resource
            return registration
        } catch (error: Throwable) {
            try {
                resource.close()
            } catch (cleanup: Throwable) {
                error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    override fun registrationError(): String? =
        if (taskHost == null || presentationResource?.state ==
            com.hilex.extensions.plugin.NativeResource.State.ACTIVE
        ) {
            null
        } else {
            "MOBILE_USE_PRESENTATION_${presentationResource?.state ?: "UNAVAILABLE"}"
        }

    override val dataOrigin = com.hilex.core.policy.DataOrigin.ACCESSIBILITY
    override val preferredTools =
        setOf(
            "mobile_apps",
            "mobile_launch",
            "mobile_screen",
            "mobile_find",
            "mobile_click",
            "mobile_set_text",
            "mobile_scroll",
            "mobile_system",
            "mobile_wait",
            "mobile_capture_series",
            "mobile_swipe",
            "mobile_gesture",
            "device_open_url",
        )

    override fun configurationError(): String? =
        MobileUseSelectionReadiness.error(permissionCenter.globalConfiguration() != null) {
            permissionCenter.preferredBackend(
                com.hilex.extensions.mobileuse.automation.AutomationDeviceOperation.SNAPSHOT,
            ) != null
        }

    override fun configurationSaved(): Boolean = permissionCenter.globalConfiguration() != null

    override fun runtimeTarget(): String? =
        permissionCenter
            .preferredBackend(
                com.hilex.extensions.mobileuse.automation.AutomationDeviceOperation.SNAPSHOT,
            )?.name

    override fun scopeFor(
        descriptor: com.hilex.tools.framework.ToolDescriptor,
        sessionId: String,
    ): UserScope? = dispatchScopeFor(descriptor, sessionId)

    override fun imageScope(sessionId: String): UserScope? =
        permissionCenter
            .conversationGrant(sessionId)
            ?.takeIf {
                it.shareScreens
            }?.scope

    override fun tools(): List<ToolBinding> =
        automation.descriptors().map { descriptor ->
            ToolBinding(descriptor, present(descriptor.name.value, automation.executor(descriptor.name.value)))
        } +
            device.descriptors().map { descriptor ->
                ToolBinding(descriptor, present(descriptor.name.value, device.executor(descriptor.name.value)))
            }

    private fun present(
        toolName: String,
        executor: com.hilex.tools.framework.ToolExecutor,
    ): com.hilex.tools.framework.ToolExecutor =
        if (taskHost == null) {
            executor
        } else {
            MobileUsePresentedExecutor(
                executor,
                { presentationResource?.borrow() },
                { call -> retainsMobileUseOverlay(toolName, call.args) },
                backgroundDisplay = permissionCenter::backgroundSelected,
            ) { call ->
                permissionCenter.admissionError(call)
            }
        }

    private val contracts by lazy { MobileUseToolContracts(tools().map { it.descriptor }) }

    override fun showApproval(task: com.hilex.extensions.plugin.PluginTaskIdentity) {
        presentationResource?.borrow()?.use { lease ->
            (lease.value as MobileUseOverlay).showApproval(task)
        }
    }

    fun backgroundConversation(
        sessionId: String?,
        open: com.hilex.extensions.plugin.PluginConversationReturn?,
    ) {
        presentationResource?.borrow()?.use { lease ->
            (lease.value as MobileUseOverlay).backgroundConversation(sessionId, open)
        }
    }

    fun isAvailable(): Boolean = enabled()

    fun owns(descriptor: com.hilex.tools.framework.ToolDescriptor?): Boolean = enabled() && contracts.owns(descriptor)

    fun dispatchScopeFor(
        descriptor: com.hilex.tools.framework.ToolDescriptor?,
        conversationId: String?,
    ): UserScope? = if (owns(descriptor)) scopeFor(descriptor?.name?.value, conversationId) else null

    fun scopeFor(
        toolName: String?,
        conversationId: String?,
    ): UserScope? =
        if (enabled() && contracts.containsName(toolName) && conversationId != null) {
            permissionCenter
                .conversationGrant(conversationId)
                ?.takeIf { grant ->
                    com.hilex.extensions.mobileuse.tools.AutomationEnablement.available(toolName) {
                        permissionCenter.supportsGrantCapability(grant, it)
                    }
                }?.scope
        } else {
            null
        }

    fun screenViews(sessionId: String): List<String> {
        val grant = permissionCenter.conversationGrant(sessionId) ?: return emptyList()
        return com.hilex.extensions.mobileuse.tools.AutomationEnablement.screenViews
            .filterValues {
                permissionCenter.supportsGrantCapability(grant, it)
            }.keys
            .toList()
    }

    companion object {
        const val PLUGIN_ID = "mobile-use"
        const val RUNTIME_ID = "mobile-use"
        const val MANIFEST_ASSET = "plugins/mobile-use/plugin.json"
    }
}
