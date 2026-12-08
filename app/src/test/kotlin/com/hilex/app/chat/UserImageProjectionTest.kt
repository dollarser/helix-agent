package com.hilex.app.chat

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.infrastructure.chat.ImageReferenceVerifier.ImageBindingFacts
import com.hilex.core.agent.ContextSegments
import com.hilex.core.model.ArtifactRef
import com.hilex.core.model.ImageReference
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.VisionLimits
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UserImageProjectionTest {
    @Test fun retryAndCurrentInputReserveBudgetBeforeNewestHistoricalImages() =
        runBlocking {
            val rows =
                listOf(row(null, "fork"), row("prior", "recent"), row("original", "retry"), row("active", "steer"))
            val messages = rows.map { ModelMessage(ModelRole.USER, requireNotNull(it.content)) }
            val output =
                restoreUserImages(messages, rows, setOf("original", "active"), { true }) { id ->
                    when (id) {
                        "recent" -> listOf(image("first"), image("second"), image("third"))
                        else -> listOf(image(id))
                    }
                }
            assertEquals(
                listOf(emptyList(), listOf("first", "second"), listOf("retry"), listOf("steer")),
                output.map { message -> message.images.map { it.ref.value } },
            )
            assertEquals(listOf(1, 1, 0, 0), output.map { it.omittedUserImages })
            output.zip(messages).forEach { (actual, canonical) ->
                assertTrue(ContextSegments.sameHistoryMessage(actual, canonical))
            }
        }

    @Test fun preflightTreatsTurnlessHistoryAsHistoricalAndKeepsWireTextBounded() =
        runBlocking {
            val text = "a".repeat(262_144)
            val canonical = ModelMessage(ModelRole.USER, text)
            val projected =
                restoreUserImages(listOf(canonical), listOf(row(null, "fork")), emptySet(), { false }) {
                    listOf(image("old"))
                }.single()
            assertTrue(projected.images.isEmpty())
            assertTrue(projected.modelText.length <= text.length)
            assertTrue(projected.modelText.contains("End of earlier message text omitted"))
            assertTrue(projected.modelText.contains("Trailing user image attachments omitted from this request: 1"))
            assertEquals(canonical, projected.withoutVisualProjection())
        }

    @Test fun overBudgetCurrentInputFailsWithoutDroppingImages() {
        val rows = listOf(row("active", "input"), row("active", "steer"))
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    val messages = rows.map { ModelMessage(ModelRole.USER, "input") }
                    restoreUserImages(messages, rows, setOf("active"), { true }) {
                        listOf(image("first"), image("second"), image("third"))
                    }
                }
            }
        assertEquals("Current user images exceed the per-request budget", error.message)
    }

    private fun row(
        turnId: String?,
        id: String,
    ) = ChatHistoryBuilder.PersistedRow(turnId, "USER", null, id, id)

    private fun image(id: String) =
        ImageBindingFacts(
            ImageReference(ArtifactRef(id), "image/png"),
            VisionLimits.MAX_BASE64_PER_IMAGE_BYTES.toLong(),
        )
}
