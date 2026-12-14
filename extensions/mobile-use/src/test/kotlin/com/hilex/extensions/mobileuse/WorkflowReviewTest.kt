package com.hilex.extensions.mobileuse

import com.hilex.core.policy.AutomationSessionScope
import com.hilex.extensions.mobileuse.tools.workflowReviewInstructions
import com.hilex.extensions.plugin.PluginReviewCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class WorkflowReviewTest {
    private val pkg = "org.example.app"
    private val dir = "scope:mobile-use:$pkg"
    private val path = "$dir/open-list.md"
    private val grant = AutomationSessionScope(setOf(pkg), emptySet(), 0, Instant.MAX)
    private val action =
        PluginReviewCall("mobile_click", true, """{"target":{"selector":{"package":"$pkg","text":"Open"}}}""") {
            """{"actionPackage":"$pkg"}"""
        }
    private val miss =
        PluginReviewCall("glob", true, """{"path":"$dir","pattern":"open-list.md"}""") {
            """{"path":"$dir","offset":0,"complete":true,"matches":[],"truncated":false}"""
        }
    private val read =
        PluginReviewCall("read", true, """{"path":"$path"}""") {
            """{"path":"$path","type":"file","offset":0,"eof":true,""" +
                """"text":"---\nname: open-list\ndescription: Open the list\n---\nOpen the list."}"""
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
            miss.copy(arguments = miss.arguments.replace("open-list", "Open*")),
            miss.copy(arguments = miss.arguments.dropLast(1) + ",\"offset\":2}"),
            miss.copy(result = { miss.result()!!.replace("\"complete\":true", "\"complete\":false") }),
            read.copy(result = { read.result()!!.replace("\"eof\":true", "\"eof\":false") }),
            read.copy(result = { read.result()!!.replace("open-list.md", "other.md") }),
            read.copy(succeeded = false),
        )) {
            assertDirectoryOffer(listOf(invalid, action))
        }
        val other =
            read.copy(arguments = read.arguments.replace("open-list", "other"), result = {
                read.result()!!.replace("open-list", "other")
            })
        assertNull(workflowReviewInstructions(grant, listOf(miss, other, action)))
        assertNull(workflowReviewInstructions(grant.copy(expiresAt = Instant.EPOCH), listOf(miss, action)))
        assertNull(workflowReviewInstructions(grant, listOf(miss, action.copy(arguments = "{}", result = { null }))))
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
            directory.copy(result = { directory.result()!!.replace("[]", "[\"existing.md\"]") }),
            directory.copy(result = { directory.result()!!.replace("true", "false") }),
            directory.copy(result = { directory.result()!!.replace("\"offset\":0", "\"offset\":1") }),
            glob.copy(arguments = glob.arguments.dropLast(1) + ",\"exclude\":[\"*.md\"]}"),
            glob.copy(result = { glob.result()!!.replace("[]", "[{}]") }),
        )) {
            assertDirectoryOffer(listOf(invalid, action))
        }
    }

    private fun assertDirectoryOffer(calls: List<PluginReviewCall>) {
        val offer = requireNotNull(workflowReviewInstructions(grant, calls))
        assertEquals(dir, offer.documentPath)
        assertEquals(setOf("read"), offer.tools)
    }

    @Test fun offersExplainHowToExtendAnExistingNoteOrCreateADistinctRoute() {
        val existing = requireNotNull(workflowReviewInstructions(grant, listOf(read, action)))
        val discovery = requireNotNull(workflowReviewInstructions(grant, listOf(action)))
        for (offer in listOf(existing, discovery)) {
            assertTrue(offer.instructions.contains("edit to add verified steps or success checks"))
            assertTrue(offer.instructions.contains("correct changed steps. Preserve the rest"))
        }
        assertTrue(discovery.instructions.contains("complete and empty, write one new .md file directly"))
        assertTrue(discovery.instructions.contains("distinct route, glob the exact new"))
    }

    @Test fun discoveryRequiresOneCurrentlyAuthorizedProvenPackage() {
        val receipt = action.copy(arguments = "{}", result = { """{"actionPackage":"$pkg"}""" })
        assertDirectoryOffer(listOf(action, receipt))
        val rootRead = read.copy(arguments = """{"path":"scope:mobile-use:."}""", succeeded = false)
        assertNull(workflowReviewInstructions(grant, listOf(rootRead)))
        assertDirectoryOffer(listOf(rootRead, action))
        val other = "org.example.other"
        for (unbound in listOf(
            action.copy(arguments = "{}", result = { null }),
            action.copy(arguments = """{"target":{"selector":{"package":"$other"}}}""", result = { null }),
            action.copy(result = { """{"actionPackage":"$other"}""" }),
            action.copy(arguments = "{}", result = { """{"observation":{"packageName":"$pkg"}}""" }),
        )) {
            assertNull(workflowReviewInstructions(grant, listOf(receipt, unbound)))
        }
        assertNull(workflowReviewInstructions(grant, listOf(action.copy(succeeded = false))))
        assertNull(workflowReviewInstructions(null, listOf(action)))
        assertNull(workflowReviewInstructions(grant.copy(expiresAt = Instant.EPOCH), listOf(action)))
        val phone = grant.copy(allowedPackages = emptySet(), allApplications = true, deniedPackages = setOf(pkg))
        assertNull(workflowReviewInstructions(phone, listOf(receipt)))
        assertNull(workflowReviewInstructions(phone, listOf(action.copy(arguments = """{"packageName":"../bad"}"""))))
    }

    @Test fun discoveryNeverReopensAfterAttemptedNoteMaintenance() {
        for (tool in listOf("write", "edit", "files_delete")) {
            for (success in listOf(true, false)) {
                val attempt =
                    read.copy(
                        name = tool,
                        succeeded = success,
                        arguments = read.arguments.replace(pkg, "org.other"),
                    )
                assertNull(workflowReviewInstructions(grant, listOf(attempt, action)))
            }
        }
        assertDirectoryOffer(listOf(read.copy(name = "write", arguments = """{"path":"task.md"}"""), action))
    }

    @Test fun discoveryBindsActionsToObservedTokensAndFrames() {
        val click = action.copy(name = "mobile_click", arguments = """{"target":{"ref":"node"}}""", result = { null })
        val snapshot =
            action.copy(
                name = "mobile_screen",
                result = { """{"view":"tree","packageName":"$pkg","nodes":[{"ref":"node"}]}""" },
            )
        assertDirectoryOffer(listOf(snapshot, click))
        assertNull(workflowReviewInstructions(grant, listOf(click, snapshot)))
        assertNull(workflowReviewInstructions(grant, listOf(snapshot)))
        val find = snapshot.copy(name = "mobile_find", arguments = "{}", result = { """{"nodes":[{"ref":"node"}]}""" })
        assertNull(workflowReviewInstructions(grant, listOf(snapshot, find, click)))
        assertNull(workflowReviewInstructions(grant, listOf(find.copy(arguments = action.arguments), click)))
        assertDirectoryOffer(
            listOf(find.copy(result = { """{"packageName":"$pkg","nodes":[{"ref":"node"}]}""" }), click),
        )
        val device =
            action.copy(
                name = "mobile_screen",
                arguments = """{"view":"summary"}""",
                result = { """{"view":"summary","packageName":"$pkg","frame":"f"}""" },
            )
        val capture =
            action.copy(
                name = "mobile_screen",
                arguments = """{"view":"image"}""",
                result = { """{"view":"image","packageName":"$pkg","frame":"g"}""" },
            )
        val gesture =
            action.copy(
                name = "mobile_swipe",
                arguments = """{"frame":"g","from":{"x":1,"y":1},"to":{"x":10,"y":10}}""",
            )
        assertDirectoryOffer(listOf(device, capture, gesture))
        assertNull(workflowReviewInstructions(grant, listOf(device, gesture)))
    }

    @Test fun tokenActionRequiresPriorSnapshotFromSamePackage() {
        val token = action.copy(name = "mobile_click", arguments = """{"target":{"ref":"test"}}""", result = { null })
        val snapshot =
            PluginReviewCall("mobile_screen", true, "{}") {
                """{"view":"tree","packageName":"$pkg","nodes":[{"ref":"test"}]}"""
            }
        assertNull(workflowReviewInstructions(grant, listOf(miss, token, snapshot)))
        assertEquals(path, workflowReviewInstructions(grant, listOf(miss, snapshot, token))?.documentPath)
    }
}
