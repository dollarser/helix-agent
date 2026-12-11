package com.hilex.feature.conversation.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPayloadPresentationTest {
    @Test fun skillMetadataIsRemovedOnlyAtItsDeclaredSchemaLocations() {
        val raw =
            """
            {"entries":[{"name":"notes",
            "snapshotHash":"internal-hash",
            "ownerId":"internal-owner",
            "description":"Explain snapshotHash and callId in a document"}],
            "nextOffset":1,
            "eof":true}
            """.trimIndent()
        val shown = presentToolPayload("skills_list", raw).text
        assertTrue(shown.contains("notes"))
        assertTrue(shown.contains("Explain snapshotHash and callId in a document"))
        assertFalse(shown.contains("internal-hash"))
        assertFalse(shown.contains("internal-owner"))
        assertTrue(raw.contains("internal-hash"))
    }

    @Test fun skillInstructionsAndBusinessFieldsAreNeverFilteredAsMetadata() {
        val instructions = "The snapshotHash field and callId must be checked."
        val raw =
            """
            {
                "name":"notes", "snapshotHash":"hidden", "instructions":"$instructions",
                "error":{"callId":"customer-order"}
            }
            """.trimIndent()
        val shown = presentToolPayload("skills_read", raw).text
        assertTrue(shown.contains(instructions))
        assertTrue(shown.contains("customer-order"))
        val external = presentToolPayload("mcp_business_read_fixture", raw).text
        assertTrue(external.contains("hidden"))
        assertTrue(external.contains("customer-order"))
    }

    @Test fun automationNodeIdentityIsHiddenWithoutLosingObservedTextOrUncertainty() {
        val raw =
            """
            {"windowId":88,
            "generation":3,
            "observationStatus":"UNSETTLED",
            "truncated":true,
            "nodes":[{"token":"private-node",
            "parentToken":"parent-node",
            "text":"snapshotHash is a visible label",
            "enabled":true}]}
            """.trimIndent()
        val shown = presentToolPayload("ui_snapshot", raw).text
        assertFalse(shown.contains("private-node"))
        assertFalse(shown.contains("parent-node"))
        assertFalse(shown.contains("88"))
        assertTrue(shown.contains("snapshotHash is a visible label"))
        assertTrue(shown.contains("UNSETTLED"))
        assertTrue(shown.contains("truncated"))
    }

    @Test fun plainErrorsCodeAndMalformedBusinessTextStayIntact() {
        listOf(
            "TARGET_NOT_FOUND: No click dispatched. snapshotHash must be checked.",
            "const callId = 'business';\nconsole.log(callId)",
            "{broken JSON containing snapshotHash",
        ).forEach { assertEquals(it, presentToolPayload("skills_read", it).text) }
    }

    @Test fun truncatedJsonSummaryNeverFallsBackToRawInternalMetadata() {
        val view = presentToolPayload("skills_list", "{\"snapshotHash\":\"internal-hash\",\"entries\":[…")
        assertTrue(view.incomplete)
        assertEquals("", view.text)
        assertEquals("ordinary prose…", presentToolPayload("read", "ordinary prose…").text)
    }

    @Test fun diagnosticViewerKeepsOriginalFieldsWhileSearchUsesOnlyDisplayContent() {
        val raw = """{"name":"notes","snapshotHash":"private-hash","instructions":"business content"}"""
        assertTrue(formatToolPayload(raw).contains("private-hash"))
        val row = ToolTimelineRow("turn", "call", "skills_read", raw, "COMPLETED", raw, null)
        val screen =
            ChatScreenState(emptyList(), "session", null, emptyList(), emptyList(), null, null, null, null)
                .copy(toolTimeline = listOf(row))
        assertTrue(findMatches("private-hash", conversationTimelineProjection(screen)).isEmpty())
        val matches = findMatches("business content", conversationTimelineProjection(screen))
        assertEquals(1, matches.size)
        assertFalse(matches.single().snippet.contains("private-hash"))
        assertEquals(raw, row.resultSummary)
        assertEquals(raw, row.requestSummary)
    }

    @Test fun multilineBusinessContentKeepsItsWhitespaceAndEmptyValues() {
        val raw = """{"content":"  code\n\n","emptyValue":""}"""
        val shown = presentToolPayload("read", raw).text
        assertTrue(shown.contains("  code\n\n"))
        assertTrue(shown.contains("emptyValue: \"\""))
    }

    @Test fun knowledgeHitsShowTheirTitleAndExcerptWithoutRevisionHandles() {
        val hit =
            """{"id":"private-id","title":"Roadmap","contentHash":"private-hash","excerpt":"contentHash is text"}"""
        val raw = """{"items":[$hit],"nextCursor":"private-cursor","hasMore":true}"""
        val shown = presentToolPayload("knowledge_search", raw).text
        assertFalse(shown.contains("private-"))
        assertTrue(shown.contains("Roadmap"))
        assertTrue(shown.contains("contentHash is text"))
        assertTrue(shown.contains("hasMore"))
        assertTrue(presentToolPayload("mcp_business_search", raw).text.contains("private-hash"))
    }

    @Test fun delegationReceiptShowsDeliveryAndKeepsIdentifiersInsideUserText() {
        val raw = """{"requestKey":"technical-key","inputId":"technical-id","accepted":true,"text":"requestKey=mine"}"""
        val shown = presentToolPayload("session_queue", raw).text
        assertFalse(shown.contains("technical-"))
        assertTrue(shown.contains("accepted"))
        assertTrue(shown.contains("requestKey=mine"))
    }

    @Test fun toolReceiptsKeepTheirOutcomeAndOmitExecutionHandles() {
        val cases =
            listOf(
                "browser_find" to """{"matches":[{"token":"private-node","text":"visible"}]}""",
                "session_create" to """{"requestKey":"private-key","title":"visible"}""",
                "bash" to """{"stdout":"visible","execution":{"jobId":"private-job"}}""",
                "code_linux_job_read_log" to """{"content":"visible","nextCursor":"private-cursor"}""",
            )
        cases.forEach { (name, raw) ->
            val shown = presentToolPayload(name, raw).text
            assertFalse(name, shown.contains("private-"))
            assertTrue(name, shown.contains("visible"))
        }
        assertTrue(presentToolPayload(cases.last().first, cases.last().second).text.contains("hasMore"))
    }

    @Test fun emptyArgumentsDoNotGeneratePlaceholderContent() {
        assertEquals("", presentToolPayload("read", "{}").text)
        assertEquals("", presentToolPayload("skills_read", """{"snapshotHash":"hidden","ownerId":"hidden"}""").text)
    }
}
