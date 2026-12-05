package com.hilex.app.projects

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.diagnostics.DiagnosticArchiveCodec
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.workspace.FileScopePath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class ProjectServiceDeviceTest {
    @Test fun liveRowsTrackCreateRenameArchiveAndRestoreWithoutMembershipChange() =
        fixture { storage ->
            runBlocking {
                val service = fixtureProjectService(storage)
                val updates = Channel<ProjectSessionState>(Channel.UNLIMITED)
                val observer = launch(Dispatchers.Default) { service.sessions.collect { updates.send(it) } }

                suspend fun expect(rows: List<ProjectSessionRow>) {
                    withTimeout(10_000) {
                        updates.receiveAsFlow().filterIsInstance<ProjectSessionState.Ready>().first { it.rows == rows }
                    }
                }
                try {
                    expect(emptyList())
                    storage.sessions.create("one", "First", null, null, 1)
                    expect(listOf(ProjectSessionRow("one", "First", false)))
                    val directory = storage.sessions.resolve("one").directoryRef
                    storage.sessions.updateDetails("one", "Renamed", directory)
                    expect(listOf(ProjectSessionRow("one", "Renamed", false)))
                    storage.sessions.archive("one", 2)
                    expect(listOf(ProjectSessionRow("one", "Renamed", true)))
                    storage.sessions.restore("one")
                    expect(listOf(ProjectSessionRow("one", "Renamed", false)))
                    storage.sessions.create("two", "Newer", null, null, 3)
                    expect(listOf(ProjectSessionRow("two", "Newer", false), ProjectSessionRow("one", "Renamed", false)))
                    assertTrue(
                        storage.projects.memberships
                            .first()
                            .isEmpty(),
                    )
                } finally {
                    observer.cancelAndJoin()
                    updates.cancel()
                }
            }
        }

    @Test fun activeTurnStillRejectsMembershipChangeUntilDurableCancellation() =
        fixture { storage ->
            runBlocking {
                val service = fixtureProjectService(storage)
                val first = storage.createProjectFixture("First")
                val second = storage.createProjectFixture("Second")
                val session =
                    com.hilex.app.projects
                        .createProjectSessionFixture(storage, first, null, null)
                val directory = storage.sessions.resolve(session).directoryRef
                val turn = storage.turns.start("busy", session, System.currentTimeMillis())
                val failure = runCatching { service.assign(session, second) }.exceptionOrNull()
                assertEquals("PROJECT_SESSION_BUSY", failure?.message)
                assertEquals(first, storage.projects.forSession(session)?.id)
                val cancelling = storage.turns.updateState(turn, TurnState.CANCELLING, 0, null, null)
                storage.turns.updateState(cancelling, TurnState.CANCELLED, 0, System.currentTimeMillis(), null)
                storage.turns.collectResult(turn.id, System.currentTimeMillis())
                service.assign(session, second)
                assertEquals(second, storage.projects.forSession(session)?.id)
                assertEquals(directory, storage.sessions.resolve(session).directoryRef)
            }
        }

    @Test fun projectSessionsShareDirectoryButMembershipChangesDoNotMoveExistingSessions() =
        fixture { storage ->
            runBlocking {
                val service = fixtureProjectService(storage)
                val id = storage.createProjectFixture("Project", "Shared instructions")
                val first =
                    com.hilex.app.projects
                        .createProjectSessionFixture(storage, id, null, null)
                val second =
                    com.hilex.app.projects
                        .createProjectSessionFixture(storage, id, null, null)
                val original = storage.sessions.resolve(first)
                assertEquals(original.directoryRef, storage.sessions.resolve(second).directoryRef)
                service.assign(first, null)
                assertEquals(original.directoryRef, storage.sessions.resolve(first).directoryRef)
                service.delete(requireNotNull(storage.projects.find(id)))
                assertNotNull(storage.sessions.find(first))
                assertNotNull(storage.sessions.find(second))
            }
        }

    @Test fun projectHistoryIsNotLostBehindOtherProjectsRecentTurns() =
        fixture { storage ->
            storage.sessions.create("member", "Member", null, null, 1)
            storage.sessions.create("other", "Other", null, null, 1)
            complete(storage, "old", "member", 2)
            repeat(205) { complete(storage, "other-$it", "other", it.toLong() + 10) }
            val records = readProjectRecords(storage, setOf("member"))
            assertEquals(listOf("old"), records.tasks.map { it.id })
            assertTrue(readProjectRecords(storage, emptySet()).tasks.isEmpty())
            assertTrue(readProjectRecords(storage, emptySet()).files.isEmpty())
        }

    @Test fun concurrentCreationMatchesActualDirectoryRegardlessOfNameOrTreeAlias() =
        fixture { storage ->
            ProjectDirectoryFixture(storage).use { f ->
                runBlocking {
                    val title = "同名 Project"
                    val results = List(3) { async(Dispatchers.IO) { f.service.create(title, f.parent) } }.awaitAll()
                    val created = results.filterIsInstance<ProjectCreationResult.Created>().single()
                    assertEquals(
                        2,
                        results.filterIsInstance<ProjectCreationResult.Matched>().count {
                            it.project.id ==
                                created.projectId
                        },
                    )
                    assertEquals(listOf(title), f.backend.children(f.projects))
                    assertEquals(FileScopePath(f.scope, "${f.projects}/$title").toModelReference(), created.reference)
                    val alias = f.grant("root/${f.projects}/$title")
                    val selected = ProjectDirectoryTarget.Existing(FileScopePath(alias, "").toModelReference())
                    val match = f.service.create("Different display name", selected) as ProjectCreationResult.Matched
                    assertEquals(created.projectId, match.project.id)
                    f.backend.create("${f.projects}/elsewhere", true)
                    val other =
                        ProjectDirectoryTarget.Existing(
                            FileScopePath(f.scope, "${f.projects}/elsewhere").toModelReference(),
                        )
                    val separate = f.service.create(title, other) as ProjectCreationResult.Created
                    val row = requireNotNull(storage.projects.find(separate.projectId))
                    assertEquals(
                        "PROJECT_ALREADY_EXISTS",
                        runCatching {
                            f.service.save(row, title, "", "", selected.reference)
                        }.exceptionOrNull()?.message,
                    )
                }
            }
        }

    @Test fun differentlyNamedConcurrentSelectionsCreateOneProjectAndReturnItsStoredName() =
        fixture { storage ->
            ProjectDirectoryFixture(storage).use { f ->
                runBlocking {
                    val path = "${f.projects}/shared"
                    f.backend.create(path, true)
                    val selected = ProjectDirectoryTarget.Existing(FileScopePath(f.scope, path).toModelReference())
                    val results =
                        listOf("First", "Second").map { name ->
                            async(Dispatchers.IO) { f.service.create(name, selected) }
                        }
                    val decisions = results.awaitAll()
                    val created = decisions.filterIsInstance<ProjectCreationResult.Created>().single()
                    val match = decisions.filterIsInstance<ProjectCreationResult.Matched>().single()
                    assertEquals(created.projectId, match.project.id)
                    assertEquals(listOf(match.project), storage.projects.admissionCandidates())
                    f.service.archive(match.project, true)
                    val archived = f.service.create("Third", selected) as ProjectCreationResult.Matched
                    assertEquals(created.projectId, archived.project.id)
                    assertNotNull(archived.project.archivedAt)
                }
            }
        }

    @Test fun lifecycleLogsOnlyCommittedProjectChangesWithoutProjectContents() =
        fixture { storage ->
            ProjectDirectoryFixture(storage).use { f ->
                runBlocking {
                    val created = f.service.create("private-project-title", f.parent) as ProjectCreationResult.Created
                    val id = created.projectId

                    fun row() = requireNotNull(storage.projects.find(id))
                    val stale = row()
                    f.service.save(stale, "private-rename", "private-description", "private-instructions", null)
                    assertTrue(runCatching { f.service.archive(stale, true) }.isFailure)
                    f.service.archive(row(), true)
                    f.service.archive(row(), false)
                    f.service.delete(row())
                    val events = mutableListOf<String>()
                    val gaps =
                        DiagnosticArchives.export(DiagnosticFilter(source = "project", owner = id)) { line ->
                            val record = DiagnosticArchiveCodec.readRecord(line)
                            assertEquals("""{"actor":"USER"}""", record.body)
                            assertTrue(!line.contains("private-"))
                            events += record.event
                        }
                    assertTrue(gaps.isEmpty())
                    assertEquals(
                        listOf(
                            "project.archived",
                            "project.created",
                            "project.deleted",
                            "project.restored",
                            "project.updated",
                        ),
                        events.sorted(),
                    )
                }
            }
        }

    @Test fun missingRegisteredFolderIsNotRecreatedAndDoesNotBlockOtherLocations() =
        fixture { storage ->
            ProjectDirectoryFixture(storage).use { f ->
                runBlocking {
                    val old = f.service.create("lost", f.parent) as ProjectCreationResult.Created
                    val row = requireNotNull(storage.projects.find(old.projectId))
                    f.service.save(row, "Renamed", "", "", null)
                    f.backend.delete("${f.projects}/lost")
                    assertTrue(runCatching { f.service.create("lost", f.parent) }.isFailure)
                    assertTrue(f.backend.stat("${f.projects}/lost") == null)
                    val alias = f.grant("root/${f.projects}")
                    val parent = ProjectDirectoryTarget.UnderParent(FileScopePath(alias, "").toModelReference())
                    assertTrue(f.service.create("elsewhere", parent) is ProjectCreationResult.Created)
                    assertEquals(2, storage.projects.admissionCandidates().size)
                }
            }
        }

    @Test fun folderConsentCannotCreateReplacementOrCrossTargetAndNeverOverwritesFiles() =
        fixture { storage ->
            ProjectDirectoryFixture(storage).use { f ->
                runBlocking {
                    f.backend.create("${f.projects}/keep", true)
                    f.backend.create("${f.projects}/keep/marker", false)
                    val pending = f.service.create("keep", f.parent) as ProjectCreationResult.NeedsConfirmation
                    assertTrue(storage.projects.named("keep").isEmpty())
                    assertTrue(runCatching { f.service.create("different", f.parent, pending.confirmation) }.isFailure)
                    assertTrue(f.backend.stat("${f.projects}/different") == null)
                    f.writable = false
                    assertTrue(runCatching { f.service.create("keep", f.parent, pending.confirmation) }.isFailure)
                    f.writable = true
                    assertTrue(
                        f.service.create("keep", f.parent, pending.confirmation) is ProjectCreationResult.Created,
                    )
                    assertNotNull(f.backend.stat("${f.projects}/keep/marker"))
                    f.backend.create("${f.projects}/gone", true)
                    val gone = f.service.create("gone", f.parent) as ProjectCreationResult.NeedsConfirmation
                    f.backend.delete("${f.projects}/gone")
                    assertTrue(runCatching { f.service.create("gone", f.parent, gone.confirmation) }.isFailure)
                    assertTrue(f.backend.stat("${f.projects}/gone") == null)
                    f.backend.create("${f.projects}/not-folder", false)
                    for (invalid in listOf("not-folder", "../outside", "a/b", "a\\b", ".", "..")) {
                        assertTrue(runCatching { f.service.create(invalid, f.parent) }.isFailure)
                    }
                    val private = storage.workspaces.defaultDirectory("fixture-private", 1L)
                    for (invalid in listOf(private, "scope:app:.")) {
                        assertTrue(
                            runCatching {
                                f.service.create(
                                    "forbidden",
                                    ProjectDirectoryTarget.Existing(invalid),
                                )
                            }.isFailure,
                        )
                    }
                    assertEquals(
                        1,
                        storage.projects.projects
                            .first()
                            .size,
                    )
                }
            }
        }

    private fun complete(
        storage: HelixStorage,
        id: String,
        sessionId: String,
        time: Long,
    ) {
        val turn = storage.turns.start(id, sessionId, time)
        val cancelling = storage.turns.updateState(turn, TurnState.CANCELLING, 0, null, null)
        storage.turns.updateState(cancelling, TurnState.CANCELLED, 0, time + 1, null)
        storage.turns.collectResult(id, time + 2)
    }

    private fun fixture(block: (HelixStorage) -> Unit) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val name = "project-service-${UUID.randomUUID()}.db"
        val directory = File(context.cacheDir, name).apply { mkdirs() }
        val storage = HelixStorage.open(context, name, File(directory, "content"))
        try {
            block(storage)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            directory.deleteRecursively()
        }
    }
}
