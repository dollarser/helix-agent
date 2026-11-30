package com.helix.app.tool

import com.helix.app.application.tools.BoundFileIdentity
import com.helix.app.files.SharedStorageAccess
import com.helix.core.model.AgentMode
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.OperationEffect
import com.helix.core.model.SafetyProfile
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.ToolName
import com.helix.core.model.ToolOperationClass
import com.helix.core.model.ToolVersion
import com.helix.core.model.isReviewModeAdmitted
import com.helix.core.policy.DataOrigin
import com.helix.core.policy.SessionPermissionConfig
import com.helix.core.policy.SessionPermissionResolution
import com.helix.core.policy.SessionPermissionResolver
import com.helix.core.workspace.FileScopePath
import com.helix.tools.framework.Idempotency
import com.helix.tools.framework.ToolDescriptor
import com.helix.tools.framework.ToolDispatchRequest
import com.helix.tools.framework.ToolOrigin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/**
 * HXA-209 B3 (ADR-PERMISSIONS-001 section 2 step 4, execution-domain matrix section 5): the
 * platform-side effect classification. Fail closed throughout — an unproven effect is
 * UNDETERMINED, an unparseable scope reference is EXTERNAL, and a remote tool name never proves
 * the absence of a remote write.
 */
class SessionToolEffectClassifierTest {
    @Test fun skillImportKeepsExternalReadAndInstallationEffectsSeparate() {
        val classifier = SessionToolEffectClassifier { "scope:ws:project" }
        for (name in listOf("skills_preview", "skills_install")) {
            val tool = descriptor(name)
            val local =
                classifier
                    .classify(
                        request("""{"path":"scope:ws:project/.agents/skills/demo"}"""),
                        tool,
                    ).footprint
            val external = classifier.classify(request("""{"path":"scope:other:demo"}"""), tool).footprint
            assertEquals(setOf(OperationEffect.FILE_READ_WORKSPACE), local.effects)
            assertEquals(setOf(OperationEffect.FILE_READ_EXTERNAL), external.effects)
            assertEquals(
                if (name == "skills_install") setOf(OperationEffect.DEVICE_SYSTEM_MUTATION) else emptySet(),
                external.undeterminedEffects,
            )
        }
    }

    @Test fun setupAndPermissionPromptsRequireDeviceAuthorization() {
        val classifier = SessionToolEffectClassifier { null }
        val provider =
            com.helix.app.provider.ProviderSetupTool
                .descriptor()
        for (tool in listOf(provider, DevicePermissionTool.descriptor())) {
            assertFalse(tool.operationClass.isReviewModeAdmitted)
            assertEquals(
                setOf(OperationEffect.DEVICE_SYSTEM_MUTATION),
                classifier.classify(request("{}"), tool).footprint.effects,
            )
        }
    }

    @Test fun permissionStatusIsAnIdempotentReadWithNoGatedEffects() {
        val tool = DevicePermissionStatusTool.descriptor()
        assertEquals(ToolOperationClass.READ_ONLY, tool.operationClass)
        assertTrue(tool.operationClass.isReviewModeAdmitted)
        assertEquals(Idempotency.IDEMPOTENT, tool.idempotency)
        val footprint = SessionToolEffectClassifier { null }.classify(request("{}"), tool).footprint
        assertTrue(footprint.effects.isEmpty())
        assertTrue(footprint.undeterminedEffects.isEmpty())
    }

    @Test fun directoryReadAndNativeSearchDoNotGrantExternalScope() {
        val classifier = SessionToolEffectClassifier { "scope:ws:project" }
        for (tool in listOf(
            com.helix.tools.files.ReadTool
                .descriptor(),
            com.helix.tools.files.GlobTool
                .descriptor(),
            com.helix.tools.files.GrepTool
                .descriptor(),
        )) {
            val local = classifier.classify(request("""{"path":"scope:ws:project/sub"}"""), tool)
            val external = classifier.classify(request("""{"path":"scope:other:project"}"""), tool)
            assertEquals(setOf(OperationEffect.FILE_READ_WORKSPACE), local.footprint.effects)
            assertEquals(setOf(OperationEffect.FILE_READ_EXTERNAL), external.footprint.effects)
        }
    }

    @Test fun deviceFileHandoffRetainsBothScopedReadsAndDeviceAuthorization() {
        val effects =
            SessionToolEffectClassifier { "scope:ws:project" }
                .classify(
                    request("""{"paths":["scope:ws:project/image.png","scope:other:report.pdf"]}"""),
                    DeviceFileTools.descriptor(false),
                ).footprint
        assertEquals(setOf(OperationEffect.FILE_READ_WORKSPACE, OperationEffect.FILE_READ_EXTERNAL), effects.effects)
        assertEquals(setOf(OperationEffect.DEVICE_SYSTEM_MUTATION), effects.undeterminedEffects)
        assertFalse(DeviceFileTools.descriptor(false).operationClass.isReviewModeAdmitted)
    }

    @Test fun sessionCreationAndDeliveryRemainNormalMutations() {
        val registry =
            com.helix.tools.framework
                .ToolRegistry()
        com.helix.app.session.SessionCreationTool
            .register(registry) { error("classification only") }
        com.helix.app.session.SessionDelegationTool
            .register(registry) { error("classification only") }
        val classifier = SessionToolEffectClassifier { "scope:ws:project" }
        for (name in listOf("session_create", "session_queue", "session_steer")) {
            val descriptor = requireNotNull(registry.resolveLatest(ToolName(name)))
            assertEquals(ToolOperationClass.LOCAL_MUTATION, descriptor.operationClass)
            assertFalse(descriptor.operationClass.isReviewModeAdmitted)
            assertEquals(
                setOf(OperationEffect.DEVICE_SYSTEM_MUTATION),
                classifier.classify(request("{}"), descriptor).footprint.effects,
            )
        }
    }

    @Test fun sessionRenameIsARealMutationWhileHistoryRemainsReadOnly() {
        val classifier = SessionToolEffectClassifier { "scope:ws:project" }
        val rename =
            com.helix.app.chat.SessionToolDescriptors
                .descriptor("session_rename")
        assertEquals(
            setOf(OperationEffect.DEVICE_SYSTEM_MUTATION),
            classifier.classify(request("{}"), rename).footprint.effects,
        )
        assertFalse(rename.operationClass.isReviewModeAdmitted)
        val read =
            com.helix.app.chat.SessionToolDescriptors
                .descriptor("session_read")
        assertTrue(
            classifier
                .classify(request("{}"), read)
                .footprint.effects
                .isEmpty(),
        )
        assertTrue(read.operationClass.isReviewModeAdmitted)
    }

    @Test fun settingsMutationCannotBorrowMetadataOrReadOnlyAdmission() {
        val tool =
            com.helix.app.settings.HelixSettingsApplyTool
                .descriptor()
        assertEquals(ToolOperationClass.LOCAL_MUTATION, tool.operationClass)
        val effects =
            SessionToolEffectClassifier { "scope:ws:project" }
                .classify(request("""{"mode":"ACT"}"""), tool)
        assertEquals(setOf(OperationEffect.DEVICE_SYSTEM_MUTATION), effects.footprint.effects)
        assertFalse(tool.operationClass.isReviewModeAdmitted)
    }

    @Test fun androidSettingsOpeningIsKnownDeviceSystemMutation() {
        val tool =
            com.helix.tools.android.AndroidOpenSettingsTool
                .descriptor()
        val classification =
            SessionToolEffectClassifier { "scope:ws:project" }
                .classify(
                    request("""{"action":"unknown_app_sources","packageName":"com.android.chrome"}"""),
                    tool,
                )
        assertEquals(setOf(OperationEffect.DEVICE_SYSTEM_MUTATION), classification.footprint.effects)
        assertTrue(classification.footprint.undeterminedEffects.isEmpty())
    }

    @Test fun imageReadingDoesNotBypassExternalFileClassification() {
        val classifier = SessionToolEffectClassifier { "scope:ws-1:project" }
        val imageTool =
            com.helix.tools.files.ViewImageTool
                .descriptor()
        assertEquals(
            setOf(OperationEffect.FILE_READ_WORKSPACE),
            classifier.classify(request("""{"path":"scope:ws-1:project/chart.png"}"""), imageTool).footprint.effects,
        )
        assertEquals(
            setOf(OperationEffect.FILE_READ_EXTERNAL),
            classifier.classify(request("""{"path":"scope:ws-1:private/photo.png"}"""), imageTool).footprint.effects,
        )
    }

    @Test fun documentReferencesResolveTheirOriginalSourceUnderTheCurrentSession() {
        val resolver =
            SessionToolEffectClassifier(
                sessionWorkspace = { "scope:ws:project" },
                documentSource = { session, ref ->
                    if (session == "s" &&
                        ref == "snapshot"
                    ) {
                        "scope:other:paper.docx"
                    } else {
                        null
                    }
                },
            )
        val tool =
            com.helix.extensions.documents.DocumentTools
                .descriptor("read")
        val bound = request("""{"documentRef":"snapshot"}""").copy(sessionId = "s")
        assertEquals(setOf(OperationEffect.FILE_READ_EXTERNAL), resolver.classify(bound, tool).footprint.effects)
        val expired = resolver.classify(bound.copy(sessionId = "other"), tool).footprint
        assertEquals(setOf(OperationEffect.FILE_READ_EXTERNAL), expired.undeterminedEffects)
        assertTrue(expired.effects.isEmpty())
    }

    @Test fun htmlPdfCreationRequiresBothTheExactDestinationMutationAndAnySourceRead() {
        val classifier = SessionToolEffectClassifier { "scope:app:output" }
        val tool =
            com.helix.extensions.documents.HtmlPdfTool
                .descriptor()
        assertEquals(ToolOperationClass.LOCAL_MUTATION, tool.operationClass)
        assertEquals(
            setOf(OperationEffect.FILE_MUTATION_WORKSPACE),
            classifier
                .classify(
                    request("""{"filename":"报告.pdf","html":"scope:other:not-a-path"}"""),
                    tool,
                ).footprint.effects,
        )
        assertEquals(
            setOf(OperationEffect.FILE_MUTATION_WORKSPACE, OperationEffect.FILE_READ_EXTERNAL),
            classifier
                .classify(
                    request("""{"filename":"report.pdf","path":"scope:other:secret.html"}"""),
                    tool,
                ).footprint.effects,
        )
        val external = SessionToolEffectClassifier { "scope:other:." }
        assertEquals(
            setOf(OperationEffect.FILE_MUTATION_EXTERNAL, OperationEffect.FILE_READ_WORKSPACE),
            external
                .classify(
                    request("""{"filename":"report.pdf","path":"scope:other:report.html"}"""),
                    tool,
                ).footprint.effects,
        )
    }

    @Test fun editingOfficeTextNeverBorrowsTheDestinationReadScope() {
        val classifier = SessionToolEffectClassifier { "scope:app:output" }
        val tool =
            com.helix.extensions.documents.OfficeTextTool
                .descriptor()
        val args = request("""{"filename":"copy.docx","path":"scope:other:paper.docx"}""")
        assertEquals(ToolOperationClass.LOCAL_MUTATION, tool.operationClass)
        assertEquals(
            setOf(OperationEffect.FILE_MUTATION_WORKSPACE, OperationEffect.FILE_READ_EXTERNAL),
            classifier.classify(args, tool).footprint.effects,
        )
    }

    @Test fun inPlaceOfficeEditReadsAndMutatesTheSameSourceAndFailsClosed() {
        val classifier = SessionToolEffectClassifier { "scope:ws:project" }
        val tool =
            com.helix.extensions.documents.DocumentTools
                .descriptor("edit")
        assertEquals(
            setOf(OperationEffect.FILE_READ_WORKSPACE, OperationEffect.FILE_MUTATION_WORKSPACE),
            classifier.classify(request("""{"path":"scope:ws:project/paper.docx"}"""), tool).footprint.effects,
        )
        val path = "scope:ws:project/paper.docx"
        assertEquals(
            setOf(OperationEffect.FILE_READ_WORKSPACE, OperationEffect.FILE_MUTATION_WORKSPACE),
            classifier.classify(request("""{"path":"$path","filename":"paper.docx"}"""), tool).footprint.effects,
        )
        assertEquals(
            setOf(OperationEffect.FILE_READ_WORKSPACE, OperationEffect.FILE_MUTATION_EXTERNAL),
            classifier.classify(request("""{"path":"$path","filename":"copy.docx"}"""), tool).footprint.effects,
        )
        for (path in listOf("scope:ws:sibling/paper.docx", "scope:app:output/copy.docx", "unbound.pptx")) {
            assertEquals(
                setOf(OperationEffect.FILE_READ_EXTERNAL, OperationEffect.FILE_MUTATION_EXTERNAL),
                classifier.classify(request("""{"path":"$path"}"""), tool).footprint.effects,
            )
        }
    }

    @Test fun pdfReadingUsesTheFrozenSourceAndNeverClaimsWorkspacePrivilegeForExternalFiles() {
        val classifier = SessionToolEffectClassifier { "scope:ws:project" }
        val tool =
            com.helix.extensions.documents.DocumentTools
                .descriptor("inspect")
        assertEquals(ToolOperationClass.READ_ONLY, tool.operationClass)
        assertEquals(
            setOf(OperationEffect.FILE_READ_WORKSPACE),
            classifier.classify(request("""{"path":"scope:ws:project/paper.pdf"}"""), tool).footprint.effects,
        )
        assertEquals(
            setOf(OperationEffect.FILE_READ_EXTERNAL),
            classifier.classify(request("""{"path":"scope:other:paper.pdf"}"""), tool).footprint.effects,
        )
    }

    @Test fun memoryNeverBorrowsWorkspaceOrMetadataPrivileges() {
        val classifier = SessionToolEffectClassifier { "scope:memory:global" }
        com.helix.app.memory.MemoryTools.reads.forEach { name ->
            assertEquals(
                setOf(OperationEffect.FILE_READ_EXTERNAL),
                classifier.classify(request("{}"), descriptor(name)).footprint.effects,
            )
        }
        com.helix.app.memory.MemoryTools.writes.forEach { name ->
            assertEquals(
                setOf(OperationEffect.FILE_MUTATION_EXTERNAL),
                classifier
                    .classify(
                        request("{}"),
                        descriptor(name, ToolOperationClass.LOCAL_MUTATION),
                    ).footprint.effects,
            )
        }
    }

    @Test fun workspaceApprovalTracksTheLiveVolumeAliasButNotSiblingsOrOtherVolumes() {
        val volume = SharedStorageAccess.volumeScope("removable-test")
        var available = true
        val identity =
            BoundFileIdentity { path ->
                when (path.scopeId) {
                    "ws" -> {
                        check(available)
                        FileScopePath(volume, "Projects/${path.relativePath}")
                    }

                    else -> {
                        path
                    }
                }
            }
        val classifier = SessionToolEffectClassifier(sessionWorkspace = { "scope:ws:demo" }, fileIdentity = identity)
        val config = SessionPermissionConfig.of(SessionPermissionMode.WORKSPACE_TRUSTED)

        fun approval(path: String): SessionPermissionResolution {
            val result = classifier.classify(request("""{"path":"$path"}"""), descriptor("edit"))
            return SessionPermissionResolver.resolve(config, result.footprint, result.rmCommandHit)
        }
        assertEquals(SessionPermissionResolution.AutoProceed, approval("scope:ws:demo/a"))
        assertEquals(SessionPermissionResolution.AutoProceed, approval("scope:$volume:Projects/demo/a"))
        val primary = SharedStorageAccess.SCOPE_ID
        val otherPaths = listOf("scope:$volume:Projects/demo2/a", "scope:$primary:Projects/demo/a")
        for (other in otherPaths) {
            assertTrue(approval(other) is SessionPermissionResolution.RequiresApproval)
        }
        available = false
        assertTrue(approval("scope:$volume:Projects/demo/a") is SessionPermissionResolution.RequiresApproval)
    }

    @Test fun subdirectoryBindingDoesNotTrustSiblingsOrTheWholeScope() {
        val classifier = SessionToolEffectClassifier { "scope:ws-1:project" }
        for (path in listOf("project/a.txt", "project", "project/sub/a.txt")) {
            assertEquals(
                setOf(OperationEffect.FILE_READ_WORKSPACE),
                classifier.classify(request("""{"path":"scope:ws-1:$path"}"""), descriptor("read")).footprint.effects,
            )
        }
        for (path in listOf("project-other/a.txt", "other/a.txt", ".")) {
            assertEquals(
                setOf(OperationEffect.FILE_READ_EXTERNAL),
                classifier.classify(request("""{"path":"scope:ws-1:$path"}"""), descriptor("read")).footprint.effects,
            )
        }
    }

    private val bound = SessionToolEffectClassifier { "ws-1" }
    private val unbound = SessionToolEffectClassifier { null }

    /** Everything the Shell lane cannot rule out on this device (it runs with full reach). */
    private val linuxUndetermined =
        setOf(
            OperationEffect.FILE_READ_WORKSPACE,
            OperationEffect.FILE_READ_EXTERNAL,
            OperationEffect.FILE_MUTATION_WORKSPACE,
            OperationEffect.FILE_MUTATION_EXTERNAL,
            OperationEffect.REMOTE_BUSINESS_MUTATION,
            OperationEffect.DEVICE_SYSTEM_MUTATION,
        )

    @Test fun nativeJavascriptCannotBorrowTheOfflineEffectFootprint() {
        val native =
            bound.classify(
                request("""{"access":"native","code":"return 1"}"""),
                descriptor("code_javascript_run", ToolOperationClass.CODE_EXECUTION),
            )
        assertEquals(setOf(OperationEffect.COMMAND_EXECUTION), native.footprint.effects)
        assertEquals(linuxUndetermined, native.footprint.undeterminedEffects)

        fun resolve(mode: SessionPermissionMode) =
            SessionPermissionResolver.resolve(SessionPermissionConfig.of(mode), native.footprint, native.rmCommandHit)
        assertTrue(resolve(SessionPermissionMode.APPROVAL_REQUIRED) is SessionPermissionResolution.RequiresApproval)
        assertTrue(resolve(SessionPermissionMode.READ_ONLY) is SessionPermissionResolution.Denied)
    }

    @Test
    fun theShellLaneDeterminesOnlyCommandExecutionAndFlagsRmRf() {
        val destructive =
            bound.classify(
                request("""{"script":"rm -rf /tmp/x"}"""),
                descriptor("bash", ToolOperationClass.CODE_EXECUTION),
            )
        assertEquals(setOf(OperationEffect.COMMAND_EXECUTION), destructive.footprint.effects)
        assertEquals(linuxUndetermined, destructive.footprint.undeterminedEffects)
        assertTrue(destructive.rmCommandHit)

        val plain =
            bound.classify(
                request("""{"script":"ls -la"}"""),
                descriptor("bash", ToolOperationClass.CODE_EXECUTION),
            )
        assertFalse(plain.rmCommandHit)
        assertEquals(setOf(OperationEffect.COMMAND_EXECUTION), plain.footprint.effects)
        assertEquals(linuxUndetermined, plain.footprint.undeterminedEffects)
    }

    @Test fun detachedStartUsesShellEffectsWhileBoundCancelAddsNoNewArbitraryCommand() {
        val start =
            bound.classify(
                request("""{"script":"rm -rf /tmp/x","leaseSeconds":300}"""),
                descriptor("code_linux_job_start", ToolOperationClass.CODE_EXECUTION),
            )
        assertTrue(start.rmCommandHit)
        assertEquals(linuxUndetermined, start.footprint.undeterminedEffects)
        val cancel = bound.classify(request(), descriptor("code_linux_job_cancel", ToolOperationClass.LOCAL_MUTATION))
        assertEquals(setOf(OperationEffect.COMMAND_EXECUTION), cancel.footprint.effects)
        assertTrue(cancel.footprint.undeterminedEffects.isEmpty())
    }

    @Test
    fun builtInPlanMetadataDoesNotInventDeviceMutation() {
        val result = bound.classify(request(), descriptor("plan_submit", ToolOperationClass.METADATA))
        assertTrue(result.footprint.effects.isEmpty())
        assertTrue(result.footprint.undeterminedEffects.isEmpty())
        assertFalse(result.rmCommandHit)
    }

    @Test
    fun quickJsIsSandboxedCommandExecutionOnly() {
        val c =
            bound.classify(request(), descriptor("code_javascript_run", ToolOperationClass.CODE_EXECUTION))
        assertEquals(setOf(OperationEffect.COMMAND_EXECUTION), c.footprint.effects)
        assertTrue(c.footprint.undeterminedEffects.isEmpty())
        assertFalse(c.rmCommandHit)
    }

    @Test
    fun remoteOriginsAreUndeterminedRemoteBusinessMutation() {
        val mcp =
            descriptor(
                "mcp_catalog_tool_1",
                ToolOperationClass.NETWORK,
                origin = ToolOrigin.McpOrigin("catalog", "2025-03-26", "a".repeat(64)),
            )
        val a2a =
            descriptor(
                "a2a_echo_skill",
                ToolOperationClass.NETWORK,
                origin =
                    ToolOrigin.A2aOrigin(
                        "agent-1",
                        "echo-skill",
                        "https://agent.example:443",
                        "JSONRPC",
                        "1.0",
                        "c".repeat(64),
                        "d".repeat(64),
                    ),
            )
        for (remote in listOf(mcp, a2a)) {
            val c = bound.classify(request(), remote)
            assertEquals(emptySet<OperationEffect>(), c.footprint.effects)
            assertEquals(setOf(OperationEffect.REMOTE_BUSINESS_MUTATION), c.footprint.undeterminedEffects)
        }
    }

    @Test
    fun fileReadsResolveAgainstTheBoundWorkspaceScope() {
        val inside = bound.classify(request("""{"path":"scope:ws-1:notes.md"}"""), descriptor("read"))
        assertEquals(setOf(OperationEffect.FILE_READ_WORKSPACE), inside.footprint.effects)
        assertTrue(inside.footprint.undeterminedEffects.isEmpty())

        val outside = bound.classify(request("""{"path":"scope:other-9:notes.md"}"""), descriptor("read"))
        assertEquals(setOf(OperationEffect.FILE_READ_EXTERNAL), outside.footprint.effects)
    }

    @Test
    fun unparseableScopeReferencesFailClosedToExternal() {
        for (reference in listOf("scope:!!!:x", "scope:noclose", "scope:ws-1")) {
            val c = bound.classify(request("""{"path":"$reference"}"""), descriptor("read"))
            assertEquals(setOf(OperationEffect.FILE_READ_EXTERNAL), c.footprint.effects)
        }
    }

    @Test
    fun aNullWorkspaceBindsEveryReferenceExternal() {
        val c = unbound.classify(request("""{"path":"scope:ws-1:notes.md"}"""), descriptor("read"))
        assertEquals(setOf(OperationEffect.FILE_READ_EXTERNAL), c.footprint.effects)
    }

    @Test
    fun fileMutationTargetsResolveAgainstTheBoundWorkspaceScope() {
        val inside = bound.classify(request("""{"path":"scope:ws-1:new.md"}"""), descriptor("write"))
        assertEquals(setOf(OperationEffect.FILE_MUTATION_WORKSPACE), inside.footprint.effects)

        val outside = bound.classify(request("""{"path":"scope:other-9:new.md"}"""), descriptor("write"))
        assertEquals(setOf(OperationEffect.FILE_MUTATION_EXTERNAL), outside.footprint.effects)
    }

    @Test
    fun copyReadsItsSourceAndMutatesItsDestination() {
        val c =
            bound.classify(
                request("""{"source":"scope:ws-1:a.md","destination":"scope:other-9:b.md"}"""),
                descriptor("files_copy"),
            )
        assertEquals(
            setOf(OperationEffect.FILE_READ_WORKSPACE, OperationEffect.FILE_MUTATION_EXTERNAL),
            c.footprint.effects,
        )
    }

    @Test
    fun moveAlsoMutatesItsSource() {
        val c =
            bound.classify(
                request("""{"source":"scope:ws-1:a.md","destination":"scope:other-9:b.md"}"""),
                descriptor("files_move"),
            )
        assertEquals(
            setOf(
                OperationEffect.FILE_READ_WORKSPACE,
                OperationEffect.FILE_MUTATION_WORKSPACE,
                OperationEffect.FILE_MUTATION_EXTERNAL,
            ),
            c.footprint.effects,
        )
    }

    @Test
    fun extractReadsItsArchiveAndMutatesItsDestination() {
        // 解压 (HXA-209 C4): the merged source/target read — the archive is READ where it sits,
        // the destination is MUTATED where it lands; the two scopes do not share an effect.
        val c =
            bound.classify(
                request("""{"source":"scope:ws-1:a.zip","destination":"scope:other-9:out"}"""),
                descriptor("files_extract"),
            )
        assertEquals(
            setOf(OperationEffect.FILE_READ_WORKSPACE, OperationEffect.FILE_MUTATION_EXTERNAL),
            c.footprint.effects,
        )
    }

    @Test
    fun archiveReadsItsSourceDirectoryAndMutatesItsArchive() {
        // 归档 (HXA-209 C4): same merged read — the source directory is read, the archive file
        // is a mutation in its own scope.
        val c =
            bound.classify(
                request("""{"source":"scope:ws-1:dir","destination":"scope:other-9:out.zip"}"""),
                descriptor("files_archive"),
            )
        assertEquals(
            setOf(OperationEffect.FILE_READ_WORKSPACE, OperationEffect.FILE_MUTATION_EXTERNAL),
            c.footprint.effects,
        )
    }

    @Test
    fun anUnrecognizedScopeReferencingArgumentOnAMutationToolIsAMutation() {
        val c =
            bound.classify(
                request("""{"archive":"scope:ws-1:a.zip","path":"scope:ws-1:out"}"""),
                descriptor("files_extract"),
            )
        assertEquals(setOf(OperationEffect.FILE_MUTATION_WORKSPACE), c.footprint.effects)
    }

    @Test
    fun readToolsWithoutScopeReferencesAreClean() {
        val c = bound.classify(request("""{"limit":10}"""), descriptor("time_now"))
        assertEquals(emptySet<OperationEffect>(), c.footprint.effects)
        assertTrue(c.footprint.undeterminedEffects.isEmpty())
    }

    @Test
    fun browserInteractionIsUndeterminedRemoteBusinessMutation() {
        val c =
            bound.classify(
                request(),
                descriptor("browser_click", ToolOperationClass.EXTERNAL_ACTION).copy(
                    requiredCapabilities = setOf(com.helix.core.model.Capability.WEB_BROWSING),
                ),
            )
        assertEquals(setOf(OperationEffect.REMOTE_BUSINESS_MUTATION), c.footprint.undeterminedEffects)
        assertTrue(c.footprint.effects.isEmpty())
    }

    @Test
    fun browserUploadIncludesSourceReadAndRemoteEffectsOnlyForTrustedOwner() {
        val tool =
            descriptor("browser_upload", ToolOperationClass.EXTERNAL_ACTION).copy(
                origin = ToolOrigin.PluginOrigin("browser", "1", "browser"),
            )
        for ((path, effect) in listOf(
            "scope:ws-1:file.txt" to OperationEffect.FILE_READ_WORKSPACE,
            "scope:other:file.txt" to OperationEffect.FILE_READ_EXTERNAL,
        )) {
            val footprint = bound.classify(request("""{"path":"$path"}"""), tool).footprint
            assertEquals(setOf(effect), footprint.effects)
            assertEquals(setOf(OperationEffect.REMOTE_BUSINESS_MUTATION), footprint.undeterminedEffects)
        }
        val foreign = tool.copy(origin = ToolOrigin.PluginOrigin("foreign", "1", "browser"))
        assertTrue(
            bound
                .classify(request("""{"path":"scope:ws-1:file.txt"}"""), foreign)
                .footprint.effects
                .isEmpty(),
        )
    }

    @Test
    fun httpFetchIsACleanNetworkRead() {
        for (name in listOf("http_fetch", "web_fetch")) {
            val c = bound.classify(request(), descriptor(name, ToolOperationClass.NETWORK))
            assertEquals(emptySet<OperationEffect>(), c.footprint.effects)
            assertTrue(c.footprint.undeterminedEffects.isEmpty())
        }
    }

    @Test
    fun webSearchQuotaConsumptionIsNotACleanRead() {
        val c =
            bound.classify(
                request(),
                com.helix.tools.android.WebSearchTool
                    .descriptor(),
            )
        assertEquals(setOf(OperationEffect.REMOTE_BUSINESS_MUTATION), c.footprint.undeterminedEffects)
        assertEquals(
            ToolOperationClass.NETWORK,
            com.helix.tools.android.WebSearchTool
                .descriptor()
                .operationClass,
        )
    }

    @Test
    fun otherNetworkToolsAreUndeterminedRemoteBusinessMutation() {
        val c = bound.classify(request(), descriptor("web_scrape", ToolOperationClass.NETWORK))
        assertEquals(setOf(OperationEffect.REMOTE_BUSINESS_MUTATION), c.footprint.undeterminedEffects)
    }

    @Test
    fun privilegedAndUnknownToolsAreUndeterminedDeviceSystemMutation() {
        for (name in listOf("android_clipboard_write", "device_screenshot")) {
            val c = bound.classify(request(), descriptor(name, ToolOperationClass.EXTERNAL_ACTION))
            assertEquals(setOf(OperationEffect.DEVICE_SYSTEM_MUTATION), c.footprint.undeterminedEffects)
            assertTrue(c.footprint.effects.isEmpty())
        }
    }

    @Test fun detachedCollectionCannotApplyFileMutations() {
        val tool = descriptor("code_linux_job_collect", ToolOperationClass.READ_ONLY)
        val result = bound.classify(request("""{"originalCallId":"original"}"""), tool)
        assertTrue(result.footprint.all.isEmpty())
    }

    private fun request(args: String = "{}"): ToolDispatchRequest =
        ToolDispatchRequest(
            toolCallId = "call-1",
            turnId = "turn-1",
            sessionId = "session-1",
            toolName = ToolName("x"),
            toolVersion = ToolVersion(1),
            args = Json.parseToJsonElement(args).jsonObject,
            mode = AgentMode.ACT,
            profile = SafetyProfile.STANDARD,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            dataOrigin = DataOrigin.WORKSPACE,
            scope = null,
            uiToken = "ui:card:1",
        )

    private fun descriptor(
        name: String,
        operationClass: ToolOperationClass = ToolOperationClass.READ_ONLY,
        origin: ToolOrigin = ToolOrigin.BuiltInOrigin,
    ): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(name),
            version = ToolVersion(1),
            description = "test tool",
            inputSchema = Json.parseToJsonElement("""{"type":"object"}""").jsonObject,
            outputSchema = Json.parseToJsonElement("""{"type":"object"}""").jsonObject,
            operationClass = operationClass,
            timeout = 30.seconds,
            maxOutputBytes = 1024,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = origin,
        )
}
