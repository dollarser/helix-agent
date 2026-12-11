package com.hilex.core.storage.mapping

import com.hilex.core.model.ArtifactRef
import com.hilex.core.model.CorrelationId
import com.hilex.core.model.ErrorCode
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.GoalState
import com.hilex.core.model.HelixError
import com.hilex.core.model.PlanArtifact
import com.hilex.core.model.PlanId
import com.hilex.core.model.PlanStep
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.TurnState
import com.hilex.core.storage.assertThrows
import com.hilex.core.storage.criteria.StoredCriterion
import com.hilex.core.storage.criteria.StoredEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class EntityMappingTest {
    private fun plan(): PlanArtifact =
        PlanArtifact(
            id = PlanId("plan-abc123"),
            objective = "Build the storage layer",
            assumptions = listOf("single device only"),
            steps =
                listOf(
                    PlanStep("Schema", "Write the entities and DAOs"),
                    PlanStep("Repository", "Wrap the DAOs with validation"),
                ),
            acceptanceCriteria = listOf("unit tests pass", "migration fixture passes"),
            risks = listOf("schema drift"),
            version = 1,
        )

    @Test
    fun `plan row contains lifecycle identity not editable body`() {
        val artifact = plan()
        val entity = EntityMappers.planEntityFor(artifact, "DRAFT", null)
        assertEquals(artifact.id.value, entity.id)
        assertEquals(artifact.sha256().hex, entity.hash)
        assertEquals(1, entity.version)
        assertNull(entity.approvedSnapshot)
        assertEquals(artifact, PlanArtifact.parse(artifact.toStorageString()))
    }

    @Test
    fun `string list json escapes and round trips`() {
        val items = listOf("plain", "with \"quotes\"", "back\\slash", "line\nbreak")
        val json = EntityMappers.stringListJson(items)
        assertEquals(items, EntityMappers.parseStringListJson(json))
        assertThrows("number rejected") { EntityMappers.parseStringListJson("[1]") }
        assertEquals(emptyList<String>(), EntityMappers.parseStringListJson("[]"))
    }

    @Test
    fun `canonical string list preserves exact escape spellings and unicode`() {
        val value = "\u0000\b\t\n\u000c\r\u001b\u001f \"\\/<>\u2028\u2029中文"
        val expected = """["\u0000\b\t\n\f\r\u001b\u001f \"\\/<>""" + "\u2028\u2029中文\"]"
        assertEquals(expected, EntityMappers.stringListJson(listOf(value)))
        assertEquals(listOf(value), EntityMappers.parseStringListJson(expected))
    }

    private fun goal(): StoredGoal =
        StoredGoal(
            id = "goal-xyz789",
            objective = "Ship M1 storage",
            criteria =
                listOf(
                    StoredCriterion("c1", "Schema export", null),
                    StoredCriterion(
                        "c2",
                        "Migration fixture",
                        StoredEvidence(
                            verifier = "verifier.tests",
                            artifactRef = ArtifactRef("artifact-9"),
                            toolCallId = ToolCallId("tc-77"),
                        ),
                    ),
                ),
            budgets = GoalBudgets(maxGoalRounds = 256),
            state = GoalState.READY.name,
            planId = "plan-abc123",
            planHash = "f".repeat(64),
            nextCheckpoint = 1_700_000_000_000L,
            correlationId = "corr-12345678",
            runCount = 2,
            modelCalls = 5,
            toolCalls = 9,
            totalTokens = 12_345L,
            runTimeMillis = 43_210L,
            currentWakeMillis = 0L,
            lastWakeReason = "USER_OPEN",
            error = null,
            finishReason = null,
        )

    @Test
    fun `goal round trips through the entity with budgets criteria and error`() {
        val stored = goal()
        val entity = stored.toGoalEntity()
        assertEquals(stored.id, entity.id)
        assertEquals(GoalBudgets(maxGoalRounds = 256).toStorageString(), entity.budgets)
        val recovered = entity.toStoredGoal()
        assertEquals(stored, recovered)

        val withError =
            stored.copy(
                state = GoalState.FAILED.name,
                error =
                    HelixError(
                        code = ErrorCode.STORAGE,
                        userMessage = "The database is unavailable.",
                        retryable = false,
                        safeDetails = mapOf("table" to "goals"),
                        correlationId = CorrelationId("corr-12345678"),
                    ),
            )
        val recoveredWithError = withError.toGoalEntity().toStoredGoal()
        assertEquals(withError, recoveredWithError)
        assertFalse(recoveredWithError.error?.retryable ?: true)
    }

    @Test
    fun `plan id and hash must be set together`() {
        assertThrows("planId without planHash") {
            goal().copy(planId = "plan-abc123", planHash = null)
        }
        assertNull(goal().copy(planId = null, planHash = null).planId)
    }

    @Test
    fun `enumByName resolves and rejects state names`() {
        assertEquals(TurnState.CREATED, enumByName("CREATED", TurnState::class.java, "turn state"))
        assertThrows("unknown state") { enumByName("NOPE", TurnState::class.java, "turn state") }
        assertThrows("blank state") { enumByName("", TurnState::class.java, "turn state") }
    }
}
