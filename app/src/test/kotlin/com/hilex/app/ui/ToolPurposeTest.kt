package com.hilex.app.ui

import com.hilex.feature.conversation.presentation.ToolPurpose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.hilex.feature.conversation.R as ConversationR

class ToolPurposeTest {
    @Test fun unnamedPdfShowsTheOutputDirectory() {
        assertEquals("scope:app:output/", ToolPurpose.target("""{"html":"private"}""", "documents_html_to_pdf"))
    }

    @Test fun mobileActionsDescribeTheActualStepWithoutShowingInputPayloads() {
        assertEquals(ConversationR.string.tool_purpose_session_steer, ToolPurpose.actionRes("session_steer"))
        assertEquals(ConversationR.string.tool_purpose_session_queue, ToolPurpose.actionRes("session_queue"))
        assertEquals(ConversationR.string.tool_purpose_browser_submit, ToolPurpose.actionRes("browser_submit"))
        assertEquals(ConversationR.string.tool_purpose_browser_press, ToolPurpose.actionRes("browser_press"))
        assertEquals(ConversationR.string.tool_purpose_launch, ToolPurpose.actionRes("mobile_launch"))
        assertEquals(ConversationR.string.tool_purpose_snapshot, ToolPurpose.actionRes("mobile_screen"))
        assertEquals(ConversationR.string.tool_purpose_click, ToolPurpose.actionRes("mobile_click"))
        assertEquals(ConversationR.string.tool_purpose_input, ToolPurpose.actionRes("mobile_set_text"))
        assertEquals(
            ConversationR.string.tool_purpose_back,
            ToolPurpose.actionRes("mobile_system", """{"action":"back"}"""),
        )
        assertEquals(ConversationR.string.tool_purpose_open_link, ToolPurpose.actionRes("device_open_url"))
        assertEquals(ConversationR.string.tool_purpose_execute, ToolPurpose.actionRes("ui_future_action"))
        assertEquals(ConversationR.string.tool_purpose_execute, ToolPurpose.actionRes("custom_operation"))
        assertNull(ToolPurpose.target("""{"text":"private input","targetToken":"opaque-node-id"}"""))
    }

    @Test fun browserTitlesUseTheDestinationOrQueryAndOmitOpaqueHandles() {
        assertNull(ToolPurpose.target("""{"tabId":"tab-42","token":"node-7"}""", "browser_click"))
        assertEquals("Receipts", ToolPurpose.target("""{"tabId":"tab-42","query":"Receipts"}""", "browser_find"))
        val url = "https://example.com/report"
        assertEquals(url, ToolPurpose.target("""{"tabId":"tab-42","url":"$url"}""", "browser_navigate"))
    }

    @Test fun skillTitlesUseNamesAndResourceFilenames() {
        val bound = """{"source":"PROJECT","ownerId":"owner-1","name":"guide"}"""
        assertEquals("guide", ToolPurpose.target(bound, "skills_read"))
        assertEquals("guide", ToolPurpose.target("""{"skill":"guide"}""", "skills_scripts"))
        assertEquals("guide", ToolPurpose.target("""{"skill":"guide"}""", "skills_read"))
        val resource = """{"name":"guide","path":"references/intro.md"}"""
        assertEquals("intro.md", ToolPurpose.target(resource, "skills_read"))
        assertEquals(
            "intro.md",
            ToolPurpose.target("""{"skill":"guide","path":"references/intro.md"}""", "skills_read"),
        )
        assertNull(ToolPurpose.target("""{"source":"PROJECT","ownerId":"owner-1"}""", "skills_remove"))
    }

    @Test fun officeEditShowsTheOriginalOrNewCopyWithoutReplacementText() {
        val tool = "documents_edit"
        val original = """{"path":"scope:ws:source.docx","newText":"private"}"""
        val same = """{"path":"scope:ws:source.docx","filename":"source.docx"}"""
        for (arguments in listOf(original, same)) {
            assertEquals(ConversationR.string.tool_purpose_edit_office_original, ToolPurpose.actionRes(tool, arguments))
            assertEquals("source.docx", ToolPurpose.target(arguments, tool))
        }
        val copy = """{"path":"docs/source.docx","filename":"revised.docx","oldText":"private"}"""
        assertEquals(ConversationR.string.tool_purpose_edit_office_copy, ToolPurpose.actionRes(tool, copy))
        assertEquals("revised.docx", ToolPurpose.target(copy, tool))
        assertNull(ToolPurpose.target("""{"newText":"private"}""", tool))
    }

    @Test fun summaryUsesTargetRatherThanFileBodyOrCommand() {
        assertEquals("a.txt", ToolPurpose.target("""{"path":"a.txt","content":"private text"}"""))
        assertEquals("b.txt", ToolPurpose.target("""{"source":"a.txt","destination":"b.txt"}"""))
        assertNull(ToolPurpose.target("""{"command":"long command","content":"body"}"""))
        assertNull(ToolPurpose.target("invalid"))
    }

    @Test fun fileTitlesShowOnlyTheFilenameAndLeaveOtherTargetsIntact() {
        assertEquals("报告.txt", ToolPurpose.target("""{"path":"scope:ws-123:docs/报告.txt"}"""))
        assertEquals("报告.txt", ToolPurpose.target("""{"path":"docs/报告.txt"}"""))
        assertEquals("报告.txt", ToolPurpose.target("""{"source":"a/报告.txt","destination":"b/报告.txt"}"""))
        assertEquals(".", ToolPurpose.target("""{"path":"scope:ws-123:."}"""))
        val long = "scope:ws-123:" + "directory/".repeat(20) + "报告.txt"
        assertEquals("报告.txt", ToolPurpose.target("""{"path":"$long"}"""))
        assertEquals(
            "https://example.com/docs/report",
            ToolPurpose.target("""{"url":"https://example.com/docs/report"}"""),
        )
        assertEquals("docs/report", ToolPurpose.target("""{"query":"docs/report"}"""))
        val title = requireNotNull(ToolPurpose.target("""{"path":"docs/${"long-name".repeat(30)}.txt"}"""))
        org.junit.Assert.assertTrue(title.length <= 120)
        org.junit.Assert.assertTrue(title.endsWith(".txt"))
        org.junit.Assert.assertFalse(title.contains("docs/"))
    }
}
