package com.hilex.app.tool

import com.hilex.app.application.tools.BoundFileIdentity
import com.hilex.app.files.SharedStorageAccess
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.model.isReviewModeAdmitted
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.policy.SessionPermissionResolution
import com.hilex.core.policy.SessionPermissionResolver
import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDispatchRequest
import com.hilex.tools.framework.ToolOrigin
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
            com.hilex.app.provider.ProviderSetupTool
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
            com.hilex.tools.files.ReadTool
                .descriptor(),
            com.hilex.tools.files.GlobTool
                .descriptor(),
            com.hilex.tools.files.GrepTool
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

    @Test fun openReadsOneFileAndTextShareReadsNone() {
        val classifier = SessionToolEffectClassifier { "scope:ws:project" }
        val open = classifier.classify(request("""{"path":"scope:ws:project/a"}"""), DeviceFileTools.descriptor(true))
        assertEquals(setOf(OperationEffect.FILE_READ_WORKSPACE), open.footprint.effects)
        val text = classifier.classify(request("""{"text":"body"}"""), DeviceFileTools.descriptor(false))
        assertTrue(text.footprint.effects.isEmpty())
        assertEquals(setOf(OperationEffect.DEVICE_SYSTEM_MUTATION), text.footprint.undeterminedEffects)
    }

    @Test fun sessionCreationAndDeliveryRemainNormalMutations() {
        val registry =
            com.hilex.tools.framework
                .ToolRegistry()
        com.hilex.app.session.SessionCreationTool
            .register(registry) { error("classification only") }
        com.hilex.app.session.SessionDelegationTool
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
            com.hilex.app.chat.SessionToolDescriptors
                .descriptor("session_rename")
        assertEquals(
            setOf(OperationEffect.DEVICE_SYSTEM_MUTATION),
            classifier.classify(request("{}"), rename).footprint.effects,
        )
        assertFalse(rename.operationClass.isReviewModeAdmitted)
        val read =
            com.hilex.app.chat.SessionToolDescriptors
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
            com.hilex.app.settings.HelixSettingsApplyTool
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
            com.hilex.tools.android.AndroidOpenSettingsTool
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

    @Test fun imageReadApprovalFollowsSessionModeAndWorkspaceBoundary() {
        val classifier = SessionToolEffectClassifier { "scope:ws-1:project" }
        val imageTool =
            com.hilex.tools.files.ViewImageTool
                .descriptor()

        fun classify(path: String) =
            classifier.classify(request("""{"path":"$path"}""").copy(toolName = imageTool.name), imageTool)

        val inside = classify("scope:ws-1:project/chart.png")
        val outside = classify("scope:ws-1:project-other/photo.png")
        assertEquals(setOf(OperationEffect.FILE_READ_WORKSPACE), inside.footprint.effects)
        assertEquals(setOf(OperationEffect.FILE_READ_EXTERNAL), outside.footprint.effects)
        val trusted = SessionPermissionConfig.of(SessionPermissionMode.WORKSPACE_TRUSTED)
        val full = SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS)
        for (config in listOf(trusted, full)) {
            assertEquals(
                SessionPermissionResolution.AutoProceed,
                SessionPermissionResolver.resolve(config, inside.footprint, inside.rmCommandHit),
            )
        }
        assertEquals(
            SessionPermissionResolution.AutoProceed,
            SessionPermissionResolver.resolve(full, outside.footprint, outside.rmCommandHit),
        )
        val outsideTrusted = SessionPermissionResolver.resolve(trusted, outside.footprint, outside.rmCommandHit)
        assertTrue(outsideTrusted is SessionPermissionResolution.RequiresApproval)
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
            com.hilex.extensions.documents.DocumentTools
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
            com.hilex.extensions.documents.HtmlPdfTool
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
                    request("""{"path":"scope:other:secret.html"}"""),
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
            com.hilex.extensions.documents.OfficeTextTool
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
            com.hilex.extensions.documents.DocumentTools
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
            com.hilex.extensions.documents.DocumentTools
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
        com.hilex.app.memory.MemoryTools.reads.forEach { name ->
            assertEquals(
                setOf(OperationEffect.FILE_READ_EXTERNAL),
                classifier.classify(request("{}"), descriptor(name)).footprint.effects,
            )
        }
        com.hilex.app.memory.MemoryTools.writes.forEach { name ->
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

    @Test fun foregroundPermissionDoesNotGrantDetachedLaunch() {
        val descriptor = descriptor("bash", ToolOperationClass.CODE_EXECUTION)
        val otherEffects = OperationEffect.entries.filterNot { it == OperationEffect.BACKGROUND_COMMAND_EXECUTION }
        val config = SessionPermissionConfig.custom(otherEffects.associateWith { OperationRule.ALLOW })

        fun resolve(
            args: String,
            rules: SessionPermissionConfig = config,
        ): SessionPermissionResolution {
            val classified = bound.classify(request(args), descriptor)
            return SessionPermissionResolver.resolve(rules, classified.footprint, classified.rmCommandHit)
        }
        assertTrue(resolve("""{"script":"pwd"}""") is SessionPermissionResolution.AutoProceed)
        assertTrue(resolve("""{"script":"pwd","run_in_background":false}""") is SessionPermissionResolution.AutoProceed)
        val background = """{"script":"pwd","run_in_background":true}"""
        assertTrue(resolve(background) is SessionPermissionResolution.RequiresApproval)
        val deny =
            config.copy(
                rules =
                    config.rules + (OperationEffect.BACKGROUND_COMMAND_EXECUTION to OperationRule.DENY),
            )
        assertTrue(resolve(background, deny) is SessionPermissionResolution.Denied)
        assertTrue(
            resolve(
                background,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            ) is SessionPermissionResolution.AutoProceed,
        )
    }

    @Test fun detachedStartUsesShellEffectsWhileBoundCancelAddsNoNewArbitraryCommand() {
        val start =
            bound.classify(
                request("""{"script":"rm -rf /tmp/x","run_in_background":true,"leaseSeconds":300}"""),
                descriptor("bash", ToolOperationClass.CODE_EXECUTION),
            )
        assertEquals(
            setOf(OperationEffect.COMMAND_EXECUTION, OperationEffect.BACKGROUND_COMMAND_EXECUTION),
            start.footprint.effects,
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
                    requiredCapabilities = setOf(com.hilex.core.model.Capability.WEB_BROWSING),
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
                com.hilex.tools.android.WebSearchTool
                    .descriptor(),
            )
        assertEquals(setOf(OperationEffect.REMOTE_BUSINESS_MUTATION), c.footprint.undeterminedEffects)
        assertEquals(
            ToolOperationClass.NETWORK,
            com.hilex.tools.android.WebSearchTool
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
