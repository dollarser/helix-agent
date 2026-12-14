package com.hilex.app.goal

import com.hilex.app.chat.ToolModelResult
import com.hilex.core.model.ToolName
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalToolContractTest {
    @Test fun reportExplainsActiveTurnRequirementAndOrdinaryTaskCompletion() {
        val registry = ToolRegistry()
        GoalLifecycleTools.register(registry) { error("contract only") }
        val names = setOf("goal_create", "goal_get", "goal_update")
        assertEquals(names, registry.all().map { it.name.value }.toSet())
        assertEquals(names, GoalLifecycleTools.names)
        val update = requireNotNull(registry.resolveLatest(ToolName("goal_update")))
        assertTrue(update.description.contains("this turn is bound to an active persistent Goal"))
        assertTrue(update.description.contains("normal reply"))
        assertTrue(update.description.contains("goal.pending_change"))
        assertTrue(update.description.contains("no further Goal updates"))
        assertEquals(com.hilex.core.model.ToolOperationClass.METADATA, update.operationClass)
        assertEquals(com.hilex.tools.framework.Idempotency.NON_IDEMPOTENT, update.idempotency)
    }

    @Test fun lifecycleInputsExplainSourcesAndReportingRequirements() {
        val registry = ToolRegistry()
        GoalLifecycleTools.register(registry) { ToolExecutorResult.Completed(JsonObject(emptyMap())) }
        for (descriptor in registry.all()) {
            val properties = descriptor.inputSchema.getValue("properties").jsonObject
            properties.forEach { (name, schema) ->
                assertTrue("${descriptor.name.value}.$name", schema.jsonObject["description"] != null)
            }
        }
        val update = requireNotNull(registry.resolveLatest(ToolName("goal_update")))
        assertTrue(update.description.contains("No change grants tool permissions"))
        val args =
            Json
                .parseToJsonElement(
                    """{"goal_id":"g","revision":0,"action":"complete","summary":"Verified"}""",
                ).jsonObject
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(update.inputSchema, args))
        for (invalid in listOf(
            JsonObject(args - "goal_id"),
            JsonObject(args - "action"),
            JsonObject(args + ("action" to JsonPrimitive("active"))),
            JsonObject(args + ("status" to JsonPrimitive("complete"))),
            JsonObject(args + ("user_request" to JsonPrimitive("direct request"))),
            JsonObject(args + ("budgets" to Json.parseToJsonElement("""{"max_goal_rounds":5}"""))),
            JsonObject(args - "revision"),
            JsonObject(args + ("revision" to JsonPrimitive("0"))),
            JsonObject(args + ("revision" to JsonPrimitive(-1))),
            JsonObject(args + ("revision" to JsonPrimitive(0.5))),
            JsonObject(args + ("read_ref" to JsonPrimitive("turn/first"))),
        )) {
            assertTrue(ToolSchemaValidator.validate(update.inputSchema, invalid) is ToolSchemaValidation.Invalid)
        }
    }

    @Test fun createAcceptsOnlyObjectiveAndOptionalTopLevelBudget() {
        val registry = ToolRegistry()
        GoalLifecycleTools.register(registry) { ToolExecutorResult.Completed(JsonObject(emptyMap())) }
        val schema = requireNotNull(registry.resolveLatest(ToolName("goal_create"))).inputSchema
        val minimal = JsonObject(mapOf("objective" to JsonPrimitive("Review checklist")))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, minimal))
        val budget = JsonObject(mapOf("max_goal_rounds" to JsonPrimitive(5)))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, JsonObject(minimal + budget)))
        for (invalid in listOf(
            budget,
            JsonObject(minimal + ("budgets" to budget)),
            JsonObject(minimal + ("user_request" to JsonPrimitive("quoted request"))),
            JsonObject(minimal + ("max_goal_rounds" to JsonPrimitive(0))),
        )) {
            assertTrue(ToolSchemaValidator.validate(schema, invalid) is ToolSchemaValidation.Invalid)
        }
    }

    @Test fun largeGoalReadKeepsItsObservedIdentityInTheBoundedProjection() {
        val payload = """{"goal":{"id":"g","revision":17,"objective":"${"测".repeat(16_000)}"}}"""
        val projection = ToolModelResult.project("goal_get", payload, "turn/local")
        assertTrue(projection.length < payload.length)
        val identity =
            Json
                .parseToJsonElement(projection)
                .jsonObject
                .getValue("goal")
                .jsonObject
        assertEquals(JsonPrimitive("g"), identity["id"])
        assertEquals(JsonPrimitive(17), identity["revision"])
    }

    @Test fun outputContractSupportsNoGoalSnapshotsAndReportEchoes() {
        val empty = Json.parseToJsonElement("""{"goal":null}""")
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(GoalToolOutputSchema.forTool("goal_get"), empty),
        )
        val snapshot =
            Json.parseToJsonElement(
                """{"goal":{"id":"g","objective":"verify","state":"ACTIVE","revision":1,"armed":true,
            "pending_change":null,"last_outcome":null,"rounds_started":1,"model_calls":2,"tool_calls":3,
            "tokens":100,"runtime_millis":200,"max_goal_rounds":256,"blocker_code":null}}""",
            )
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(GoalToolOutputSchema.forTool("goal_get"), snapshot),
        )
        val report =
            Json.parseToJsonElement(
                """{"goal_id":"g","revision":1,"action":"in_progress","summary":"Verified progress"}""",
            )
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(GoalToolOutputSchema.forTool("goal_update"), report),
        )
        assertTrue(
            ToolSchemaValidator.validate(
                GoalToolOutputSchema.forTool("goal_get"),
                report,
            ) is ToolSchemaValidation.Invalid,
        )
        val bad = Json.parseToJsonElement("""{"goal":{"revision":"2"}}""")
        assertTrue(
            ToolSchemaValidator.validate(GoalToolOutputSchema.forTool("goal_get"), bad) is ToolSchemaValidation.Invalid,
        )
    }
}
