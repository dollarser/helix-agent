package com.hilex.extensions.mobileuse

import com.hilex.core.policy.AutomationSessionScope
import com.hilex.extensions.mobileuse.tools.workflowReviewInstructions
import com.hilex.extensions.plugin.PluginReviewCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class WorkflowReviewTest {
    private val pkg = "org.example.app"
    private val dir = "scope:mobile-use:$pkg"
    private val path = "$dir/Open list.md"
    private val grant = AutomationSessionScope(setOf(pkg), emptySet(), 0, Instant.MAX)
    private val action = PluginReviewCall("ui_click_match", true, """{"packageName":"$pkg"}""") { null }
    private val miss =
        PluginReviewCall("glob", true, """{"path":"$dir","pattern":"Open list.md"}""") {
            """{"path":"$dir","offset":0,"complete":true,"matches":[],"truncated":false}"""
        }
    private val read =
        PluginReviewCall("read", true, """{"path":"$path"}""") {
            """{"path":"$path","type":"file","offset":0,"eof":true,"text":"# Open list"}"""
        }

    @Test fun exactEmptySearchOnlyOffersCreationAndFullReadOffersMaintenance() {
        val offer = requireNotNull(workflowReviewInstructions(grant, listOf(miss, action)))
        assertEquals(path, offer.documentPath)
        assertEquals(setOf("write"), offer.tools)
        val existing = requireNotNull(workflowReviewInstructions(grant, listOf(read, action)))
        assertEquals(path, existing.documentPath)
        assertEquals(setOf("edit", "files_delete"), existing.tools)
        for (tool in listOf("write", "edit", "files_delete")) {
            val attempted = read.copy(name = tool, succeeded = false)
            assertNull(workflowReviewInstructions(grant, listOf(read, action, attempted)))
        }
    }

    @Test fun partialOrAmbiguousEvidenceDoesNotIdentifyADocument() {
        for (invalid in listOf(
            miss.copy(arguments = miss.arguments.replace("Open list", "Open*")),
            miss.copy(arguments = miss.arguments.dropLast(1) + ",\"offset\":2}"),
            miss.copy(result = { miss.result()!!.replace("\"complete\":true", "\"complete\":false") }),
            read.copy(result = { read.result()!!.replace("\"eof\":true", "\"eof\":false") }),
            read.copy(result = { read.result()!!.replace("Open list.md", "Other.md") }),
            read.copy(succeeded = false),
        )) {
            assertNull(workflowReviewInstructions(grant, listOf(invalid, action)))
        }
        val other =
            read.copy(arguments = read.arguments.replace("Open list", "Other"), result = {
                read.result()!!.replace("Open list", "Other")
            })
        assertNull(workflowReviewInstructions(grant, listOf(miss, other, action)))
        assertNull(workflowReviewInstructions(grant.copy(expiresAt = Instant.EPOCH), listOf(miss, action)))
        assertNull(workflowReviewInstructions(grant, listOf(miss, action.copy(arguments = "{}"))))
    }

    @Test fun completeEmptyDirectorySupportsNamingOneNewDocument() {
        val directory =
            PluginReviewCall("read", true, """{"path":"$dir","offset":0,"maxEntries":40}""") {
                """{"type":"directory","path":"$dir","entries":[],"offset":0,"nextOffset":0,"eof":true}"""
            }
        val glob = miss.copy(arguments = """{"path":"$dir","pattern":"*.md","offset":0,"maxResults":40}""")
        for (empty in listOf(directory, glob)) {
            val offer = requireNotNull(workflowReviewInstructions(grant, listOf(empty, action)))
            assertEquals(dir, offer.documentPath)
            assertEquals(setOf("write"), offer.tools)
            assertEquals(path, workflowReviewInstructions(grant, listOf(empty, read, action))?.documentPath)
            assertNull(workflowReviewInstructions(grant, listOf(empty)))
            assertNull(workflowReviewInstructions(grant, listOf(empty, action, read.copy(name = "write"))))
        }
        for (invalid in listOf(
            directory.copy(result = { directory.result()!!.replace("[]", "[\"Existing.md\"]") }),
            directory.copy(result = { directory.result()!!.replace("true", "false") }),
            directory.copy(result = { directory.result()!!.replace("\"offset\":0", "\"offset\":1") }),
            glob.copy(arguments = glob.arguments.dropLast(1) + ",\"exclude\":[\"*.md\"]}"),
            glob.copy(result = { glob.result()!!.replace("[]", "[{}]") }),
        )) {
            assertNull(workflowReviewInstructions(grant, listOf(invalid, action)))
        }
    }

    @Test fun tokenActionRequiresPriorSnapshotFromSamePackage() {
        val token = action.copy(name = "ui_click", arguments = """{"token":"test"}""")
        val snapshot =
            PluginReviewCall("ui_snapshot", true, "{}") {
                """{"packageName":"$pkg","nodes":[{"token":"test"}]}"""
            }
        assertNull(workflowReviewInstructions(grant, listOf(miss, token, snapshot)))
        assertEquals(path, workflowReviewInstructions(grant, listOf(miss, snapshot, token))?.documentPath)
    }
}
