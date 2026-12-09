package com.hilex.app.vision

import com.hilex.app.ToolArtifactRegistrationSink
import com.hilex.app.provider.ArtifactVisionImageSource
import com.hilex.app.provider.ProviderService
import com.hilex.core.model.Clock
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.storage.HelixStorage
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.resolveFileScopePath
import com.hilex.tools.files.ViewImageTool
import com.hilex.tools.framework.ApprovalImageRecipient
import com.hilex.tools.framework.SessionPermissionDecisionAudit
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDispatchRequest
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import kotlinx.coroutines.runBlocking
import java.io.File

/** App composition for shared image preparation and final destination-bound materialization. */
internal class ToolVisionServices(
    private val storage: HelixStorage,
    private val workspace: WorkspaceArtifactStore,
    roots: ScopeRootResolver,
    private val scopeId: String,
    temporaryRoot: File,
    clock: Clock,
    private val providers: ProviderService,
    consent: () -> ToolVisionConsent,
) {
    private val visionCapabilities =
        VisionCapabilityResolver(
            capabilities = providers::capabilitiesFor,
            probe = providers::runCapabilityTest,
        )

    val imageSource =
        ArtifactVisionImageSource(storage.artifacts, workspace) { image, config ->
            BoundImageAccess(storage, consent()) { providerId, modelId ->
                runBlocking { visionCapabilities.available(providerId, modelId) }
            }.verify(image, config)
        }

    val artifactSink =
        ToolArtifactRegistrationSink(storage, workspace::openRead) { path ->
            resolveFileScopePath(path, roots).toFile()
        }

    val imagePublisher: com.hilex.tools.framework.ToolImagePublication by lazy {
        WorkspaceToolImagePublisher(
            workspace,
            artifactSink,
            scopeId,
            preparation,
            registerScreenImage = { call, image, scope, capturedHash ->
                consent().mobileScreens.register(call, image, scope, capturedHash)
            },
        ) { session, turn ->
            storage.turns.resolve(turn).sessionId == session
        }
    }

    /** Resolve the displayed recipient off the UI thread; in-flight turns retain their admitted model. */
    suspend fun screenTarget(
        sessionId: String?,
        turnId: String?,
    ): MobileUseScreenTarget? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val session = sessionId?.let(storage.sessions::find) ?: return@withContext null
            val turn = turnId?.let(storage.turns::find)?.takeIf { it.sessionId == session.id }
            val runtime = turn?.let { storage.turnRuntimeRecords.find(it.id) }
            val provider = runtime?.providerId ?: session.providerId ?: return@withContext null
            val model = runtime?.modelId ?: session.modelId ?: return@withContext null
            MobileUseScreenTarget(session.id, providers.storedConfig(provider), model)
        }

    @Suppress("ReturnCount", "TooGenericExceptionCaught", "SwallowedException")
    fun approvalRecipient(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
        permission: SessionPermissionDecisionAudit?,
    ): ApprovalImageRecipient? {
        if (!offersSnapshotApproval(descriptor, permission)) return null
        return try {
            val turn = storage.turns.find(request.turnId)?.takeIf { it.sessionId == request.sessionId } ?: return null
            val runtime = storage.turnRuntimeRecords.find(turn.id) ?: return null
            val config = runBlocking { providers.storedConfig(runtime.providerId) }
            val target = MobileUseScreenTarget(turn.sessionId, config, runtime.modelId)
            if (target.local) return null
            ApprovalImageRecipient(
                ToolVisionConsent.recipientHash(target.model, target.config),
                "${target.label} (${target.origin})",
                target.origin,
                target.config.residence().name,
            )
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // Missing destination evidence leaves this a file-read-only approval.
        }
    }

    fun registerTools(registry: com.hilex.tools.framework.ToolRegistry) {
        ViewImageTool
            .register(registry, preparation)
    }

    val preparation =
        ToolImagePreparer(
            storage,
            workspace,
            artifactSink,
            scopeId,
            temporaryRoot,
            clock,
            visionAvailable = { sessionId, turnId ->
                runBlocking {
                    val runtime = storage.turnRuntimeRecords.find(turnId)
                    val session = storage.sessions.resolve(sessionId)
                    val provider = runtime?.providerId ?: session.providerId
                    val model = runtime?.modelId ?: session.modelId
                    provider != null && model != null && visionCapabilities.available(provider, model)
                }
            },
            screenshotByteTarget = { sessionId, turnId ->
                val runtime = storage.turnRuntimeRecords.find(turnId)
                val session = storage.sessions.resolve(sessionId)
                com.hilex.app.provider.HilexLunaRequestContract.screenshotByteTarget(
                    runtime?.providerId ?: session.providerId,
                    runtime?.modelId ?: session.modelId,
                )
            },
            inheritScreenImage = {
                call,
                hash,
                type,
                image,
                ->
                consent().mobileScreens.inherit(call, hash, type, image)
            },
        )
}

internal fun offersSnapshotApproval(
    descriptor: ToolDescriptor,
    permission: SessionPermissionDecisionAudit?,
): Boolean {
    if (permission?.mode != SessionPermissionMode.WORKSPACE_TRUSTED.name) return false
    val builtinImage = descriptor.origin == ToolOrigin.BuiltInOrigin && descriptor.name.value == "view_image"
    val externalRead = permission.effects == listOf(OperationEffect.FILE_READ_EXTERNAL.name)
    return builtinImage && externalRead && permission.undeterminedEffects.isEmpty() &&
        permission.outcome == SessionPermissionDecisionAudit.OUTCOME_REQUIRES_APPROVAL
}
