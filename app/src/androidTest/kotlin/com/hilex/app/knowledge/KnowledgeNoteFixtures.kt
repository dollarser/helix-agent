package com.hilex.app.knowledge

import android.content.Context
import com.hilex.core.storage.knowledge.KnowledgeNote
import com.hilex.core.storage.knowledge.KnowledgeNoteSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.UUID

/** Persisted historical fixtures; not a replacement production creation API. */
internal suspend fun createStoredTestNote(
    store: KnowledgeStore,
    ids: List<String>,
    title: String,
): String {
    val id = UUID.randomUUID().toString()
    val sources =
        ids.map { sourceId ->
            val source = requireNotNull(store.get(sourceId))
            val text = source.extracted.ifBlank { source.rawText }
            KnowledgeNoteSource(
                id,
                sourceId,
                source.title,
                source.sourceUrl,
                source.receivedAt,
                text.take(6000),
                knowledgeHash(text),
                source.state,
            )
        }
    store.saveNote(KnowledgeNote(id, title, "", 1, 1), sources)
    return id
}

internal suspend fun KnowledgeNoteService.createEmptyTestNote(title: String): String {
    val id = UUID.randomUUID().toString()
    saveNew(KnowledgeNote(id, title, "", 1, 1), title, "", false)
    return id
}

internal enum class HistoricalAnswerFixture(
    val body: String,
) {
    READY("137 [source:source]"),
    RUNNING("Saved partial text"),
    FAILED("Partial"),
}

/** A pre-existing private v1 document, installed before opening the store. */
internal fun HistoricalAnswerFixture.seed(
    context: Context,
    collection: String,
) {
    requireKnowledgeFixture(context, collection)
    val directory = context.filesDir.toPath().resolve("agent-library-history/$collection/answers")
    Files.createDirectories(directory)
    val frozenSources =
        """[{"id":"source","title":"Synthetic","url":"","receivedAt":1,""" +
            """"excerpt":"Frozen source body","hash":"hash","completeness":"READY"}]"""
    val header =
        """
        <!-- helix-document: {"format":"1","type":"answer","id":"answer","question":"Harbor budget?",
        "createdAt":2,"state":"$name","sourcesJson":${org.json.JSONObject.quote(frozenSources)},
        "targetJson":"{}","savedNoteId":"","pendingNoteId":""} -->
        """.trimIndent().replace("\n", "")
    Files.write(directory.resolve("answer.md"), "$header\n$body".toByteArray(), CREATE_NEW)
}
