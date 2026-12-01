package com.helix.app.application.agent

import com.helix.core.agent.RunControlConfig
import com.helix.core.model.AgentMode
import com.helix.core.model.GoalBudgets
import com.helix.core.model.TurnBudgets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class GoalRequestAuthorityTest {
    private val turns = mutableMapOf("m1" to "turn", "m2" to "turn", "foreign" to "other")
    private val requests = mutableMapOf<String, List<GoalUserRequest>>()
    private val authority = GoalRequestAuthority(requests, turns::get)

    @Test fun directAdmissionSuppliesAuthorityUntilABoundSteerReplacesIt() {
        val original = request(null, "provider-original", rounds = 3)
        val steer = request("m2", "provider-steering", rounds = 7)
        requests["turn"] = listOf(original)
        assertSame(original, authority.authorizedRequest("session", "turn"))
        authority.bindModelInputs("session", "turn", setOf("m2"), listOf(steer))
        assertSame(steer, authority.authorizedRequest("session", "turn"))
        assertEquals(
            7,
            authority
                .authorizedRequest("session", "turn")
                ?.control
                ?.goalBudgets
                ?.maxGoalRounds,
        )
    }

    @Test fun missingWrongSessionAndInvalidLatestMessageCannotAuthorize() {
        assertNull(authority.authorizedRequest("session", "turn"))
        requests["turn"] = listOf(request(null))
        assertNull(authority.authorizedRequest("other", "turn"))
        assertNull(authority.authorizedRequest("session", "other"))
        assertNull(authority.authorizedRequest(null, "turn"))
        assertNull(authority.authorizedRequest("session", null))
        authority.bindModelInputs("session", "turn", setOf("m1"), listOf(request("m1")))
        turns["m1"] = "other"
        assertNull(authority.authorizedRequest("session", "turn"))
        turns.remove("m1")
        assertNull(authority.authorizedRequest("session", "turn"))
    }

    @Test fun excludedLatestSteerCannotFallBackToAnEarlierHumanRequest() {
        val initial = request(null)
        val retained = request("m2")
        requests["turn"] = listOf(initial)
        authority.bindModelInputs("session", "turn", setOf("m1", "m2"), listOf(request("m1"), retained))
        authority.bindModelInputs("session", "turn", setOf("m2"), emptyList())
        assertSame(retained, authority.authorizedRequest("session", "turn"))
        authority.bindModelInputs("session", "turn", emptySet(), emptyList())
        assertNull(authority.authorizedRequest("session", "turn"))
    }

    @Test fun modelBoundInputsReplaceOlderEvidenceForTheSameMessage() {
        requests["turn"] = listOf(request("m1"))
        val current = request("m1").copy(providerSnapshot = "current-snapshot")
        authority.bindModelInputs("session", "turn", setOf("m1"), listOf(current))
        assertEquals(listOf(current), requests["turn"])
        assertSame(current, authority.authorizedRequest("session", "turn"))
    }

    @Test fun unboundOrWrongSessionInputsFailBeforeReplacingAuthority() {
        val initial = request(null)
        requests["turn"] = listOf(initial)
        assertThrows(IllegalArgumentException::class.java) {
            authority.bindModelInputs("session", "turn", emptySet(), listOf(request("m1")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            authority.bindModelInputs(
                "session",
                "turn",
                setOf("m1"),
                listOf(request("m1").copy(sessionId = "other")),
            )
        }
        assertEquals(listOf(initial), requests["turn"])
    }

    @Test fun terminalReleaseAndGlobalStopSynchronouslyRevokeRequests() {
        requests["turn"] = listOf(request(null))
        requests["other-turn"] = listOf(request(null, "second"))
        authority.releaseTurn("turn")
        assertNull(authority.authorizedRequest("session", "turn"))
        assertEquals("second", authority.authorizedRequest("session", "other-turn")?.providerId)
        authority.clear()
        assertNull(authority.authorizedRequest("session", "other-turn"))
    }

    private fun request(
        message: String?,
        provider: String = "provider",
        rounds: Int = 4,
    ) = GoalUserRequest(
        "session",
        provider,
        RunControlConfig(AgentMode.ACT, true, TurnBudgets(128), goalBudgets = GoalBudgets(rounds)),
        "snapshot-$provider",
        message,
    )
}
