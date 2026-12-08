package com.hilex.core.agent

import com.hilex.core.model.ArtifactRef
import com.hilex.core.model.ImageReference
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolImageOmission
import com.hilex.core.model.ToolMediaOmission
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolTextPreview
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDeliveryManifestTest {
    @Test fun sizeRetryAndUnconfirmedAttemptKeepTheirOwnContentFreeFacts() =
        runBlocking {
            val source =
                ModelMessage(
                    ModelRole.TOOL,
                    "private-result",
                    listOf(ImageReference(ArtifactRef("private-id"), "image/png")),
                    ToolCallId("wire"),
                    ToolName("inspect"),
                    toolMediaOmissions = setOf(ToolMediaOmission.AUDIO_NOT_SUPPORTED),
                )
            val initial = ModelRequest("m", listOf(source))
            val retry =
                initial.copy(
                    messages =
                        listOf(
                            source.copy(
                                images = emptyList(),
                                imageOmission = ToolImageOmission.IMAGE_BUDGET_EXCEEDED,
                                toolTextPreview = ToolTextPreview.REQUEST_BUDGET,
                            ),
                        ),
                )
            var record: String? = null
            val manifest = ToolDeliveryManifest("""{"c":"c","m":[],"i":[]}""") { record = it }
            manifest.compiled(initial)
            manifest.observer.record(1, false, initial)
            manifest.observer.record(1, true, initial)
            manifest.observer.record(2, false, retry)
            val facts =
                Json
                    .parseToJsonElement(requireNotNull(record))
                    .jsonObject
                    .getValue("delivery")
                    .jsonArray
            assertEquals(3, facts.size)
            assertTrue("COMPILED" in facts[0].toString())
            assertTrue("BODY_WRITTEN" in facts[1].toString())
            assertTrue("ENCODED" in facts[2].toString())
            assertTrue("REQUEST_BUDGET" in facts[2].toString())
            assertTrue("IMAGE_BUDGET_EXCEEDED" in facts[2].toString())
            assertTrue("AUDIO_NOT_SUPPORTED" in facts[2].toString())
            assertFalse(requireNotNull(record).contains("private"))
        }
}
