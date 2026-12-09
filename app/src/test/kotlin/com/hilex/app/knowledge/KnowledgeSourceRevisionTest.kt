package com.hilex.app.knowledge

import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.PostMedia
import com.hilex.core.storage.knowledge.PostMediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class KnowledgeSourceRevisionTest {
    @Test fun originalAndCoverageChangesInvalidateAnUnchangedPreview() {
        val source = CollectedSource("id", "title", 1, "fixture", "", "text")
        assertEquals(knowledgeHash("text"), knowledgeSourceRevision(source))
        val image = PostMedia(PostMediaKind.IMAGE, knowledgeHash("garden"), 0)
        val video = PostMedia(PostMediaKind.VIDEO, knowledgeHash("orchard"), 2)
        val media = listOf(image, video)
        val revision = knowledgeSourceRevision(source.copy(postMedia = media))
        assertNotEquals(revision, knowledgeSourceRevision(source))
        assertNotEquals(
            revision,
            knowledgeSourceRevision(source.copy(postMedia = listOf(image, video.copy(index = 1)))),
        )
        assertNotEquals(
            revision,
            knowledgeSourceRevision(source.copy(postMedia = listOf(image, video.copy(kind = PostMediaKind.IMAGE)))),
        )
        assertNotEquals(
            revision,
            knowledgeSourceRevision(source.copy(postMedia = listOf(image, video.copy(hash = image.hash)))),
        )
        val attached = source.copy(filesJson = "[{\"sha256\":\"original-a\"}]")
        assertNotEquals(knowledgeSourceRevision(source), knowledgeSourceRevision(attached))
        assertNotEquals(
            knowledgeSourceRevision(attached),
            knowledgeSourceRevision(
                attached.copy(
                    filesJson = "[{\"sha256\":\"original-b\"}]",
                ),
            ),
        )
        assertNotEquals(knowledgeSourceRevision(attached), knowledgeSourceRevision(attached.copy(extraction = "[]")))
        assertEquals(
            knowledgeSourceRevision(
                attached.copy(filesJson = "[{\"sha256\":\"original-a\",\"reference\":\"content://old/file\"}]"),
            ),
            knowledgeSourceRevision(
                attached.copy(filesJson = "[{\"sha256\":\"original-a\",\"reference\":\"unavailable:backup:id:0\"}]"),
            ),
        )
    }

    @Test fun partialRetriesFillMissingPositionsWithoutDroppingPreviousMedia() {
        val first = PostMedia(PostMediaKind.IMAGE, knowledgeHash("one"), 0)
        val middle = PostMedia(PostMediaKind.VIDEO, knowledgeHash("two"), 1)
        val last = PostMedia(PostMediaKind.IMAGE, knowledgeHash("three"), 2)
        val updated = last.copy(hash = knowledgeHash("updated"))
        assertEquals(listOf(first, middle, updated), mergePostMedia(listOf(first, last), listOf(middle, updated)))
    }
}
