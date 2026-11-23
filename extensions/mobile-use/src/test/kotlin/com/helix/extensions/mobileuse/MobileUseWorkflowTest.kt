package com.helix.extensions.mobileuse

import com.helix.core.model.CancelSignal
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.NoCancellation
import com.helix.core.model.ToolOperationClass
import com.helix.core.policy.AutomationSessionScope
import com.helix.extensions.mobileuse.tools.MobileUseWorkflowTools
import com.helix.extensions.mobileuse.tools.workflowReviewInstructions
import com.helix.extensions.plugin.PluginReviewCall
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ToolExecutorResult
import com.helix.tools.framework.ToolOrigin
import com.helix.tools.framework.ToolSchemaValidation
import com.helix.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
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
                """{"packageName":"$pkg","goal":"add-note","versionCode":"unknown",
                    "steps":[{"action":"fill","role":"note-field","arg":"arg1"}],
                    "verify":{"predicate":"matches","role":"saved-note","arg":"arg1"}}""",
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
            assertEquals(listOf(JsonPrimitive("add-note")), missing.getValue("candidates").jsonArray)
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
        assertEquals(JsonPrimitive("open-recent-notes"), observed.requiredArguments["goal"])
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

    @Test fun phraseAndHyphenatedGoalShareOneManagedRevision() {
        val phrase = "Open Recent Notes"
        val key = "open-recent-notes"
        val padded = phrase.replace(" ", "\t  ").padStart(MobileWorkflowFormat.MAX_TERM_INPUT)
        val schemas = tools.bindings().associate { it.descriptor.name.value to it.descriptor.inputSchema }

        fun execute(
            name: String,
            args: JsonObject,
        ): ToolExecutorResult {
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schemas.getValue(name), args))
            return tools.execute(call(name, args))
        }

        fun save(
            goal: String,
            expected: String,
        ) = execute(
            MobileUseWorkflowTools.SAVE,
            JsonObject(
                saveArgs + mapOf("goal" to JsonPrimitive(goal), "expectedRevision" to JsonPrimitive(expected)),
            ),
        )

        fun lookup(goal: String) =
            execute(
                MobileUseWorkflowTools.LOOKUP,
                JsonObject(mapOf("packageName" to JsonPrimitive(pkg), "goal" to JsonPrimitive(goal))),
            ) as ToolExecutorResult.Completed

        assertEquals(17, phrase.length)
        val oversized = JsonObject(saveArgs + ("goal" to JsonPrimitive(" $padded")))
        assertTrue(
            ToolSchemaValidator.validate(schemas.getValue(MobileUseWorkflowTools.SAVE), oversized) is
                ToolSchemaValidation.Invalid,
        )
        val saved = save(padded, "new") as ToolExecutorResult.Completed
        val entry = store.list().single()
        assertEquals(key, entry.goal)
        assertEquals(key, entry.workflow.text("goal"))
        assertEquals(listOf(JsonPrimitive(key)), store.lookup(pkg, null) {}.getValue("candidates").jsonArray)
        listOf(phrase, key, padded).forEach {
            val hit = lookup(it).output.jsonObject
            assertEquals(entry.workflow, hit["workflow"])
            assertEquals(saved.output.jsonObject["revision"], hit["revision"])
        }
        assertEquals("WORKFLOW_REVISION_CONFLICT", (save(key, "new") as ToolExecutorResult.Failed).detail)
        assertTrue(save(phrase, entry.revision) is ToolExecutorResult.Completed)
        assertFalse(store.delete(entry))
        assertTrue(store.delete(store.list().single().copy(goal = phrase)))
    }

    @Test fun invalidOptionalGoalsDiscoverOnlyAuthorizedCandidatesAndCannotBeSaved() {
        store.save(workflow, "new") {}
        val other = "org.other"
        val otherFields = mapOf("packageName" to JsonPrimitive(other), "goal" to JsonPrimitive("other-goal"))
        store.save(JsonObject(workflow + otherFields), "new") {}
        val before = store.list()
        val invalidGoals =
            listOf("", "Enter PaSsWoRd", "account@example.com", "a".repeat(29), "use--notes", "open\nnotes", "Key")
        invalidGoals.forEach { invalid ->
            val goal = JsonPrimitive(invalid)
            val query = JsonObject(mapOf("packageName" to JsonPrimitive(pkg), "goal" to goal))
            val result = tools.execute(call(MobileUseWorkflowTools.LOOKUP, query)) as ToolExecutorResult.Completed
            val miss = result.output.jsonObject
            assertEquals("missing", miss.text("status"))
            assertEquals(listOf(JsonPrimitive("add-note")), miss.getValue("candidates").jsonArray)
            assertTrue(miss.text("hint").contains("candidate"))
            val outside = JsonObject(query + ("packageName" to JsonPrimitive(other)))
            val denied = tools.execute(call(MobileUseWorkflowTools.LOOKUP, outside))
            assertEquals("WORKFLOW_TARGET_NOT_AUTHORIZED", (denied as ToolExecutorResult.Failed).detail)
            val rejected = tools.execute(call(MobileUseWorkflowTools.SAVE, JsonObject(saveArgs + ("goal" to goal))))
            assertTrue((rejected as ToolExecutorResult.Failed).detail.contains("English words"))
        }
        assertEquals(before, store.list())
    }

    @Test fun observedVersionPageRecipeSurvivesSaveAndFreshStoreLookup() {
        val input =
            Json
                .parseToJsonElement(
                    """{"expectedRevision":"new","goal":"version page","packageName":"$pkg","versionCode":"unknown",
                "steps":[{"action":"click","role":"menu button"},{"action":"click","role":"settings"},
                {"action":"scroll","arg":"arg1","role":"settings list"},{"action":"click","role":"about Chrome"}],
                "verify":{"arg":"arg1","predicate":"contains","role":"app version"}}""",
                ).jsonObject
        val save = tools.bindings().single { it.descriptor.name.value == MobileUseWorkflowTools.SAVE }
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(save.descriptor.inputSchema, input))
        val receipt = tools.execute(call(MobileUseWorkflowTools.SAVE, input)) as ToolExecutorResult.Completed
        val found = MobileUseWorkflowStore(folder.root).lookup(pkg, "version-page") {}
        assertEquals(receipt.output.jsonObject["revision"], found["revision"])
        val route = found.getValue("workflow").jsonObject
        assertEquals("version-page", route.text("goal"))
        assertEquals(
            listOf("menu-button", "settings", "settings-list", "about-chrome"),
            route.getValue("steps").jsonArray.map { it.jsonObject.text("role") },
        )
        assertEquals("app-version", route.getValue("verify").jsonObject.text("role"))
    }

    @Test fun saveAndLookupUseCanonicalStepAndVerificationRoles() {
        val bindings = tools.bindings().associateBy { it.descriptor.name.value }
        val raw = " ".repeat(32) + "A".repeat(32)
        val input =
            Json
                .parseToJsonElement(
                    saveArgs
                        .toString()
                        .replace("note-field", "Recent Notes List")
                        .replace("saved-note", raw),
                ).jsonObject
        val save = bindings.getValue(MobileUseWorkflowTools.SAVE).descriptor
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(save.inputSchema, input))
        assertTrue(tools.execute(call(MobileUseWorkflowTools.SAVE, input)) is ToolExecutorResult.Completed)
        val query = JsonObject(workflow.filterKeys { it in setOf("goal", "packageName") })
        val found = tools.execute(call(MobileUseWorkflowTools.LOOKUP, query)) as ToolExecutorResult.Completed
        val lookup = bindings.getValue(MobileUseWorkflowTools.LOOKUP).descriptor
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(lookup.outputSchema, found.output))
        val canonical =
            found.output.jsonObject
                .getValue("workflow")
                .jsonObject
        assertEquals(
            "recent-notes-list",
            canonical
                .getValue("steps")
                .jsonArray
                .single()
                .jsonObject
                .text("role"),
        )
        assertEquals("a".repeat(32), canonical.getValue("verify").jsonObject.text("role"))
        assertEquals("arg1", canonical.getValue("verify").jsonObject.text("arg"))
        assertEquals(canonical, store.list().single().workflow)
    }

    @Test fun invalidRolesIdentifyLocationWithoutEchoOrWrite() {
        val revision = store.save(workflow, "new") {}
        val before = store.list()
        val args = JsonObject(saveArgs + ("expectedRevision" to JsonPrimitive(revision)))
        for ((old, location) in listOf("note-field" to "steps[0].role", "saved-note" to "verify.role")) {
            for (value in listOf(
                JsonPrimitive("PassWord Entry"),
                JsonPrimitive("a".repeat(33)),
                JsonPrimitive(" ".repeat(64) + "A"),
                JsonPrimitive("a.b"),
                JsonPrimitive(123),
                JsonNull,
            )) {
                val raw = args.toString().replace(JsonPrimitive(old).toString(), value.toString())
                val bad = Json.parseToJsonElement(raw).jsonObject
                val result = tools.execute(call(MobileUseWorkflowTools.SAVE, bad)) as ToolExecutorResult.Failed
                assertEquals(JsonPrimitive(true), result.auditDetail?.get("saveInputRejected"))
                assertTrue(result.sideEffectFree && !result.requiresReview)
                assertTrue(result.detail.contains(location) && result.detail.contains("English words"))
                assertFalse(result.detail.contains(value.content))
                assertEquals(before, store.list())
            }
        }
        for ((old, bad) in listOf("fill" to "Fill", "matches" to "Match Value", "arg1" to "Arg1")) {
            val invalid = Json.parseToJsonElement(args.toString().replace(old, bad)).jsonObject
            assertTrue(tools.execute(call(MobileUseWorkflowTools.SAVE, invalid)) is ToolExecutorResult.Failed)
            assertEquals(before, store.list())
        }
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
        listOf("fill/note-field", "password-field", "account@example.com", "arg9").forEach { unsafe ->
            val bad = Json.parseToJsonElement(saveArgs.toString().replace("note-field", unsafe)).jsonObject
            assertTrue(tools.execute(save.copy(args = bad)) is ToolExecutorResult.Failed)
        }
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
