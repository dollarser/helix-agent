package com.hilex.app.knowledge

import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.storage.knowledge.KnowledgeStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** History retention replaces the retired parallel model-generation workflow. */
class KnowledgeAnswerHistoryDeviceTest {
    @Test fun interruptedHistoryRetainsSavedTextAndDoesNotCreateOrReplayAnything() =
        fixture(HistoricalAnswerFixture.RUNNING) { store ->
            val history = KnowledgeAnswerHistory(store)
            try {
                history.recovery.join()
                assertEquals("INTERRUPTED", store.answer("answer")?.state)
                assertEquals("Saved partial text", store.answer("answer")?.body)
                assertTrue(store.notes.first().isEmpty())
                assertEquals(1, store.answers.first().size)
            } finally {
                history.close()
            }
        }

    @Test fun explicitSaveIsIdempotentAndPreservesFrozenSourcesWithoutMarkingKnowledge() =
        fixture(HistoricalAnswerFixture.READY) { store ->
            val history = KnowledgeAnswerHistory(store)
            try {
                val id = history.save("answer")
                assertEquals(id, history.save("answer"))
                val note = requireNotNull(store.note(id))
                assertEquals("137 [source:source]", note.body)
                assertEquals("NOTE", note.kind)
                assertEquals("DRAFT", note.state)
                assertEquals("Frozen source body", store.noteSources(id).single().excerpt)
                assertEquals(1, store.notes.first().size)
            } finally {
                history.close()
            }
        }

    @Test fun incompleteAnswerCannotBeSavedAsSuccessfulKnowledge() =
        fixture(HistoricalAnswerFixture.FAILED) { store ->
            val history = KnowledgeAnswerHistory(store)
            try {
                var refused = false
                try {
                    history.save("answer")
                } catch (_: IllegalStateException) {
                    refused = true
                }
                assertTrue(refused)
                assertTrue(store.notes.first().isEmpty())
            } finally {
                history.close()
            }
        }

    private fun fixture(
        answer: HistoricalAnswerFixture,
        block: suspend (KnowledgeStore) -> Unit,
    ) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "knowledge-test-${UUID.randomUUID()}.db"
        try {
            answer.seed(context, name)
            block(KnowledgeStore(context, name))
        } finally {
            clearKnowledgeDocuments(context, name)
        }
    }
}
