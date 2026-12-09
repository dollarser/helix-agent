package com.hilex.app.backup

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.files.FileManagerService
import com.hilex.app.files.FileSource
import com.hilex.app.files.FileSourceKind
import com.hilex.app.knowledge.KnowledgeService
import com.hilex.app.language.AppLanguage
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.scheduled.ScheduledAgentScope
import com.hilex.app.search.WebSearchSettings
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SecretAlias
import com.hilex.core.model.input.ConversationReferenceKind
import com.hilex.core.model.input.ConversationReferenceManifest
import com.hilex.core.model.input.ConversationReferenceSnapshotInput
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.backup.AppBackupArchive
import com.hilex.core.storage.backup.AuxiliaryBackupRepository.TurnOwner
import com.hilex.core.storage.content.DocumentStorage
import com.hilex.core.storage.content.MediaStoreDocuments
import com.hilex.core.storage.knowledge.KnowledgeNote
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.core.storage.repository.ExpertDefinition
import com.hilex.core.storage.repository.ExpertProfile
import com.hilex.core.storage.repository.MessageAttachmentRepository
import com.hilex.core.storage.repository.ProviderConfigSpec
import com.hilex.core.storage.scheduled.ScheduledAgentRule
import com.hilex.core.storage.scheduled.ScheduledAgentStore
import com.hilex.core.storage.scheduled.ScheduledAttempt
import com.hilex.core.storage.scheduled.ScheduledOccurrence
import com.hilex.core.storage.scheduled.ScheduledRuleSnapshot
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.android.WebSearchProvider
import com.hilex.tools.framework.ExecutionOwnership
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Staging only, under a private synthetic Context. Never queues replacement of the daily profile. */
class AppBackupRestoreDeviceTest {
    @Test
    fun semanticConfigurationRestoresWithoutUploadConsentOrAccountBinding() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        require(base.packageName.endsWith(".asrvalidation"))
        val root = File(base.cacheDir, "semantic-backup-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val source = FixtureContext(base, File(root, "source"))
        val target = FixtureContext(base, File(root, "target"))
        try {
            check(
                source
                    .getSharedPreferences("knowledge-semantic", Context.MODE_PRIVATE)
                    .edit()
                    .putString("model", "synthetic-embedding")
                    .putString("query-prefix", "Synthetic query: ")
                    .putBoolean("enabled", true)
                    .putString("owner", "synthetic-account")
                    .putString("generation", "synthetic-generation")
                    .putStringSet("documents", setOf("private-doc"))
                    .commit(),
            )
            val snapshot = PortablePreferences.capture(source)
            val encoded = snapshot.toString()
            assertTrue(encoded.contains("synthetic-embedding"))
            assertFalse(encoded.contains("synthetic-account"))
            assertFalse(encoded.contains("synthetic-generation"))
            assertFalse(encoded.contains("private-doc"))
            PortablePreferences.stage(snapshot, File(root, "staging"))
            check(
                target
                    .getSharedPreferences("knowledge-semantic", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("enabled", true)
                    .putString("owner", "previous-account")
                    .commit(),
            )
            PortablePreferences.refreshLoaded(target, snapshot)
            val restored = target.getSharedPreferences("knowledge-semantic", Context.MODE_PRIVATE)
            assertEquals("synthetic-embedding", restored.getString("model", null))
            assertFalse(restored.getBoolean("enabled", false))
            assertFalse(restored.contains("owner"))
            assertFalse(restored.contains("documents"))
        } finally {
            source.cleanPreferences()
            target.cleanPreferences()
            safeDeleteBackupTree(root)
        }
    }

    @Suppress("LongMethod") // Isolated end-to-end fixture: source, staging, restart and durable effects.
    @Test
    fun completeLogicalProfileRebuildPreservesHistoryAndParksUncertainExecution(): Unit =
        runBlocking {
            withContext(Dispatchers.IO) {
                val base = InstrumentationRegistry.getInstrumentation().targetContext
                require(base.packageName.endsWith(".asrvalidation")) { "Isolated validation package required" }
                (base.applicationContext as com.hilex.app.HelixApplication).appContainer
                val root = File(base.cacheDir, "profile-fixture-${UUID.randomUUID()}").apply { check(mkdirs()) }
                val sourceContext = FixtureContext(base, File(root, "source"))
                val targetContext = FixtureContext(base, File(root, "target"))
                val source = HelixStorage.create(sourceContext)
                val documents = FixtureDocuments()
                val notes = KnowledgeStore(documents, FixtureDocuments())
                val knowledge = KnowledgeService(sourceContext, store = notes)
                val oldConsumerFlag = ProfileReplacement.consumersStarted
                val oldAttemptFlag = ProfileReplacement.restoreAttempted
                try {
                    AppLanguageStore.persistChoiceOnly(sourceContext, AppLanguage.ZH_CN)
                    source.providerConfigs.save(
                        ProviderConfigSpec(
                            "provider",
                            "Synthetic provider",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            "https://example.invalid/v1",
                            "synthetic-chat",
                            "{}",
                            "synthetic-key",
                            "{}",
                        ),
                    )
                    source.secrets.put(SecretAlias("synthetic-key"), "FAKE_KEY_NOT_A_REAL_CREDENTIAL")
                    source.secrets.put(SecretAlias("helix-account-session"), "FAKE_ACCOUNT_SESSION_NOT_A_LOGIN")
                    source.sessions.create("session", "Synthetic chat", "provider", "synthetic-chat", 1)
                    source.turns.start("turn", "session", 1, ScheduledAttempt.REQUEST_PREFIX + "linked")
                    source.modelCalls.append("failed-attempt", "turn", "{}", "FAILED")
                    source.modelCalls.recordFailure("failed-attempt", "turn", """{"code":"PROTOCOL"}""")
                    source.modelCalls.append("model-call", "turn", "{}", "RUNNING")
                    source.modelCalls.markSummary("model-call")
                    source.modelCalls.recordBudgetRequest("model-call", "{}")
                    source.messages.append("message", "session", "turn", "USER", "TEXT", "SYNTHETIC_BACKUP_BODY")
                    source.toolCalls.append("running", "turn", "external-running", "write", "1", "{}", "RUNNING")
                    source.toolCalls.append("pending", "turn", "external-pending", "write", "1", "{}", "PENDING")
                    source.toolCalls.recordDispatch("session", "turn", "running", "write", "1", true, "{}", false)
                    source.recordScriptParent("session", "turn", "external-pending", "external-running", "write", false)
                    source.experts.save(
                        ExpertDefinition(ExpertProfile("expert", "Synthetic expert", "Use selected sources")),
                    )
                    notes.saveNote(KnowledgeNote("note", "Synthetic note", "# Preserved note", 1, 1))
                    val memory = File(sourceContext.filesDir, "memory/global/MEMORY.md")
                    check(requireNotNull(memory.parentFile).mkdirs())
                    memory.writeText("Synthetic preference")
                    val roots =
                        ScopeRootResolver { scope ->
                            if (scope == "app") {
                                File(sourceContext.filesDir, "workspaces/app").toPath()
                            } else {
                                source.workspaces.managedDirectory(scope)
                            }
                        }
                    val workspace = WorkspaceArtifactStore(roots).also { it.ensureLayout("app") }
                    val userFiles = roots.resolveRoot("app").toFile()
                    check(File(userFiles, "cache/nested/empty").mkdirs())
                    File(userFiles, "cache/keep.txt").writeText("workspace cache content")
                    check(File(userFiles, "cache/share").mkdir())
                    File(userFiles, "cache/share/generated.txt").writeText("generated share copy")
                    check(File(userFiles, "another-empty").mkdir())
                    addReferenceFixtures(source, roots)
                    addUnavailableRule(sourceContext)
                    val manager =
                        FileManagerService(workspace, roots, "app", workspaceSources = {
                            source.workspaces.list().map {
                                FileSource(
                                    it.id,
                                    "Synthetic workspace",
                                    FileSourceKind.WORKSPACE,
                                    true,
                                )
                            }
                        })
                    val sourceSearch = WebSearchSettings.create(sourceContext, source.secrets)
                    sourceSearch.saveNativeOpenAi(true)
                    sourceSearch.save(false, "FAKE_KEY_TAVILY", WebSearchProvider.TAVILY)
                    sourceSearch.save(true, "FAKE_KEY_DEEPSEEK", WebSearchProvider.DEEPSEEK)
                    val capture = AppBackupCapture(sourceContext, source, manager, knowledge)
                    assertSearchConfigOnly(capture, base, root, source)
                    source.workspaces.setRecoveryTime("session", 123L)
                    val stage = File(root, "capture").apply { check(mkdirs()) }
                    val captured =
                        capture.prepare(
                            stage,
                            AppBackupSelection(library = true, workspaces = true, credentials = true),
                            "synthetic-passphrase".toCharArray(),
                        ) {}
                    captured.use {
                        val archive = File(root, "profile.zip")
                        archive.outputStream().use { AppBackupArchive().write(captured.archiveFiles, it) {} }
                        assertTrue(captured.archiveFiles.containsKey("credentials.enc"))
                        assertFalse(
                            captured.archiveFiles
                                .getValue("state.json")
                                .readText()
                                .contains("FAKE_KEY"),
                        )
                        val publicTarget = FixtureDocuments()
                        val coordinator = ProfileRestoreCoordinator(targetContext) { publicTarget }
                        val restoreStage = coordinator.stageDirectory()
                        val prepared =
                            archive.inputStream().use {
                                AppBackupRestore(targetContext).prepare(
                                    it,
                                    restoreStage,
                                    true,
                                    "synthetic-passphrase".toCharArray(),
                                ) {}
                            }
                        prepared.use {
                            assertEquals(
                                "Synthetic preference",
                                File(requireNotNull(prepared.roots["files/memory"]), "global/MEMORY.md").readText(),
                            )
                            assertTrue(prepared.library.isNotEmpty())
                            assertTrue(prepared.restoresCredentials)
                            val restored =
                                HelixStorage.open(
                                    targetContext,
                                    requireNotNull(prepared.roots["databases/helix.db"]).absolutePath,
                                    requireNotNull(prepared.roots["files/helix-content"]),
                                )
                            try {
                                assertEquals("Synthetic chat", restored.sessions.resolve("session").title)
                                assertEquals(
                                    "SYNTHETIC_BACKUP_BODY",
                                    restored.messages.readContent(restored.messages.resolve("message")),
                                )
                                assertEquals(
                                    "Synthetic expert",
                                    restored.experts
                                        .find("expert")
                                        ?.profile
                                        ?.displayName,
                                )
                                assertEquals("NEEDS_REVIEW", restored.turns.resolve("turn").state)
                                val running = restored.toolCalls.resolve("running")
                                assertEquals("NEEDS_REVIEW", running.state)
                                assertEquals(true, running.executionStarted)
                                assertEquals(null, running.jobObservation)
                                assertEquals("running", restored.scriptParentId("turn", "external-pending"))
                                assertEquals("CANCELLED", restored.toolCalls.resolve("pending").state)
                                assertEquals("UNKNOWN", restored.toolResults.byToolCall("running")?.status)
                                assertEquals("CANCELLED", restored.toolResults.byToolCall("pending")?.status)
                            } finally {
                                restored.close()
                            }
                            val previous = HelixStorage.create(targetContext)
                            previous.sessions.create("old", "Previous profile", null, null, 1)
                            previous.secrets.put(SecretAlias("helix-account-session"), "OLD_FAKE_ACCOUNT_NOT_A_LOGIN")
                            val ownership = idleOwnership()
                            try {
                                coordinator.queue(prepared, previous, ownership)
                                assertSecondPreviewRejected(coordinator, previous, ownership, prepared)
                            } finally {
                                previous.close()
                            }
                            ProfileReplacement.consumersStarted = false
                            coordinator.recoverBeforeConsumers()
                            assertEquals(AppLanguage.ZH_CN, AppLanguageStore.stored(targetContext))
                            val actual = HelixStorage.create(targetContext)
                            try {
                                assertEquals("Synthetic chat", actual.sessions.resolve("session").title)
                                val failed = actual.modelCalls.resolve("failed-attempt")
                                assertEquals("""{"code":"PROTOCOL"}""", failed.failureFacts)
                                val call = actual.modelCalls.resolve("model-call")
                                assertEquals("INTERRUPTED", call.state)
                                assertTrue(call.summaryRequest)
                                assertEquals("{}", call.budgetRequest)
                                assertTrue(requireNotNull(call.settledAt) >= call.createdAt)
                                val clone =
                                    File(targetContext.filesDir, "workspaces/app")
                                        .listFiles()!!
                                        .single { it.name.startsWith("restored-") }
                                        .resolve("workspace")
                                assertEquals("workspace cache content", File(clone, "cache/keep.txt").readText())
                                for (path in listOf("cache/nested/empty", "another-empty")) {
                                    assertTrue(File(clone, path).listFiles()?.isEmpty() == true)
                                }
                                assertFalse(File(clone, ".helix").exists())
                                assertFalse(File(clone, "cache/share").exists())
                                assertReferenceFixtures(actual, targetContext)
                                assertUnavailableRule(targetContext)
                                val alias = requireNotNull(actual.providerConfigs.resolve("provider").secretAlias)
                                assertEquals("FAKE_KEY_NOT_A_REAL_CREDENTIAL", actual.secrets.get(SecretAlias(alias)))
                                val search = WebSearchSettings.create(targetContext, actual.secrets)
                                assertFalse(search.nativeOpenAiEnabled)
                                assertEquals(WebSearchProvider.DEEPSEEK, search.provider)
                                assertEquals("FAKE_KEY_DEEPSEEK", search.configuredSearch()?.key)
                                search.save(true, "", WebSearchProvider.TAVILY)
                                assertEquals("FAKE_KEY_TAVILY", search.configuredSearch()?.key)
                                assertFalse(actual.secrets.contains(SecretAlias("web-search.tavily")))
                                assertEquals(sourceSearch.backupKeys(), search.backupKeys())
                                assertFalse(actual.secrets.contains(SecretAlias("helix-account-session")))
                                assertEquals(null, actual.sessions.find("old"))
                                val binding = requireNotNull(actual.workspaces.binding("session"))
                                assertEquals(null, binding.recoveredAt)
                                assertTrue(
                                    actual.workspaces
                                        .managedDirectory(binding.workspaceId)
                                        .toFile()
                                        .isDirectory,
                                )
                                assertEquals(1, publicTarget.list("notes").size)
                            } finally {
                                actual.close()
                            }
                            coordinator.completeAfterConsumers()
                            assertFalse(ProfileReplacement.pending(targetContext))
                        }
                    }
                } finally {
                    knowledge.close()
                    source.close()
                    sourceContext.cleanPreferences()
                    targetContext.cleanPreferences()
                    ProfileReplacement.consumersStarted = oldConsumerFlag
                    ProfileReplacement.restoreAttempted = oldAttemptFlag
                    safeDeleteBackupTree(root)
                }
            }
        }

    private suspend fun assertSearchConfigOnly(
        capture: AppBackupCapture,
        context: Context,
        root: File,
        source: HelixStorage,
    ) {
        val ref = source.workspaces.defaultDirectory("session", 1)
        val workspaceId =
            com.hilex.core.workspace.FileScopePath
                .fromModelReference(ref)
                .scopeId
        val workspace = source.workspaces.managedDirectory(workspaceId).toFile()
        val directory = File(root, "config-capture").apply { check(mkdirs()) }
        val archive = File(root, "config-only.zip")
        val siblings = List(501) { File(workspace, "000-synthetic-$it").apply { check(createNewFile()) } }
        val instructions = File(workspace, "HELIX.md").apply { writeText("Synthetic root instructions") }
        capture.prepare(directory, AppBackupSelection(), charArrayOf()) {}.use { captured ->
            val blob = "blobs/${DocumentStorage.hash(instructions.readBytes())}"
            assertEquals(instructions.readText(), captured.archiveFiles.getValue(blob).readText())
            assertFalse("credentials.enc" in captured.archiveFiles)
            assertFalse(
                captured.archiveFiles
                    .getValue("state.json")
                    .readText()
                    .contains("FAKE_KEY"),
            )
            archive.outputStream().use { AppBackupArchive().write(captured.archiveFiles, it) {} }
        }
        siblings.forEach { check(it.delete()) }
        val target = FixtureContext(context, File(root, "config-target"))
        try {
            val coordinator = ProfileRestoreCoordinator(target) { FixtureDocuments() }
            val prepared =
                archive.inputStream().use { input ->
                    AppBackupRestore(target).prepare(input, coordinator.stageDirectory(), false, charArrayOf()) {}
                }
            prepared.use {
                val previous = HelixStorage.create(target)
                try {
                    WebSearchSettings.create(target, previous.secrets).save(true, "FAKE_PREVIOUS_KEY")
                    coordinator.queue(prepared, previous, idleOwnership())
                } finally {
                    previous.close()
                }
                ProfileReplacement.consumersStarted = false
                coordinator.recoverBeforeConsumers()
                val actual = HelixStorage.create(target)
                try {
                    val search = WebSearchSettings.create(target, actual.secrets)
                    assertEquals(WebSearchProvider.DEEPSEEK, search.provider)
                    assertTrue(search.enabled)
                    assertFalse(WebSearchProvider.entries.any { search.hasKey(it) })
                    assertEquals(null, search.configuredSearch())
                } finally {
                    actual.close()
                }
                coordinator.completeAfterConsumers()
            }
        } finally {
            target.cleanPreferences()
        }
    }

    private fun idleOwnership() =
        ExecutionOwnership(
            object : ExecutionOwnership.Store {
                override fun owners() = emptySet<ExecutionOwnership.Owner>()

                override fun update(
                    expected: Set<ExecutionOwnership.Owner>,
                    replacement: Set<ExecutionOwnership.Owner>,
                ) = false
            },
        )

    private fun assertSecondPreviewRejected(
        coordinator: ProfileRestoreCoordinator,
        storage: HelixStorage,
        ownership: ExecutionOwnership,
        active: PreparedProfileRestore,
    ) {
        val stage = coordinator.stageDirectory()
        PreparedProfileRestore(
            stage,
            emptyMap(),
            active.state,
            active.preferences,
            emptyList(),
            emptyMap(),
            false,
        ).use {
            val failure =
                org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                    coordinator.queue(it, storage, ownership)
                }
            assertEquals("RESTORE_ALREADY_PENDING", failure.message)
        }
        assertFalse(stage.exists())
        assertTrue(active.directory.isDirectory)
    }

    @Test fun changedStageFailsAndReclaimsRolledBackFiles() =
        recoveryFixture { fixture ->
            fixture.transaction().queue(mapOf("files/native-hosts.txt" to fixture.replacement))
            fixture.pointer("QUEUED")
            fixture.replacement.appendText("changed after preview")
            val failure =
                org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                    fixture.coordinator.recoverBeforeConsumers()
                }
            assertEquals("RESTORE_STAGE_CHANGED", failure.message)
            fixture.assertOriginalRestored()
        }

    @Test fun interruptedReplacementRollsBackBeforeAnyConsumerOpens() =
        recoveryFixture { fixture ->
            val transaction =
                fixture.transaction { phase, _ ->
                    if (phase == "after-original") throw SimulatedProcessDeath()
                }
            transaction.queue(mapOf("files/native-hosts.txt" to fixture.replacement))
            fixture.pointer("APPLYING")
            org.junit.Assert.assertThrows(SimulatedProcessDeath::class.java) { transaction.recover() }
            var consumers = 0
            val initialization =
                com.hilex.app.AppInitialization(
                    factory = {
                        consumers++
                        Any()
                    },
                    preflight = {
                        fixture.coordinator.recoverBeforeConsumers()
                    },
                    failureState = { com.hilex.app.AppStartupState.RestoreFailed },
                )
            val failure = runCatching { initialization.await() }.exceptionOrNull()
            assertEquals("RESTORE_INTERRUPTED_ROLLED_BACK", failure?.message)
            assertEquals(0, consumers)
            assertEquals(com.hilex.app.AppStartupState.RestoreFailed, initialization.state.value)
            fixture.assertOriginalRestored()
        }

    @Test fun failedConsumerRetainsRollbackRootsUntilTheNextRecovery() =
        recoveryFixture { fixture ->
            fixture.transaction().queue(mapOf("files/native-hosts.txt" to fixture.replacement))
            fixture.pointer("QUEUED")
            fixture.coordinator.recoverBeforeConsumers()
            assertEquals("replacement", fixture.original.readText())
            val initialization =
                com.hilex.app.AppInitialization<Any>(
                    factory = { throw java.io.IOException("Synthetic consumer failure") },
                    preflight = {
                        fixture.coordinator.recoverBeforeConsumers()
                    },
                    onReady = { fixture.coordinator.completeAfterConsumers() },
                    onFailure = { fixture.coordinator.markConsumerFailure() },
                    failureState = { com.hilex.app.AppStartupState.RestoreFailed },
                )
            assertTrue(runCatching { initialization.await() }.isFailure)
            assertEquals(com.hilex.app.AppStartupState.RestoreFailed, initialization.state.value)
            assertTrue(ProfileReplacement.pending(fixture.context))
            assertTrue(File(fixture.stage, "old-0").exists())
            val restarted = ProfileRestoreCoordinator(fixture.context) { FixtureDocuments() }
            val failure =
                org.junit.Assert.assertThrows(
                    IllegalStateException::class.java,
                ) { restarted.recoverBeforeConsumers() }
            assertEquals("RESTORE_FAILED_ROLLED_BACK", failure.message)
            fixture.assertOriginalRestored()
        }

    @Test fun incompatibleRestoredDatabaseKeepsRecoveryMaterialAndBlocksConsumers() =
        recoveryFixture { fixture ->
            fixture.replacement.delete()
            val database = File(fixture.stage, "database.db")
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(database, null).use {
                it.execSQL("CREATE TABLE synthetic_old_data (value TEXT)")
                it.version = 9
            }
            fixture.transaction().queue(mapOf("databases/helix.db" to database))
            fixture.pointer("QUEUED")
            var consumers = 0
            val initialization =
                com.hilex.app.AppInitialization(
                    factory = {
                        consumers++
                        Any()
                    },
                    preflight = {
                        fixture.coordinator.recoverBeforeConsumers()
                        HelixStorage.requireCurrentPreview(fixture.context)
                    },
                    onReady = { fixture.coordinator.completeAfterConsumers() },
                )
            assertTrue(runCatching { initialization.await() }.isFailure)
            assertTrue(initialization.state.value is com.hilex.app.AppStartupState.ResetRequired)
            assertEquals(0, consumers)
            assertTrue(ProfileReplacement.pending(fixture.context))
            assertEquals("COMMITTED", fixture.transaction().phase())
            assertTrue(fixture.stage.exists())
            // Exiting without confirming leaves both the restored database and recovery pointer intact.
            assertTrue(fixture.context.getDatabasePath("helix.db").exists())
        }

    @Test fun mediaStoreRollbackRetainsUnrelatedDocument() =
        recoveryFixture { fixture ->
            val documents = MediaStoreDocuments(fixture.context, "rollback-${UUID.randomUUID()}")
            val existing = documents.save("notes", "existing.txt", byteArrayOf(1), mimeType = "text/plain")
            try {
                val journal = File(fixture.stage, "public-publications.json")
                val publication = RestoreLibraryDocuments(documents, journal)
                val saved = publication.save("notes", "restored.md", byteArrayOf(2), mimeType = "text/plain")
                assertTrue(DocumentStorage.Entry(saved.reference, saved.name) in documents.entries("notes"))
                val before = documents.save("sources", "source.md", "text-only metadata".toByteArray())
                publication.save("sources", before.name, "repaired metadata".toByteArray(), previous = before)
                RestoreLibraryDocuments(documents, journal).rollback()
                assertEquals(before.hash, documents.list("sources").single().hash)
                assertEquals(listOf(existing.reference), documents.references("notes"))
                assertEquals(existing.hash, documents.read(existing.reference, 16).hash)
                assertFalse(journal.exists())
            } finally {
                documents.list("notes").forEach(documents::delete)
                documents.list("sources").forEach(documents::delete)
            }
        }

    @Test fun startupReclaimsOnlyAbandonedStagesAcrossCoordinators() =
        recoveryFixture { fixture ->
            val home = requireNotNull(fixture.stage.parentFile)
            val other = ProfileRestoreCoordinator(fixture.context)
            val preview = other.stageDirectory()
            val orphan = File(home, "stage-${UUID.randomUUID()}-${UUID.randomUUID()}").apply { check(mkdir()) }
            File(orphan, "private-snapshot").writeText("abandoned")
            val unrelated = File(home, "stage-user").apply { check(mkdir()) }
            val sentinel = File(unrelated, "keep").apply { writeText("original") }
            java.nio.file.Files
                .createSymbolicLink(File(orphan, "link").toPath(), unrelated.toPath())
            other.recoverBeforeConsumers()
            assertFalse(orphan.exists())
            assertTrue(preview.isDirectory)
            assertTrue(fixture.replacement.isFile)
            assertEquals("original", sentinel.readText())
        }

    @Test fun pendingStageFromPreviousProcessSurvivesStartupSweep() =
        recoveryFixture { fixture ->
            val home = requireNotNull(fixture.stage.parentFile)
            fixture.transaction().queue(mapOf("files/native-hosts.txt" to fixture.replacement))
            val pending = File(home, "stage-${UUID.randomUUID()}-${UUID.randomUUID()}")
            check(fixture.stage.renameTo(pending))
            File(home, "pending.json").writeText("""{"directory":"${pending.name}","phase":"QUEUED"}""")
            fixture.coordinator.recoverBeforeConsumers()
            assertEquals("replacement", fixture.original.readText())
            assertTrue(pending.isDirectory)
        }

    @Test fun corruptPointerDefersOrphanCollection() =
        recoveryFixture { fixture ->
            val home = requireNotNull(fixture.stage.parentFile)
            val candidate = File(home, "stage-${UUID.randomUUID()}").apply { check(mkdir()) }
            File(home, "pending.json").writeText("{}")
            assertThrows(IllegalArgumentException::class.java) { fixture.coordinator.recoverBeforeConsumers() }
            assertTrue(candidate.isDirectory)
        }

    @Test fun nextStartupReclaimsFinishedStageAfterPointerDeletion() =
        recoveryFixture { fixture ->
            val marker = File(fixture.stage.parentFile, "cleanup-${fixture.stage.name}")
            marker.writeBytes(byteArrayOf())
            fixture.coordinator.recoverBeforeConsumers()
            fixture.assertOriginalRestored()
        }

    @Test fun completionMarkerNeverDeletesAnActiveRecoveryStage() =
        recoveryFixture { fixture ->
            fixture.transaction().queue(mapOf("files/native-hosts.txt" to fixture.replacement))
            fixture.pointer("QUEUED")
            fixture.coordinator.recoverBeforeConsumers()
            // Exact durable state if the process exits between completion marker and pointer deletion.
            val marker = File(fixture.context.noBackupFilesDir, "profile-restore/cleanup-${fixture.stage.name}")
            marker.writeBytes(byteArrayOf())
            val restarted = ProfileRestoreCoordinator(fixture.context) { FixtureDocuments() }
            restarted.recoverBeforeConsumers()
            assertTrue(fixture.stage.isDirectory)
            assertTrue(File(fixture.stage, "old-0").isFile)
            assertTrue(ProfileReplacement.pending(fixture.context))
            assertEquals("replacement", fixture.original.readText())
            restarted.completeAfterConsumers()
            assertFalse(ProfileReplacement.pending(fixture.context))
            assertFalse(fixture.stage.exists())
            assertFalse(marker.exists())
            assertEquals("replacement", fixture.original.readText())
        }

    private fun recoveryFixture(block: (RecoveryFixture) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        require(base.packageName.endsWith(".asrvalidation"))
        (base.applicationContext as com.hilex.app.HelixApplication).appContainer
        val root = File(base.cacheDir, "recovery-boundary-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = FixtureContext(base, root)
        val oldConsumer = ProfileReplacement.consumersStarted
        val oldAttempt = ProfileReplacement.restoreAttempted
        try {
            ProfileReplacement.consumersStarted = false
            ProfileReplacement.restoreAttempted = false
            block(RecoveryFixture(context))
        } finally {
            ProfileReplacement.consumersStarted = oldConsumer
            ProfileReplacement.restoreAttempted = oldAttempt
            context.cleanPreferences()
            safeDeleteBackupTree(root)
        }
    }

    private fun fixtureRule(
        id: String,
        sessionId: String,
    ): ScheduledAgentRule {
        val scope =
            ScheduledAgentScope(
                sessionId,
                "Deleted",
                "provider",
                "Provider",
                "model",
                "origin",
                "local",
                "workspace",
                1,
                "old-scope",
                "connection",
                "workspace-binding",
                "bindings",
                1000,
            )
        return ScheduledAgentRule(
            id,
            "Synthetic old rule",
            "Synthetic prompt",
            scope.encode(),
            scope.hash,
            scope.sessionId,
            "12:00",
            "UTC",
            "ONCE",
            enabled = true,
        )
    }

    private suspend fun addUnavailableRule(context: Context) {
        val rule = fixtureRule("orphan-rule", "deleted-session")
        val store = ScheduledAgentStore(context)
        try {
            store.dao.save(rule)
            val occurrence =
                ScheduledOccurrence(
                    rule.id,
                    rule.revision,
                    1000,
                    ScheduledRuleSnapshot.encode(rule),
                    "WAITING",
                    1001,
                    "waiting",
                )
            store.dao.save(occurrence)
            val attempt =
                ScheduledAttempt(
                    "waiting",
                    rule.id,
                    rule.revision,
                    1000,
                    rule.sessionId,
                    "WAITING",
                    1001,
                    "deleted-turn",
                )
            store.dao.save(attempt)
            store.dao.save(occurrence.copy(dueAt = 2000, outcome = "UNKNOWN", lastAttemptId = "unknown"))
            store.dao.save(attempt.copy(id = "unknown", dueAt = 2000, state = "UNKNOWN", turnId = "old-turn"))
            store.dao.save(occurrence.copy(dueAt = 3000, outcome = "COMPLETED", lastAttemptId = ""))
            addLinkedAttempt(store, occurrence, attempt)
        } finally {
            store.close()
        }
    }

    private suspend fun addLinkedAttempt(
        store: ScheduledAgentStore,
        occurrence: ScheduledOccurrence,
        attempt: ScheduledAttempt,
    ) {
        val linkedRule = fixtureRule("linked-rule", "session")
        store.dao.save(linkedRule)
        store.dao.save(
            occurrence.copy(
                ruleId = linkedRule.id,
                ruleJson = ScheduledRuleSnapshot.encode(linkedRule),
                outcome = "UNKNOWN",
                lastAttemptId = "linked",
            ),
        )
        store.dao.save(
            attempt.copy(
                id = "linked",
                ruleId = linkedRule.id,
                sessionId = linkedRule.sessionId,
                state = "UNKNOWN",
                turnId = "turn",
            ),
        )
    }

    private suspend fun assertUnavailableRule(context: Context) {
        val store = ScheduledAgentStore(context)
        try {
            val rule = requireNotNull(store.dao.rule("orphan-rule"))
            assertFalse(rule.enabled)
            assertEquals("SCOPE_CHANGED", rule.status)
            assertEquals("deleted-session", rule.sessionId)
            assertEquals("", rule.scopeHash)
            val occurrence = requireNotNull(store.dao.occurrence(rule.id, rule.revision, 1000))
            val snapshot = JSONObject(occurrence.ruleJson)
            assertFalse(snapshot.has("scopeJson"))
            assertFalse(snapshot.has("enabled"))
            val historical = ScheduledRuleSnapshot.decode(occurrence.ruleJson)
            assertEquals("", historical.scopeHash)
            assertEquals("{\"maxRuntimeMillis\":1000}", historical.scopeJson)
            assertEquals(rule.id, historical.id)
            assertEquals(rule.revision, historical.revision)
            assertEquals("INTERRUPTED", occurrence.outcome)
            assertEquals("INTERRUPTED", store.dao.attempt("waiting")?.state)
            assertEquals("UNKNOWN", store.dao.attempt("unknown")?.state)
            assertEquals("old-turn", store.dao.attempt("unknown")?.turnId)
            assertEquals("COMPLETED", store.dao.occurrence(rule.id, rule.revision, 3000)?.outcome)
            assertEquals("UNKNOWN", store.dao.attempt("linked")?.state)
            assertEquals("turn", store.dao.attempt("linked")?.turnId)
        } finally {
            store.close()
        }
    }

    @Test fun scheduleStageRejectsBrokenHistoryBeforeInstallingRows() =
        recoveryFixture { fixture ->
            runBlocking(Dispatchers.IO) { checkScheduleStage(fixture.context) }
        }

    private suspend fun checkScheduleStage(context: Context) {
        addUnavailableRule(context)
        val source = ScheduledAgentStore(context)
        val target = ScheduledAgentStore(context, "schedule-stage.db")
        try {
            val session = "deleted-session"
            val request = ScheduledAttempt.REQUEST_PREFIX + "unknown"

            fun restore(owner: TurnOwner) {
                val snapshot = source.portable.capture {}
                target.portable.restore(snapshot, setOf(session), mapOf("old-turn" to owner)) {}
            }
            val owner = TurnOwner(session, request)
            assertThrows(IllegalArgumentException::class.java) { restore(owner.copy(sessionId = "foreign")) }
            assertThrows(IllegalArgumentException::class.java) { restore(owner.copy(clientRequestId = "different")) }
            val occurrence = requireNotNull(source.dao.occurrence("orphan-rule", 1, 2000))
            for (invalid in listOf("", "waiting", "missing")) {
                source.dao.save(occurrence.copy(lastAttemptId = invalid))
                assertThrows(IllegalArgumentException::class.java) { restore(owner) }
            }
            val rule = ScheduledRuleSnapshot.decode(occurrence.ruleJson)
            for (invalid in listOf(rule.copy(id = "other"), rule.copy(revision = 2))) {
                source.dao.save(occurrence.copy(ruleJson = ScheduledRuleSnapshot.encode(invalid)))
                assertThrows(IllegalArgumentException::class.java) { restore(owner) }
            }
            val incomplete = JSONObject(occurrence.ruleJson).apply { remove("prompt") }
            source.dao.save(occurrence.copy(ruleJson = incomplete.toString()))
            assertThrows(JSONException::class.java) { restore(owner) }
            assertTrue(target.dao.rules().isEmpty())
            source.dao.save(occurrence)
            restore(owner)
            assertEquals("UNKNOWN", target.dao.attempt("unknown")?.state)
            assertEquals("old-turn", target.dao.attempt("unknown")?.turnId)
        } finally {
            target.close()
            source.close()
        }
    }

    private fun addReferenceFixtures(
        source: HelixStorage,
        roots: ScopeRootResolver,
    ) {
        source.sessions.create("source-session", "Synthetic source", "provider", "synthetic-chat", 1)
        source.turns.start("source-turn", "source-session", 1)
        source.messages.append("source-message", "source-session", "source-turn", "USER", "TEXT", "Reference content")
        val manifest = ConversationReferenceManifest(1, "a".repeat(64), 1, 17).encode()
        source.messageReferenceSnapshots.bind(
            "message",
            listOf(
                ConversationReferenceSnapshotInput(
                    "source-session",
                    "Synthetic source",
                    ConversationReferenceKind.HISTORY,
                    listOf("source-message"),
                    manifest,
                ),
            ),
            1,
        )
        val file =
            File(
                roots.resolveRoot("app").toFile(),
                "input/attachments/att_0123456789abcdef0123456789abcdef/synthetic-attachment.txt",
            ).apply {
                parentFile!!.mkdirs()
                writeText("SYNTHETIC_ATTACHMENT")
            }
        val hash = DocumentStorage.hash(file.readBytes())
        source.artifacts.register(
            "attachment",
            "session",
            "scope:app:input/attachments/att_0123456789abcdef0123456789abcdef/synthetic-attachment.txt",
            "text/plain",
            file.length(),
            hash,
            file,
        )
        source.messageAttachments.bind(
            "message",
            listOf(MessageAttachmentRepository.Binding("attachment", "FILE", hash)),
        )
    }

    private fun assertReferenceFixtures(
        actual: HelixStorage,
        context: Context,
    ) {
        val reference = actual.messageReferenceSnapshots.forMessage("message").single()
        assertEquals("source-session", reference.sourceSessionId)
        assertEquals(listOf("source-message"), reference.sourceMessageIds)
        assertEquals("Reference content", actual.messages.readContent(actual.messages.resolve("source-message")))
        val attachment = actual.messageAttachments.listByMessage("message").single()
        val artifact = actual.artifacts.resolve(attachment.artifactId)
        assertEquals(attachment.boundSha256, artifact.sha256)
        assertEquals(
            "scope:app:input/attachments/att_0123456789abcdef0123456789abcdef/synthetic-attachment.txt",
            artifact.relativePath,
        )
        val file = File(context.filesDir, "workspaces/app/${artifact.relativePath.removePrefix("scope:app:")}")
        assertEquals("SYNTHETIC_ATTACHMENT", file.readText())
        assertEquals(artifact.sha256, DocumentStorage.hash(file.readBytes()))
    }
}

private class SimulatedProcessDeath : Error()

/** Sealed synthetic journal, not an archive parser substitute or the daily profile. */
private class RecoveryFixture(
    val context: FixtureContext,
) {
    val coordinator = ProfileRestoreCoordinator(context) { FixtureDocuments() }
    val stage = coordinator.stageDirectory()
    val original = File(context.filesDir, "native-hosts.txt").apply { writeText("original") }
    val replacement = File(stage, "new.txt").apply { writeText("replacement") }

    init {
        context
            .getSharedPreferences(
                "app_language",
                Context.MODE_PRIVATE,
            ).edit()
            .putString("choice", "EN")
            .commit()
        val local = context.getSharedPreferences("app_language", Context.MODE_PRIVATE)
        check(
            local
                .edit()
                .putInt("local", 42)
                .putFloat("scale", 1.5f)
                .putStringSet("tags", setOf("a", "b"))
                .commit(),
        )
        val grants = context.getSharedPreferences("speech-consent", Context.MODE_PRIVATE)
        check(
            grants
                .edit()
                .putLong("local-grant", Long.MAX_VALUE)
                .putBoolean("enabled", true)
                .commit(),
        )
        val portable = PortablePreferences.capture(context).toString()
        assertFalse(portable.contains("local"))
        assertFalse(portable.contains("speech-consent"))
        File(stage, "previous-preferences.json").writeText(LocalRollbackPreferences.capture(context).toString())
        File(stage, "restore-state.json").writeText(
            """
            {"files":[],"searchNamespace":"${UUID.randomUUID()}","libraryIncluded":false,"preferences":{
              "app_language":{"choice":{"type":"string","value":"ZH_CN"}}}}
            """.trimIndent(),
        )
        File(stage, "archive-index.json").writeText("{}")
    }

    fun pointer(phase: String) {
        File(context.noBackupFilesDir, "profile-restore/pending.json").writeText(
            """{"directory":"${stage.name}","phase":"$phase"}""",
        )
    }

    fun transaction(checkpoint: (String, Int) -> Unit = { _, _ -> }) =
        com.hilex.core.storage.backup.RestoreFileTransaction(
            requireNotNull(context.filesDir.parentFile),
            stage,
            { it in setOf("files/native-hosts.txt", "databases/helix.db") },
            checkpoint,
        )

    fun assertOriginalRestored() {
        val local = context.getSharedPreferences("app_language", Context.MODE_PRIVATE)
        assertEquals(42, local.getInt("local", -1))
        assertEquals(1.5f, local.getFloat("scale", 0f), 0f)
        assertEquals(setOf("a", "b"), local.getStringSet("tags", null))
        val grants = context.getSharedPreferences("speech-consent", Context.MODE_PRIVATE)
        assertEquals(Long.MAX_VALUE, grants.getLong("local-grant", 0))
        assertTrue(grants.getBoolean("enabled", false))
        assertEquals("original", original.readText())
        assertFalse(ProfileReplacement.pending(context))
        assertFalse(stage.exists())
        assertFalse(File(stage.parentFile, "cleanup-${stage.name}").exists())
        assertEquals(
            "EN",
            context.getSharedPreferences("app_language", Context.MODE_PRIVATE).getString("choice", null),
        )
    }
}

private class FixtureContext(
    base: Context,
    private val root: File,
) : ContextWrapper(base) {
    private val prefix = "backup-fixture-${UUID.randomUUID()}-"
    private val preferences = mutableSetOf<String>()

    override fun getApplicationContext(): Context = this

    override fun getFilesDir(): File = File(root, "files").apply { check(isDirectory || mkdirs()) }

    override fun getNoBackupFilesDir(): File = File(root, "no-backup").apply { check(isDirectory || mkdirs()) }

    override fun getCacheDir(): File = File(root, "cache").apply { check(isDirectory || mkdirs()) }

    override fun getDatabasePath(name: String): File =
        (if (File(name).isAbsolute) File(name) else File(root, "databases/$name")).also {
            val parent = requireNotNull(it.parentFile)
            check(parent.isDirectory || parent.mkdirs())
        }

    override fun getSharedPreferences(
        name: String,
        mode: Int,
    ): SharedPreferences {
        preferences += name
        return baseContext.getSharedPreferences(prefix + name, mode)
    }

    fun cleanPreferences() {
        preferences.forEach { check(baseContext.deleteSharedPreferences(prefix + it)) }
    }
}

private class FixtureDocuments : DocumentStorage {
    private val files = linkedMapOf<String, ByteArray>()

    override fun list(directory: String) = references(directory).map { read(it, 16 * 1024 * 1024) }

    override fun references(directory: String) = files.keys.filter { it.substringBeforeLast('/') == directory }

    override fun read(
        reference: String,
        maxBytes: Int,
    ): DocumentStorage.File {
        val bytes = files.getValue(reference)
        require(bytes.size <= maxBytes)
        return DocumentStorage.File(
            reference,
            reference.substringAfterLast('/'),
            bytes.copyOf(),
            DocumentStorage.hash(bytes),
        )
    }

    override fun save(
        directory: String,
        name: String,
        bytes: ByteArray,
        previous: DocumentStorage.File?,
        mimeType: String,
    ): DocumentStorage.File {
        require(previous == null)
        files["$directory/$name"] = bytes.copyOf()
        return read("$directory/$name", bytes.size)
    }

    override fun delete(previous: DocumentStorage.File) {
        files.remove(previous.reference)
    }
}
