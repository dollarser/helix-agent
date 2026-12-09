package com.hilex.app.plan

import com.hilex.core.agent.ModeDecision
import com.hilex.core.agent.ModePolicy
import com.hilex.core.agent.ToolModeProfile
import com.hilex.core.model.AgentMode
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.PlanId
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.storage.dao.PlanDao
import com.hilex.core.storage.entity.PlanEntity
import com.hilex.core.storage.repository.PlanRepository
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Unit tests for the `plan_submit` built-in tool (research doc section 4.3; HX2-05): the
 * contract facts, the executor's persist-REVIEW_REQUIRED behavior and its fail-closed exits,
 * over a hand-written [PlanDao] fake — no dispatcher, no Room.
 */
class PlanToolsTest {
    private val fakeDao = FakePlanDao()

    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()
    private val plans by lazy { PlanRepository(fakeDao, folder.root.toPath()) }
    private var nextId = 0
    private val idGenerator: () -> String = { "plan-${++nextId}" }

    @Test fun modelKeepsClosedStepObjectsAndTheirDescriptionField() {
        val model = PlanTools.descriptor().modelInputSchema
        val steps =
            model
                .getValue("properties")
                .jsonObject
                .getValue("steps")
                .jsonObject
        val step = steps.getValue("items").jsonObject
        assertEquals(JsonPrimitive(false), step["additionalProperties"])
        assertEquals(setOf("title", "description"), step.getValue("properties").jsonObject.keys)
        assertTrue("minItems" !in steps && "additionalProperties" !in model)
    }

    private fun args(
        steps: List<JsonObject> =
            listOf(
                step("Read the spec"),
                step("Write the migration"),
            ),
        objective: String = "Migrate the storage layer",
        acceptanceCriteria: List<JsonPrimitive> = listOf(JsonPrimitive("rows survive a schema migration")),
        assumptions: List<JsonPrimitive> = emptyList(),
        risks: List<JsonPrimitive> = emptyList(),
    ): JsonObject =
        buildJsonObject {
            put("objective", JsonPrimitive(objective))
            put("steps", JsonArray(steps))
            put("acceptanceCriteria", JsonArray(acceptanceCriteria))
            if (assumptions.isNotEmpty()) {
                put("assumptions", JsonArray(assumptions))
            }
            if (risks.isNotEmpty()) {
                put("risks", JsonArray(risks))
            }
        }

    private fun step(
        title: String,
        description: String = "do $title",
    ) = buildJsonObject {
        put("title", JsonPrimitive(title))
        put("description", JsonPrimitive(description))
    }

    private fun call(
        args: JsonObject,
        cancel: CancelSignal = NoCancellation,
    ) = ExecutableToolCall(
        toolCallId = "tc-1",
        toolName = PlanTools.NAME,
        toolVersion = "2",
        args = args,
        executionTarget = ExecutionTargetType.LOCAL_ANDROID,
        deadline = Instant.now().plusSeconds(30),
        cancel = cancel,
        sessionId = "s1",
        turnId = "t1",
    )

    // --- the contract ---

    @Test
    fun theContractIsAMetadataL0ControlToolAdmittedByPlanMode() {
        val d = PlanTools.descriptor() // construction also enforces the ToolSchema subset
        assertEquals(ToolName("plan_submit"), d.name)
        assertEquals(ToolVersion(1), d.version)
        assertEquals(ToolOperationClass.METADATA, d.operationClass)
        assertTrue(d.origin is ToolOrigin.BuiltInOrigin)
        // Plan mode admits READ_ONLY or METADATA at dynamic risk <= L1 (core:agent ModePolicy):
        // the structured plan-submission tool is a distinct METADATA op, not a disguised READ_ONLY.
        assertTrue(
            ModePolicy.evaluate(
                AgentMode.PLAN,
                ToolModeProfile(ToolOperationClass.METADATA),
            ) is ModeDecision.Allowed,
        )
    }

    // --- the executor: persist REVIEW_REQUIRED, return the binding facts ---

    @Test
    fun aSuccessfulSubmitPersistsTheArtifactReviewRequiredAndReturnsItsFacts() {
        val executor = PlanTools.executor(plans, idGenerator)
        val result = executor.execute(call(args(assumptions = listOf(JsonPrimitive("single writer")))))

        val completed =
            result as? ToolExecutorResult.Completed
                ?: throw AssertionError("expected Completed, got $result")
        val saved = fakeDao.saved ?: throw AssertionError("no plan row was written")
        assertEquals("READY", saved.state)
        assertNull(saved.evidenceRef)
        assertEquals("plan-1", saved.id)
        assertEquals(2, plans.resolve(saved.id).steps.size)
        assertEquals("Read the spec", plans.resolve(saved.id).steps[0].title)

        val output = completed.output as JsonObject
        assertEquals(saved.id, (output["planId"] as JsonPrimitive).content)
        val receiptKeys = setOf("planId", "hash", "state")
        assertEquals(receiptKeys, output.keys)
        val schema = PlanTools.descriptor().outputSchema
        assertEquals(receiptKeys, (schema.getValue("properties") as JsonObject).keys)
        assertEquals(receiptKeys.map(::JsonPrimitive).toSet(), (schema.getValue("required") as JsonArray).toSet())
        assertEquals(JsonPrimitive(false), schema.getValue("additionalProperties"))
        assertEquals(1, saved.version)
        assertEquals(
            buildJsonObject {
                put("planId", JsonPrimitive(saved.id))
                put("version", JsonPrimitive(saved.version))
                put("hash", JsonPrimitive(saved.hash))
            },
            completed.auditDetail,
        )
        assertEquals(saved.hash, (output["hash"] as JsonPrimitive).content)
        assertEquals("READY", (output["state"] as JsonPrimitive).content)
    }

    @Test
    fun aPlanThatViolatesTheDomainBoundsFailsSideEffectFreeWithoutWritingARow() {
        val executor = PlanTools.executor(plans, idGenerator)
        val result = executor.execute(call(args(steps = emptyList())))

        val failed =
            result as? ToolExecutorResult.Failed
                ?: throw AssertionError("expected Failed, got $result")
        assertTrue(failed.sideEffectFree)
        assertNull(fakeDao.saved)
    }

    @Test
    fun aMissingRequiredFieldFailsSideEffectFree() {
        val executor = PlanTools.executor(plans, idGenerator)
        val noCriteria =
            buildJsonObject {
                put("objective", JsonPrimitive("o"))
                put("steps", JsonArray(listOf(step("s"))))
            }
        val result = executor.execute(call(noCriteria))
        val failed =
            result as? ToolExecutorResult.Failed
                ?: throw AssertionError("expected Failed, got $result")
        assertTrue(failed.sideEffectFree)
        assertNull(fakeDao.saved)
    }

    @Test
    fun aStorageFailureFailsWithTheSafeLabelAndIsNotSideEffectFree() {
        fakeDao.failInsert = true
        val executor = PlanTools.executor(plans, idGenerator)
        val result = executor.execute(call(args()))
        val failed =
            result as? ToolExecutorResult.Failed
                ?: throw AssertionError("expected Failed, got $result")
        assertEquals("the plan could not be stored", failed.detail)
        assertTrue(!failed.sideEffectFree)
    }

    @Test fun invalidArgumentAfterPublicationIsNotMisreportedAsValidationWithoutEffects() {
        fakeDao.invalidInsert = true
        val result = PlanTools.executor(plans, idGenerator).execute(call(args())) as ToolExecutorResult.Failed
        assertTrue(!result.sideEffectFree)
        assertEquals("the plan could not be stored", result.detail)
        assertEquals("plan-1", (result.auditDetail?.get("planId") as JsonPrimitive).content)
        assertNull(fakeDao.saved)
        assertTrue(folder.root.resolve("plans/plan-1.json").isFile)
    }

    @Test
    fun aCancelledCallIsCancelled() {
        val executor = PlanTools.executor(plans, idGenerator)
        val result =
            executor.execute(
                call(
                    args(),
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled(): Boolean = true
                        },
                ),
            )
        assertTrue(result is ToolExecutorResult.Cancelled)
    }

    private class FakePlanDao : PlanDao {
        var saved: PlanEntity? = null
        var failInsert: Boolean = false
        var invalidInsert: Boolean = false

        override fun insert(plan: PlanEntity) {
            require(!invalidInsert) { "synthetic storage detail" }
            if (failInsert) {
                check(false) { "simulated storage failure" }
            }
            saved = plan
        }

        override fun byId(id: String): PlanEntity? = saved?.takeIf { it.id == id }

        override fun list(): List<PlanEntity> = listOfNotNull(saved)

        override fun review(
            id: String,
            state: String,
            evidenceRef: String?,
            approvedSnapshot: String?,
        ): Int {
            if (saved?.id != id || saved?.state != "READY") return 0
            saved = saved?.copy(state = state, evidenceRef = evidenceRef, approvedSnapshot = approvedSnapshot)
            return 1
        }

        override fun transitionFromApproved(
            id: String,
            state: String,
            evidenceRef: String?,
        ): Int {
            // Mirror the DAO's guard: only a plan still in APPROVED moves; anyone else sees 0.
            val current = saved?.takeIf { it.id == id }
            if (current == null || current.state != "APPROVED") {
                return 0
            }
            saved = current.copy(state = state, evidenceRef = evidenceRef)
            return 1
        }

        override fun delete(id: String): Int = if (saved?.id == id) 1 else 0
    }
}
