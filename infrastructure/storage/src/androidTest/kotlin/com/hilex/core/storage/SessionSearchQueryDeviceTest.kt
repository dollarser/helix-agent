package com.hilex.core.storage

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.repository.SessionSearchMatchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Production Room transactions and query projection; host SQL coverage is separate. */
@RunWith(AndroidJUnit4::class)
class SessionSearchQueryDeviceTest {
    private lateinit var context: Context

    @Test fun olderSessionBodyBeyondCandidateCapAndLargeBodyAreSearchable() {
        withStorage("search-complete.db") { storage ->
            storage.sessions.create("old", "untitled", null, null, 1)
            storage.sessions.create("new", "untitled", null, null, 2)
            storage.withTransaction {
                repeat(510) { storage.messages.append("n$it", "new", null, "USER", "TEXT", "irrelevant $it") }
                storage.messages.append("target", "old", null, "USER", "TEXT", "x".repeat(300_000) + " 中文%_Needle")
            }
            val hit =
                storage.sessionSearch
                    .search("中文%_NEEDLE")
                    .hits
                    .single()
            assertEquals("old", hit.sessionId)
            assertTrue(hit.messageSnippet!!.contains("中文%_Needle"))
            assertTrue(hit.messageSnippet.length <= 240)
        }
    }

    @Test fun missingOriginalFileDoesNotBreakThePersistedSearchSnapshot() {
        withStorage("search-projection.db") { storage ->
            storage.sessions.create("s", "plain", null, null, 1)
            val row = storage.messages.append("m", "s", null, "USER", "TEXT", "needle")
            storage.contentStore.delete(
                com.hilex.core.storage.content.ContentRef
                    .parse(row.contentRef!!),
            )
            assertEquals(
                "needle",
                storage.sessionSearch
                    .search("needle")
                    .hits
                    .single()
                    .messageSnippet,
            )
        }
    }

    @Test fun revisedProtocolAndBlankBodiesDoNotAppearAsVisibleTextMatches() {
        withStorage("search-effective.db") { storage ->
            storage.sessions.create("s", "plain", null, null, 1)
            storage.messages.append("m", "s", null, "USER", "TEXT", "old-needle")
            storage.messages.supersedeFrom("s", 0, "replacement")
            storage.messages.append("tool", "s", null, "ASSISTANT", "TOOL_CALLS", "protocol-needle")
            storage.messages.append("empty", "s", null, "USER", "TEXT", "")
            assertTrue(
                storage.sessionSearch
                    .search("needle")
                    .hits
                    .isEmpty(),
            )
        }
    }

    @Test fun renameArchiveAndHitLimitPreserveTheActualSearchScope() {
        withStorage("search-metadata.db") { storage ->
            repeat(3) { storage.sessions.create("s$it", "plain", null, null, it.toLong()) }
            storage.sessions.updateDetails("s0", "Renamed 中文", null)
            storage.sessions.archive("s0", 10)
            val renamed =
                storage.sessionSearch
                    .search("renamed")
                    .hits
                    .single()
            assertTrue(renamed.isArchived)
            assertEquals(setOf(SessionSearchMatchKind.TITLE), renamed.matchedKinds)
            assertTrue(storage.sessionSearch.search("plain", maxHits = 1).truncated)
            assertEquals(
                1,
                storage.sessionSearch
                    .search("plain", maxHits = 1)
                    .hits.size,
            )
            assertTrue(!storage.sessionSearch.search("plain", maxHits = 2).truncated)
        }
    }

    @Test fun diagnosticSessionSearchKeepsExactIdsAndOrdersMatchesByActivity() {
        withStorage("log-search.db") { storage ->
            storage.sessions.create("old-id", "归档", null, null, 1)
            storage.sessions.archive("old-id", 2)
            repeat(110) { storage.sessions.create("new-$it", "Old-id %_", null, null, 10L + it) }
            val logs = storage.turnTraces
            assertEquals(100, logs.recentLogSessions(100).size)
            assertEquals("new-109", logs.recentLogSessions(1).single().id)
            assertEquals("old-id", logs.recentLogSessions(111).last().id)
            assertEquals(111, logs.findLogSessions("old-id", "old-id", 200).size)
            val matches = logs.findLogSessions("old-id", "old-id", 100)
            assertEquals(100, matches.size)
            assertEquals("old-id", matches.last().id)
            assertEquals("new-109", matches.first().id)
            assertEquals(listOf("new-109"), logs.findLogSessions("W-109", "w-109", 100).map { it.id })
            assertEquals(110, logs.findLogSessions("%_", "%_", 200).size)
        }
    }

    @Test fun diagnosticTurnContextMatchesTheSessionOrderAndOnlyUsesCurrentUserText() {
        withStorage("log-turns.db") { storage ->
            storage.sessions.create("s", "session", null, null, 1)
            storage.sessions.create("other", "empty", null, null, 1)
            storage.turns.start("b", "s", 3)
            storage.turns.start("a", "s", 3)
            storage.turns.start("c", "s", 2)
            val body = "文".repeat(120)
            storage.messages.append("assistant", "s", "c", "ASSISTANT", "TEXT", "private output")
            storage.messages.append("first", "s", "c", "USER", "TEXT", body + "end")
            storage.messages.append("later", "s", "c", "USER", "TEXT", "follow-up")
            storage.messages.append("stale", "s", "a", "USER", "TEXT", "outdated")
            storage.database.openHelper.writableDatabase.execSQL(
                "UPDATE message_search SET contentRef = '' WHERE messageId = 'stale'",
            )
            storage.messages.append("foreign", "other", "b", "USER", "TEXT", "foreign body")
            val logs = storage.turnTraces
            val session = requireNotNull(logs.sessionLog("s"))
            assertEquals(listOf("c", "a", "b"), session.turns.map { it.id })
            assertEquals(listOf(body, null, null), session.turns.map { it.summary })
            session.turns.forEachIndexed { index, turn ->
                val context = requireNotNull(logs.logTurnContext(turn.id))
                assertEquals(index + 1, context.number)
                assertEquals(session.session.id, context.sessionId)
                assertEquals(session.session.title, context.sessionTitle)
                assertEquals(turn, context.turn)
            }
            assertTrue(requireNotNull(logs.sessionLog("other")).turns.isEmpty())
            org.junit.Assert.assertNull(logs.sessionLog("missing"))
            org.junit.Assert.assertNull(logs.logTurnContext("missing"))
        }
    }

    @Test fun projectionFailureRollsBackMessageAndActivity() {
        withStorage("search-atomic.db") { storage ->
            storage.sessions.create("s", "plain", null, null, 1)
            storage.database.openHelper.writableDatabase.execSQL(
                "CREATE TEMP TRIGGER reject_projection BEFORE INSERT ON message_search " +
                    "BEGIN SELECT RAISE(ABORT, 'fixture'); END",
            )
            org.junit.Assert.assertThrows(RuntimeException::class.java) {
                storage.messages.append("failed", "s", null, "USER", "TEXT", "needle")
            }
            org.junit.Assert.assertNull(storage.database.messageDao().byId("failed"))
            assertEquals(1L, storage.sessions.resolve("s").lastActivityAt)
            assertTrue(
                storage.sessionSearch
                    .search("needle")
                    .hits
                    .isEmpty(),
            )
        }
    }

    private inline fun withStorage(
        dbName: String,
        block: (HelixStorage) -> Unit,
    ) {
        context = ApplicationProvider.getApplicationContext()
        // Fresh fixture per run: installed APKs keep app data between connected-test runs,
        // so stale rows would break the assertions.
        context.deleteDatabase(dbName)
        File(context.cacheDir, "content-$dbName").deleteRecursively()
        val db = Room.databaseBuilder(context, HelixDatabase::class.java, dbName).build()
        val storage = HelixStorage(db, FileContentStore(File(context.cacheDir, "content-$dbName")), TestSecretStore())
        try {
            block(storage)
        } finally {
            db.close()
        }
    }
}
