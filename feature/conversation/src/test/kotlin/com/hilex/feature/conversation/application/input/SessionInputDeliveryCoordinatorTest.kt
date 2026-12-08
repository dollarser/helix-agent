package com.hilex.feature.conversation.application.input

import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.SessionInputConfiguration
import com.hilex.core.model.AgentMode
import com.hilex.core.model.Clock
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.input.InputConfiguration
import com.hilex.core.model.input.InputRecoveryValidation
import com.hilex.core.model.input.KnowledgeReference
import com.hilex.core.model.input.SessionInputDelivery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SessionInputDeliveryCoordinatorTest {
    @Test fun proposedSteerRechecksOriginalTargetRatherThanReloadingTheQueueMeaning() =
        runBlocking {
            val fixture = Fixture()
            assertNotNull(fixture.coordinator.revalidate(fixture.key))
            fixture.store.targetSnapshot = "other-original-provider"
            assertNull(fixture.coordinator.revalidateForSteering(fixture.key, "target"))
            assertEquals(listOf("target"), fixture.store.targets)
            assertEquals(SessionInputDelivery.QUEUE, fixture.store.input.delivery)
            assertTrue(fixture.store.parked.isEmpty())
        }

    @Test fun proposedSteerUsesOriginalTargetControlAndCannotChangeAcceptedConfiguration() =
        runBlocking {
            val fixture = Fixture()
            fixture.runtime.targetControl = fixture.control.copy(chatToolsEnabled = false)
            assertNull(fixture.coordinator.revalidateForSteering(fixture.key, "target"))
            assertTrue(fixture.store.parked.isEmpty())
            fixture.runtime.targetControl = fixture.control
            assertNotNull(fixture.coordinator.revalidateForSteering(fixture.key, "target"))
            assertEquals(SessionInputDelivery.QUEUE, fixture.store.input.delivery)
        }

    @Test fun corruptAcceptedContentParksOnlyTheCapturedRevision() =
        runBlocking {
            val fixture = Fixture()
            fixture.store.loadFailure = IllegalArgumentException("Changed bound content")
            assertNull(fixture.coordinator.revalidate(fixture.key))
            assertEquals(listOf(fixture.key), fixture.store.parked)
        }

    @Test fun recoveryWaitsForOriginalConfigurationAndAuthority() =
        runBlocking {
            val fixture = Fixture()

            suspend fun waits(reason: String) {
                assertEquals(InputRecoveryValidation.Wait(reason), fixture.coordinator.validateRecovery(fixture.key))
            }
            fixture.store.model = "other"
            waits("INPUT_CONFIGURATION_CHANGED")
            fixture.store.model = "model"
            fixture.skillsAvailable = false
            waits("SKILL_ACTIVATION_UNAVAILABLE")
            fixture.skillsAvailable = true
            val reference = KnowledgeReference("NOTE", "note", "Note", "a".repeat(64), 1)
            fixture.store.input = fixture.store.input.copy(knowledgeReferences = listOf(reference))
            fixture.toolsAvailable = false
            waits("REFERENCE_TOOLS_REQUIRED")
            fixture.toolsAvailable = true
            fixture.referenceValid = false
            waits("KNOWLEDGE_REFERENCE_CHANGED")
            fixture.referenceValid = true
            assertEquals(InputRecoveryValidation.Ready, fixture.coordinator.validateRecovery(fixture.key))
            fixture.store.loadFailure = IllegalArgumentException("SESSION_DELEGATION_REVOKED")
            waits("SESSION_DELEGATION_REVOKED")
            assertTrue(fixture.store.parked.isEmpty())
        }

    private class Fixture {
        var skillsAvailable = true
        var referenceValid = true
        var toolsAvailable = true
        val control = RunControlConfig(AgentMode.ACT, true, TurnBudgets(maxOutputTokens = 1000))
        val key = InputDeliveryKey("input", "session", 7)
        val store =
            Store(
                AcceptedInputSnapshot(
                    key,
                    SessionInputDelivery.QUEUE,
                    null,
                    InputConfiguration(
                        "provider",
                        "model",
                        "ACT",
                        "v1:${SessionInputConfiguration.hash("provider-facts", control, "ACT")}:selection",
                    ),
                    emptyList(),
                    false,
                    null,
                    emptyList(),
                    emptyList(),
                    null,
                ),
            )
        val runtime = Runtime(control)
        val coordinator =
            SessionInputDeliveryCoordinator(
                store,
                Provider(),
                runtime,
                { PreparedSessionInput("Accepted content", emptyList()) },
                object : Clock {
                    override fun now(): Instant = Instant.ofEpochMilli(10)
                },
                Any(),
                {},
                { referenceValid },
                { _, _, _ -> toolsAvailable },
                { _, _ -> skillsAvailable },
            )
    }

    private class Store(
        var input: AcceptedInputSnapshot,
    ) : SessionInputDeliveryStore {
        var model = "model"
        var targetSnapshot = "provider-facts"
        var loadFailure: RuntimeException? = null
        val targets = mutableListOf<String>()
        val parked = mutableListOf<InputDeliveryKey>()

        override fun load(key: InputDeliveryKey): AcceptedInputSnapshot? {
            loadFailure?.let { throw it }
            return input.takeIf {
                it.key ==
                    key
            }
        }

        override fun selection(sessionId: String) = InputSessionSelection("provider", model)

        override fun headSteer(
            sessionId: String,
            turnId: String,
        ): InputDeliveryKey? = null

        override fun steerProviderSnapshot(
            sessionId: String,
            turnId: String,
        ): String {
            targets += turnId
            return targetSnapshot
        }

        override fun park(
            key: InputDeliveryKey,
            reason: String,
            at: Long,
        ) {
            parked += key
        }

        override fun parkAdmissionFailureIfIdle(
            key: InputDeliveryKey,
            at: Long,
        ) = error("not delivering")
    }

    private class Runtime(
        private val control: RunControlConfig,
    ) : InputDeliveryRuntime {
        var targetControl = control

        override fun hasLiveTurn(sessionId: String) = false

        override fun selectedControl(sessionId: String) = control

        override fun steerControl(turnId: String?) = targetControl

        override fun queueStillConsumable(
            key: InputDeliveryKey,
            requireHead: Boolean,
        ) = true

        override suspend fun deliverQueued(
            key: InputDeliveryKey,
            prepared: PreparedSessionInput,
            control: RunControlConfig,
            requireHead: Boolean,
        ): String? = error("not delivering")
    }

    private class Provider : InputDeliveryProvider {
        override fun selectable(providerId: String) = true

        override suspend fun defaultModel(providerId: String) = "model"

        override suspend fun supportsVision(
            providerId: String,
            modelId: String?,
        ) = true

        override suspend fun supportsTools(
            providerId: String,
            modelId: String?,
        ) = true

        override suspend fun snapshot(
            providerId: String,
            modelId: String?,
        ) = "provider-facts"
    }
}
