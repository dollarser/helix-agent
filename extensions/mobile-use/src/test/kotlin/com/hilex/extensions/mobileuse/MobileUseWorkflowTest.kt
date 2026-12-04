package com.hilex.extensions.mobileuse

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.policy.AutomationSessionScope
import com.hilex.extensions.mobileuse.tools.MobileUseWorkflowTools
import com.hilex.extensions.mobileuse.tools.workflowReviewInstructions
import com.hilex.extensions.plugin.PluginReviewCall
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class MobileUseWorkflowTest {
    @get:Rule val folder = TemporaryFolder()
    private val pkg = "org.example.App"
    private val grant = AutomationSessionScope(setOf(pkg), emptySet(), 0, Instant.MAX)
    private val origin = ToolOrigin.PluginOrigin("mobile-use", "1", "mobile-use")
    private val store get() = MobileUseWorkflowStore(folder.root)
    private val tools get() = MobileUseWorkflowTools(origin, store, { grant }, { null })
    private val workflow =
        Json
            .parseToJsonElement(
                """{"packageName":"$pkg","goal":"创建笔记","markdown":"# 创建笔记\n\n1. 打开列表。\n2. 确认新建项可见。"}""",
            ).jsonObject
    private val saveArgs = JsonObject(workflow + ("expectedRevision" to JsonPrimitive("new")))

    private fun call(
        name: String,
        args: JsonObject,
    ) = ExecutableToolCall(
        "call",
        name,
        "1",
        args,
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.now().plusSeconds(10),
        NoCancellation,
        "session",
        authorizationScopeRef = grant.toScopeRef(),
    )

    @Test fun contractsRegisterOnlyReadAndPolicyControlledWrite() {
        val bindings = tools.bindings().associateBy { it.descriptor.name.value }
        assertEquals(setOf(MobileUseWorkflowTools.SAVE, MobileUseWorkflowTools.LOOKUP), bindings.keys)
        val save = bindings.getValue(MobileUseWorkflowTools.SAVE).descriptor
        val lookup = bindings.getValue(MobileUseWorkflowTools.LOOKUP).descriptor
        assertEquals(origin, save.origin)
        assertEquals(ToolOperationClass.LOCAL_MUTATION, save.operationClass)
        assertEquals(ToolOperationClass.READ_ONLY, lookup.operationClass)
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(save.inputSchema, saveArgs))
        assertTrue(
            ToolSchemaValidator.validate(
                save.inputSchema,
                JsonObject(saveArgs + ("body" to JsonPrimitive("literal"))),
            ) is ToolSchemaValidation.Invalid,
        )
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(
                lookup.inputSchema,
                JsonObject(
                    mapOf("packageName" to JsonPrimitive(pkg)),
                ),
            ),
        )
    }

    @Test fun crossConversationLookupReturnsCompleteRecipeAndOnlySamePackageCandidates() {
        val saved = tools.execute(call(MobileUseWorkflowTools.SAVE, saveArgs)) as ToolExecutorResult.Completed
        val exact = JsonObject(workflow.filterKeys { it in setOf("packageName", "goal") })
        val found =
            tools.execute(
                call(MobileUseWorkflowTools.LOOKUP, exact).copy(sessionId = "other"),
            ) as ToolExecutorResult.Completed
        assertEquals(workflow, found.output.jsonObject["workflow"])
        assertEquals(saved.output.jsonObject["revision"], found.output.jsonObject["revision"])
        store.save(
            JsonObject(
                workflow + ("packageName" to JsonPrimitive("org.other")) + ("goal" to JsonPrimitive("other-goal")),
            ),
            "new",
        ) {}
        listOf(null, "create-note").forEach { goal ->
            val missing = store.lookup(pkg, goal) {}
            assertEquals("missing", missing.text("status"))
            assertEquals(listOf(JsonPrimitive("创建笔记")), missing.getValue("candidates").jsonArray)
            assertFalse("workflow" in missing)
        }
    }

    @Test fun reviewRequiresScopedMissAndActionAndSkipsFoundSavedOrDeniedRoutes() {
        val lookup =
            PluginReviewCall(
                MobileUseWorkflowTools.LOOKUP,
                true,
                """{"packageName":"$pkg"}""",
            ) { """{"status":"missing"}""" }
        val action = PluginReviewCall("ui_click_match", true, """{"packageName":"$pkg"}""") { null }
        val scoped = lookup.copy(arguments = """{"packageName":"$pkg","goal":"Open Recent Notes"}""")
        val token = action.copy(name = "ui_click", arguments = """{"token":"unique"}""")
        val snapshot =
            PluginReviewCall("ui_snapshot", true, "{}") {
                """{"packageName":"$pkg","nodes":[{"token":"unique"}]}"""
            }
        assertEquals(null, workflowReviewInstructions(grant, listOf(scoped, token)))
        val observed = requireNotNull(workflowReviewInstructions(grant, listOf(scoped, snapshot, token)))
        assertEquals(JsonPrimitive("Open Recent Notes"), observed.requiredArguments["goal"])
        assertEquals(JsonPrimitive(pkg), observed.requiredArguments["packageName"])
        assertEquals(JsonPrimitive("new"), observed.requiredArguments["expectedRevision"])
        val facts = listOf(lookup, action)
        val instructions = requireNotNull(workflowReviewInstructions(grant, facts))
        assertTrue(
            instructions.instructions.contains(pkg) && instructions.instructions.contains(MobileUseWorkflowTools.SAVE),
        )
        assertEquals(null, workflowReviewInstructions(grant, listOf(lookup, action.copy(arguments = "{}"))))
        val different = action.copy(arguments = """{"packageName":"org.other"}""")
        assertEquals(null, workflowReviewInstructions(grant, listOf(lookup, different)))
        assertEquals(null, workflowReviewInstructions(null, facts))
        assertEquals(null, workflowReviewInstructions(grant.copy(expiresAt = Instant.EPOCH), facts))
        assertEquals(null, workflowReviewInstructions(grant.copy(allowedPackages = setOf("org.other")), facts))
        assertEquals(null, workflowReviewInstructions(grant, listOf(lookup)))
        assertEquals(null, workflowReviewInstructions(grant, listOf(lookup, action.copy(succeeded = false))))
        assertEquals(
            null,
            workflowReviewInstructions(grant, facts + lookup.copy(result = { """{"status":"found"}""" })),
        )
        assertEquals(null, workflowReviewInstructions(grant, facts + action.copy(name = MobileUseWorkflowTools.SAVE)))
        assertEquals(null, workflowReviewInstructions(grant, facts + lookup.copy(succeeded = false)))
    }

    @Test fun markdownIsStoredVerbatimWithSafeNamesAndNfcTitleIdentity() {
        val rawTitle = " ../目录/📝 Cafe\u0301 "
        val title = "../目录/📝 Café"
        val body = "# 创建笔记\n\n1. 打开列表。\r\n---\n确认结果。\n"
        val args = JsonObject(saveArgs + mapOf("goal" to JsonPrimitive(rawTitle), "markdown" to JsonPrimitive(body)))
        val saved = tools.execute(call(MobileUseWorkflowTools.SAVE, args)) as ToolExecutorResult.Completed
        val file = folder.root.listFiles()!!.single()
        assertTrue(file.name.matches(Regex("[0-9a-f]{64}-[0-9a-f]{64}\\.md")))
        assertEquals(body, file.readText().split('\n', limit = 4).last())
        val entry = store.list().single()
        assertEquals(title, entry.goal)
        assertEquals(body, entry.markdown)
        listOf(rawTitle, title).forEach { query ->
            val found = store.lookup(pkg, query) {}
            assertEquals(saved.output.jsonObject["revision"], found["revision"])
            assertEquals(title, found.getValue("workflow").jsonObject.text("goal"))
            assertEquals(body, found.getValue("workflow").jsonObject.text("markdown"))
            val descriptor =
                tools
                    .bindings()
                    .single { it.descriptor.name.value == MobileUseWorkflowTools.LOOKUP }
                    .descriptor
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, found))
        }
    }

    @Test fun invalidContentIsNeitherEchoedNorSavedAndDeniedPackagesRemainIsolated() {
        val revision = store.save(workflow, "new") {}
        val before = store.list()
        val args = JsonObject(saveArgs + ("expectedRevision" to JsonPrimitive(revision)))
        val invalid = listOf("account@example.com", "PaSsWoRd entry", "sk-" + "a".repeat(20), "验证码", "\u0000", " ")
        for (key in listOf("goal", "markdown")) {
            for (value in invalid + "A".repeat(if (key == "goal") 97 else 4097)) {
                val bad = JsonObject(args + (key to JsonPrimitive(value)))
                val failure = tools.execute(call(MobileUseWorkflowTools.SAVE, bad)) as ToolExecutorResult.Failed
                assertTrue(failure.sideEffectFree && !failure.requiresReview)
                assertEquals(JsonPrimitive(true), failure.auditDetail?.get("saveInputRejected"))
                assertEquals("WORKFLOW_INVALID", failure.detail)
                assertEquals(before, store.list())
            }
        }
        val query = JsonObject(mapOf("packageName" to JsonPrimitive(pkg), "goal" to JsonPrimitive(invalid.first())))
        assertTrue(store.lookup(pkg, invalid.first()) {}.text("hint").contains("candidate"))
        val outside = JsonObject(query + ("packageName" to JsonPrimitive("org.other")))
        val denied = tools.execute(call(MobileUseWorkflowTools.LOOKUP, outside)) as ToolExecutorResult.Failed
        assertEquals("WORKFLOW_TARGET_NOT_AUTHORIZED", denied.detail)
    }

    @Test fun oldSnapshotsAreIgnoredAndLinksCannotRetargetReadsWritesOrDeletes() {
        folder.root.resolve("snapshot.json").writeText("old fixture")
        assertTrue(store.list().isEmpty())
        store.save(workflow, "new") {}
        val entry = store.list().single()
        val file =
            folder.root
                .listFiles()!!
                .single { it.extension == "md" }
                .toPath()
        val target = file.resolveSibling("outside")
        Files.move(file, target)
        Files.createSymbolicLink(file, target)
        val before = Files.readAllBytes(target)
        val failed = tools.execute(call(MobileUseWorkflowTools.LOOKUP, JsonObject(workflow - "markdown")))
        assertEquals("WORKFLOW_STORAGE_ERROR", (failed as ToolExecutorResult.Failed).detail)
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { store.save(workflow, entry.revision) {} }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { store.delete(entry) }
        assertTrue(before.contentEquals(Files.readAllBytes(target)))
    }

    @Test fun failureBeforeReplacePreservesPublishedDocumentAndCleansTemporaryFile() {
        val revision = store.save(workflow, "new") {}
        val before = store.list().single()
        var checks = 0
        org.junit.Assert.assertThrows(WorkflowRejected::class.java) {
            store.save(JsonObject(workflow + ("markdown" to JsonPrimitive("Changed"))), revision) {
                if (++checks == 2) throw WorkflowRejected("REVOKED")
            }
        }
        assertEquals(2, checks)
        assertEquals(listOf(before), store.list())
        assertEquals(listOf("md"), folder.root.listFiles()!!.map { it.extension })
    }

    @Test fun managementAndStaleToolWritesCannotClobberCompetingRevisions() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results =
                pool
                    .invokeAll(
                        List(2) {
                            Callable { tools.execute(call(MobileUseWorkflowTools.SAVE, saveArgs)) }
                        },
                    ).map { it.get() }
            assertEquals(1, results.filterIsInstance<ToolExecutorResult.Completed>().size)
            assertEquals(
                "WORKFLOW_REVISION_CONFLICT",
                results.filterIsInstance<ToolExecutorResult.Failed>().single().detail,
            )
        } finally {
            pool.shutdownNow()
        }
        val old = store.list().single()
        val updated = store.save(workflow, old.revision) {}
        assertFalse(store.delete(old))
        assertTrue(store.delete(store.list().single()))
        val fresh = store.save(workflow, "new") {}
        assertTrue(fresh != updated && fresh != old.revision)
        assertFalse(store.delete(old))
    }

    @Test fun revocationDeniedPackageCancellationAndDeadlineDoNotPublish() {
        val save = call(MobileUseWorkflowTools.SAVE, saveArgs)
        val whole = grant.copy(allowedPackages = emptySet(), allApplications = true, deniedPackages = setOf(pkg))
        val denied = MobileUseWorkflowTools(origin, store, { whole }, { null })
        assertTrue(denied.execute(save.copy(authorizationScopeRef = whole.toScopeRef())) is ToolExecutorResult.Failed)
        assertTrue(tools.execute(save.copy(authorizationScopeRef = null)) is ToolExecutorResult.Failed)
        assertTrue(tools.execute(save.copy(deadline = Instant.EPOCH)) is ToolExecutorResult.TimedOutWithEffectTruth)
        val expired = grant.copy(expiresAt = Instant.EPOCH)
        val expiredTools = MobileUseWorkflowTools(origin, store, { expired }, { null })
        val refusal = expiredTools.execute(save.copy(authorizationScopeRef = expired.toScopeRef()))
        assertEquals("WORKFLOW_TARGET_NOT_AUTHORIZED", (refusal as ToolExecutorResult.Failed).detail)
        var active = true
        val revoking =
            MobileUseWorkflowTools(origin, store, { if (active) grant.also { active = false } else null }, { null })
        assertTrue(revoking.execute(save) is ToolExecutorResult.Failed)
        val cancelling =
            object : CancelSignal {
                var checks = 0

                override fun isCancelled() = ++checks >= 2
            }
        assertTrue(tools.execute(save.copy(cancel = cancelling)) is ToolExecutorResult.CancelledWithEffectTruth)
        assertTrue(store.list().isEmpty())
    }

    @Test fun malformedAndSensitiveInputsAreRejectedAndCapacityIsBounded() {
        val save = call(MobileUseWorkflowTools.SAVE, saveArgs)
        val legacy = JsonObject(saveArgs - "markdown" + ("steps" to JsonPrimitive("old")))
        assertTrue(tools.execute(save.copy(args = legacy)) is ToolExecutorResult.Failed)
        repeat(MobileUseWorkflowStore.MAX_PER_PACKAGE) { index ->
            store.save(
                JsonObject(
                    workflow + ("goal" to JsonPrimitive("goal-" + "a".repeat(index / 26 + 1) + ('a' + index % 26))),
                ),
                "new",
            ) {}
        }
        assertEquals("WORKFLOW_PACKAGE_FULL", (tools.execute(save) as ToolExecutorResult.Failed).detail)
        assertEquals(
            MobileUseWorkflowStore.MAX_PER_PACKAGE,
            store
                .lookup(pkg, null) {}
                .getValue("candidates")
                .jsonArray.size,
        )
    }
}
