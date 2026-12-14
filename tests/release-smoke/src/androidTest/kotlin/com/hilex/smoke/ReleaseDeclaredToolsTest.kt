package com.hilex.smoke

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ReleaseDeclaredToolsTest {
    @Test fun discoverySelectsCurrentNamesAndDoesNotRetainEarlierAliases() {
        assertEquals("tools_search", ReleaseDeclaredTools.searchName(request("tools_search", "target_a")))
        assertThrows(NoSuchElementException::class.java) { ReleaseDeclaredTools.searchName(request("other", "target")) }
        assertThrows(IllegalArgumentException::class.java) {
            ReleaseDeclaredTools.searchName(request("tools_search", "tools_search"))
        }
        assertNull(ReleaseDeclaredTools.targetName(request("search_a", "target_a"), "mobile_launch"))
        assertEquals("target_a", ReleaseDeclaredTools.targetName(discovered("target_a"), "mobile_launch"))
        assertEquals("target_b", ReleaseDeclaredTools.targetName(discovered("target_b"), "mobile_launch"))
    }

    @Test fun unknownHistoricalOnlyAmbiguousAndIllegalDeclarationsFailClosed() {
        assertNull(ReleaseDeclaredTools.targetName(discovered("target"), "ui.unknown"))
        val missing = discovered("target").put("tools", JSONArray())
        assertThrows(IllegalStateException::class.java) { ReleaseDeclaredTools.targetName(missing, "mobile_launch") }
        val ambiguous = discovered("target")
        ambiguous.getJSONArray("tools").put(tool("second", DESCRIPTION))
        assertThrows(IllegalStateException::class.java) { ReleaseDeclaredTools.targetName(ambiguous, "mobile_launch") }
        assertThrows(IllegalStateException::class.java) {
            ReleaseDeclaredTools.targetName(discovered("ui.launch"), "mobile_launch")
        }
    }

    private fun request(
        search: String,
        target: String,
    ) = JSONObject()
        .put(
            "tools",
            JSONArray().put(tool(search, "Arbitrary discovery description")).put(tool(target, DESCRIPTION)),
        )

    private fun discovered(target: String): JSONObject {
        val result =
            JSONObject()
                .put("schemaAvailability", "next_request")
                .put(
                    "tools",
                    JSONArray().put(
                        JSONObject().put("name", "mobile_launch").put("description", DESCRIPTION.take(240)),
                    ),
                )
        val message = JSONObject().put("role", "tool").put("content", "[SUCCEEDED] $result\nDelivery facts: fixture")
        return request("search", target).put("messages", JSONArray().put(message))
    }

    private fun tool(
        name: String,
        description: String,
    ) = JSONObject().put("function", JSONObject().put("name", name).put("description", description))

    private companion object {
        val DESCRIPTION = "Launch fixture package. " + "Long tool description. ".repeat(20)
    }
}
