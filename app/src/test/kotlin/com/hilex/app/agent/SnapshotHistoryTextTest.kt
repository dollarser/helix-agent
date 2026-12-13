package com.hilex.app.agent

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SnapshotHistoryTextTest {
    private val page =
        """
        {"view":"tree","captureComplete":true,"hasMoreResults":false,"status":"SUCCESS","backend":"accessibility","packageName":"app","windowId":2,"generation":1,
        "observedAtMillis":12,"truncated":false,"capturedNodeCount":4,"returnedNodeCount":2,
        "nodes":[{"ref":"a1","token":"a1","text":"unchanged","clickTargetToken":"b1",
        "longClick":{"tool":"mobile_long_press","token":"b1"}},{"ref":"b1","token":"b1","enabled":true}]}
        """.trimIndent()

    private fun key(text: String) = SnapshotHistoryText.observation(text, JsonObject(emptyMap()))?.fingerprint

    @Test fun normalizesOnlyCaptureTimeAndBoundHandles() {
        val baseline = key(page)
        assertNotNull(baseline)
        assertEquals(baseline, key(page.replace("a1", "a2").replace("b1", "b2").replace(":12,", ":13,")))
        for (changed in listOf(
            page.replace("unchanged", "a1"),
            page.replace("\"clickTargetToken\":\"b1\"", "\"clickTargetToken\":\"a1\""),
            page.replace("\"token\":\"b1\"}", "\"token\":\"a1\"}"),
            page.replace("\"enabled\":true", "\"enabled\":false"),
            page.replace("\"windowId\":2", "\"windowId\":3"),
        )) {
            assertNotEquals(baseline, key(changed))
        }
    }

    @Test fun skipsFailuresTruncationAndAmbiguousOrMissingNodes() {
        for (invalid in listOf(
            "not JSON",
            "{}",
            page.replace("SUCCESS", "DENIED"),
            page.replace("tree", "image"),
            page.replace("tree", "summary"),
            page.replace("false", "true"),
            page.replace("b1", "a1"),
        )) {
            assertNull(key(invalid))
        }
    }
}
