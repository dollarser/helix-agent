package com.hilex.core.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.core.storage.content.ContentRef
import com.hilex.core.storage.entity.JobObservationEntity
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** HXA-104 Room + content-store irreversible deletion and shared-hash boundary. */
@RunWith(AndroidJUnit4::class)
class PrivacyDeletionDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databases = mutableListOf<String>()
    private val directories = mutableListOf<File>()

    @After
    fun tearDown() {
        databases.forEach(context::deleteDatabase)
        directories.forEach(File::deleteRecursively)
    }

    @Test
    fun permanentSessionDeletionCascadesRowsAndReferenceCountsContentBodies() {
        val storage = openStorage("privacy-shared")
        storage.sessions.create("session-a", "A", null, null, 1L)
        storage.sessions.create("session-b", "B", null, null, 2L)
        val first = storage.messages.append("message-a", "session-a", null, "USER", "TEXT", "same private body")
        val second = storage.messages.append("message-b", "session-b", null, "USER", "TEXT", "same private body")
        val ref = ContentRef.parse(requireNotNull(first.contentRef))
        assertTrue(storage.contentStore.exists(ref))
        assertTrue(second.contentRef == first.contentRef)
        storage.jobObservations.record(
            JobObservationEntity(id = "observation-a", sessionId = "session-a", payload = "{}"),
        )
        storage.jobObservations.record(
            JobObservationEntity(id = "observation-b", sessionId = "session-b", payload = "{}"),
        )

        val firstDeletion = storage.deleteSessionPermanently("session-a")
        assertTrue(firstDeletion.deletedContentBodies == 0)
        assertTrue(storage.contentStore.exists(ref))
        assertTrue(storage.jobObservations.recent("session-a", 1).isEmpty())
        assertTrue(
            storage.jobObservations
                .recent("session-b", 1)
                .single()
                .id == "observation-b",
        )
        assertThrows(IllegalArgumentException::class.java) { storage.sessions.resolve("session-a") }

        val secondDeletion = storage.deleteSessionPermanently("session-b")
        assertTrue(secondDeletion.deletedContentBodies == 1)
        assertFalse(storage.contentStore.exists(ref))
        storage.close()
    }

    @Test
    fun turnStartingAndFinishingDuringJobCleanupPreservesSessionUntilRetry() {
        val storage = openStorage("privacy-race")
        try {
            val session = storage.sessions.create("owner", "A", null, null, 1L).id
            val initial = storage.turns.countForDeletion(session)
            val turn = storage.turns.start("new-turn", session, 2L)
            assertThrows(IllegalStateException::class.java) { storage.deleteSessionPermanently(session, initial) }
            storage.turns.updateState(turn, com.hilex.core.model.TurnState.INTERRUPTED, 0, 3L, null)
            assertThrows(IllegalStateException::class.java) { storage.deleteSessionPermanently(session, initial) }
            assertTrue(storage.turns.find(turn.id) != null)
            storage.deleteSessionPermanently(session, storage.turns.countForDeletion(session))
            assertTrue(storage.sessions.find(session) == null)
        } finally {
            storage.close()
        }
    }

    @Test
    fun deletingOwnerReleasesManagedDirectoryWithoutRetargetingSharedSession() {
        val storage = openStorage("shared-workspace")
        try {
            val owner = storage.sessions.create("owner", "A", null, null, 1L)
            val binding = requireNotNull(storage.workspaces.binding(owner.id))
            storage.sessions.create("shared", "B", null, null, 2L, requireNotNull(owner.directoryRef))
            val file =
                storage.workspaces
                    .managedDirectory(binding.workspaceId)
                    .resolve("kept.txt")
                    .toFile()
            file.writeText("retained")
            storage.deleteSessionPermanently(owner.id)
            org.junit.Assert.assertNull(requireNotNull(storage.workspaces.find(binding.workspaceId)).ownerSessionId)
            org.junit.Assert.assertEquals(binding.workspaceId, storage.workspaces.binding("shared")?.workspaceId)
            org.junit.Assert.assertEquals("retained", file.readText())
        } finally {
            storage.close()
        }
    }

    @Test
    fun missingSessionFailsWithoutDeletingAnyBody() {
        val storage = openStorage("privacy-missing")
        storage.sessions.create("session-kept", "kept", null, null, 1L)
        val message = storage.messages.append("message-kept", "session-kept", null, "USER", "TEXT", "keep me")
        val ref = ContentRef.parse(requireNotNull(message.contentRef))

        assertThrows(IllegalArgumentException::class.java) { storage.deleteSessionPermanently("missing") }
        assertTrue(storage.contentStore.exists(ref))
        assertTrue(storage.sessions.resolve("session-kept").id == "session-kept")
        storage.close()
    }

    private fun openStorage(tag: String): HelixStorage {
        val database = "hxa104-$tag-${System.nanoTime()}.db"
        val directory = File(context.cacheDir, database).apply { mkdirs() }
        databases += database
        directories += directory
        return HelixStorage.open(context, database, directory)
    }
}
