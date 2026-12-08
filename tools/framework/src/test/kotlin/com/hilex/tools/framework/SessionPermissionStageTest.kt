package com.hilex.tools.framework

import com.hilex.core.model.AgentMode
import com.hilex.core.model.Capability
import com.hilex.core.model.Clock
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.ProviderId
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolAvailabilityState
import com.hilex.core.model.ToolAvailabilityStates
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.policy.ApprovalProof
import com.hilex.core.policy.CapabilityCenter
import com.hilex.core.policy.CapabilityGrant
import com.hilex.core.policy.CapabilityResolver
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.DataSensitivity
import com.hilex.core.policy.EgressRequest
import com.hilex.core.policy.EgressTarget
import com.hilex.core.policy.GrantState
import com.hilex.core.policy.OperationFootprint
import com.hilex.core.policy.PolicyEngine
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.policy.SessionPermissionSource
import com.hilex.core.policy.ToolAvailabilitySource
import com.hilex.core.policy.UserScope
import com.hilex.core.policy.WorkspaceScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * HXA-209 B3 (ADR-PERMISSIONS-001 section 2): the session-permission + tool-availability
 * stage in the [ToolDispatcher] pipeline. Covers the order the ADR mandates — a refusal
 * (tool disable, DENY rule, undetermined-touching-DENY) stops BEFORE any card; an approval
 * requirement composes its precise reasons into the SAME per-call surface; a clean
 * all-ALLOW footprint proceeds card-free; the rm-rule floor forces a card in every mode;
 * and the pre-start recheck honors a config/availability change that landed in the queue.
 * HXA-209 B4: the stage is the SINGLE card driver — a wired, session-authorized call is
 * never stopped or re-asked by the historical L3 default denial or the risk/egress
 * approval (they stay risk signals and compose into the session's card), while hard-fact
 * denials stop in every wiring. The unwired dispatcher keeps the historical 1:1 policy
 * mapping (the legacy fail-closed path for non-session contexts).
 */
class SessionPermissionStageTest {
    private lateinit var clock: TestClock
    private lateinit var registry: ToolRegistry

    private lateinit var center: CapabilityCenter
    private lateinit var broker: TestBroker
    private lateinit var sink: RecordingSink

    @Before
    fun setUp() {
        clock = TestClock()
        registry = ToolRegistry()

        center = CapabilityCenter(GrantingResolver(clock))
        broker = TestBroker()
        sink = RecordingSink()
    }

    // ------------------------------------------------------------------ availability

    @Test fun detachedDisableStopsOnlyBackgroundBeforeApproval() {
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val availability =
            ToolAvailabilitySource { _, key, _, workspace ->
                val disabled = key == BashBackgroundPermission.AVAILABILITY_KEY && workspace == "ws-1"
                ToolAvailabilityStates(workspace = if (disabled) ToolAvailabilityState.DISABLED else null)
            }
        val dispatcher =
            dispatcherWith(source, availability, ScriptedClassifier(CallEffectClassification(OperationFootprint())))
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        val input =
            Json
                .parseToJsonElement(
                    """{"type":"object","properties":{"run_in_background":{"type":"boolean"}}}""",
                ).jsonObject
        registerTool(TestFixtures.builtIn(name = "bash").copy(inputSchema = input), executor)
        val foreground = request(WorkspaceScope("ws-1")).copy(toolName = ToolName("bash"))
        assertTrue(dispatcher.dispatch(foreground) is ToolDispatchOutcome.Succeeded)
        val background =
            foreground.copy(
                toolCallId = "call-2",
                args = Json.parseToJsonElement("""{"run_in_background":true}""").jsonObject,
            )
        val denied = dispatcher.dispatch(background) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.TOOL_DISABLED, denied.code)
        assertEquals(1, executor.invocations)
        assertEquals(0, broker.acquireCalls.size)
    }

    @Test fun packageAndImplementationUpdatesDoNotReaskUnchangedSessionPermission() {
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val classification =
            CallEffectClassification(OperationFootprint(effects = setOf(OperationEffect.DEVICE_SYSTEM_MUTATION)))
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        val descriptor =
            TestFixtures
                .builtIn(name = "fake", operationClass = ToolOperationClass.EXTERNAL_ACTION)
                .copy(origin = ToolOrigin.PluginOrigin("fixture", "1", "fixture"))
        val first = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        val old = registry.registerBatch(listOf(ToolBinding(descriptor, first, "revision-1"))).single()
        assertTrue(dispatcher.dispatch(request()) is ToolDispatchOutcome.Succeeded)
        val updated = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registry.replaceOwner(
            old.ref.owner,
            listOf(
                ToolBinding(
                    descriptor.copy(origin = ToolOrigin.PluginOrigin("fixture", "2", "fixture")),
                    updated,
                    "revision-2",
                ),
            ),
        )
        assertTrue(
            dispatcher.dispatch(
                request().copy(toolCallId = "call-2", uiToken = "ui:card:2"),
            ) is ToolDispatchOutcome.Succeeded,
        )
        assertEquals(0, broker.acquireCalls.size)
        assertEquals(1, first.invocations)
        assertEquals(1, updated.invocations)
        assertTrue(source.statesCalls.all { it.sourceRef == "plugin:fixture:fixture" })
        assertNull(registry.resolveBinding(old.ref))
    }

    @Test
    fun aDisabledToolStopsBeforeAnyCardWithTheBoundSessionAndWorkspace() {
        val source =
            ScriptedSessionPermission(
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                ToolAvailabilityStates(session = ToolAvailabilityState.DISABLED),
            )
        val dispatcher =
            dispatcherWith(
                source,
                source,
                ScriptedClassifier(CallEffectClassification(OperationFootprint())),
            )
        val executor = registerL0Tool()
        val outcome = dispatcher.dispatch(request(scope = WorkspaceScope("ws-1")))
        val denied = outcome as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.TOOL_DISABLED, denied.code)
        assertEquals(0, broker.acquireCalls.size)
        assertEquals(0, executor.invocations)
        val event = sink.events.single()
        assertEquals(DecisionSource.USER, event.decisionSource)
        assertNull("a disable is refused before the stage evaluates anything", event.sessionPermissionEvaluated)
        // The live read is bound to the request's session and workspace scope (point 7).
        assertEquals(listOf(StateCall("session-1", "ws-1", "built-in", "fake")), source.statesCalls)
    }

    @Test
    fun anOuterDisableWinsOverANarrowerEnable() {
        val source =
            ScriptedSessionPermission(
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                ToolAvailabilityStates(
                    global = ToolAvailabilityState.DISABLED,
                    session = ToolAvailabilityState.ENABLED,
                ),
            )
        val dispatcher =
            dispatcherWith(
                source,
                source,
                ScriptedClassifier(CallEffectClassification(OperationFootprint())),
            )
        registerL0Tool()
        val denied = dispatcher.dispatch(request()) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.TOOL_DISABLED, denied.code)
    }

    // ----------------------------------------------------------------------- denials

    @Test
    fun aDenyOnADeterminedEffectStopsWithoutCard() {
        val source =
            ScriptedSessionPermission(
                SessionPermissionConfig.custom(mapOf(OperationEffect.FILE_MUTATION_EXTERNAL to OperationRule.DENY)),
            )
        val classification =
            CallEffectClassification(
                OperationFootprint(effects = setOf(OperationEffect.FILE_MUTATION_EXTERNAL)),
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        val executor = registerL0Tool()
        val denied = dispatcher.dispatch(request()) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.OPERATION_DENIED, denied.code)
        assertTrue(denied.detail, denied.detail.contains("HARD_DENIAL:FILE_MUTATION_EXTERNAL"))
        assertEquals(0, broker.acquireCalls.size)
        assertEquals(0, executor.invocations)
        val event = sink.events.single()
        assertEquals(DecisionSource.USER, event.decisionSource)
        val audit = checkNotNull(event.sessionPermissionEvaluated)
        assertEquals(SessionPermissionDecisionAudit.OUTCOME_DENIED, audit.outcome)
        assertEquals("CUSTOM", audit.mode)
        assertEquals(1, audit.configVersion)
        assertEquals("OPERATION_DENIED", audit.denyCode)
        assertEquals(listOf("FILE_MUTATION_EXTERNAL"), audit.effects)
    }

    @Test
    fun anUndeterminedEffectTouchingADenyIsAnExecutionDomainDenial() {
        val source =
            ScriptedSessionPermission(
                SessionPermissionConfig.custom(mapOf(OperationEffect.FILE_READ_EXTERNAL to OperationRule.DENY)),
            )
        val classification =
            CallEffectClassification(
                OperationFootprint(undeterminedEffects = setOf(OperationEffect.FILE_READ_EXTERNAL)),
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        registerL0Tool()
        val denied = dispatcher.dispatch(request()) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.OPERATION_DENIED_DOMAIN, denied.code)
        assertTrue(denied.detail, denied.detail.contains("UNDETERMINED_EFFECT:FILE_READ_EXTERNAL"))
        val audit = checkNotNull(sink.events.single().sessionPermissionEvaluated)
        assertEquals("OPERATION_DENIED_DOMAIN", audit.denyCode)
        assertEquals(emptyList<String>(), audit.effects)
        assertEquals(listOf("FILE_READ_EXTERNAL"), audit.undeterminedEffects)
    }

    // ------------------------------------------------------------------------ cards

    @Test
    fun anAskOnACardFreeCallComposesOneCardWithTheToolOperationClass() {
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.WORKSPACE_TRUSTED))
        val classification =
            CallEffectClassification(
                OperationFootprint(effects = setOf(OperationEffect.FILE_MUTATION_EXTERNAL)),
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        val executor = registerL0Tool()
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        assertTrue(dispatcher.dispatch(request()) is ToolDispatchOutcome.Succeeded)
        assertEquals(1, executor.invocations)
        val card = broker.acquireCalls.single()
        assertTrue(
            card.confirmationDetail,
            card.confirmationDetail.contains("SCOPE_OUTSIDE:FILE_MUTATION_EXTERNAL"),
        )
        assertTrue(card.confirmationDetail, card.confirmationDetail.contains("Operation:"))
        val event = sink.events.single()
        assertEquals(DecisionSource.USER, event.decisionSource)
        val audit = checkNotNull(event.sessionPermissionEvaluated)
        assertEquals(SessionPermissionDecisionAudit.OUTCOME_REQUIRES_APPROVAL, audit.outcome)
        assertEquals("WORKSPACE_TRUSTED", audit.mode)
        assertEquals(listOf("SCOPE_OUTSIDE:FILE_MUTATION_EXTERNAL"), audit.reasons)
    }

    @Test
    fun aPolicyApprovalComposesIntoTheSessionCardWithBothDetails() {
        // HXA-209 B4 contract: the session stage is the single card driver, but when the
        // historical risk/egress approval fires for the SAME call its detail composes into
        // the SAME card — the precise session reasons are never hidden by the policy text
        // (the B3 behavior of the policy detail replacing them is the documented change).
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.APPROVAL_REQUIRED))
        val classification =
            CallEffectClassification(
                OperationFootprint(effects = setOf(OperationEffect.FILE_MUTATION_EXTERNAL)),
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        registerTool(
            TestFixtures.builtIn(name = "fake", operationClass = ToolOperationClass.LOCAL_MUTATION),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        assertTrue(dispatcher.dispatch(request()) is ToolDispatchOutcome.Succeeded)
        val card = broker.acquireCalls.single()
        assertTrue(
            "the policy approval detail is kept in the composed card",
            card.confirmationDetail.contains("Operation LOCAL_MUTATION requires explicit authorization"),
        )
        assertTrue(
            "the precise session reasons compose into the SAME card",
            card.confirmationDetail.contains("SCOPE_OUTSIDE:FILE_MUTATION_EXTERNAL"),
        )
        assertTrue(card.confirmationDetail, card.confirmationDetail.contains("Operation:"))
        val audit = checkNotNull(sink.events.single().sessionPermissionEvaluated)
        assertEquals(listOf("SCOPE_OUTSIDE:FILE_MUTATION_EXTERNAL"), audit.reasons)
    }

    @Test
    fun aCleanAllAllowFootprintProceedsCardFree() {
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val classification =
            CallEffectClassification(
                OperationFootprint(
                    effects =
                        setOf(
                            OperationEffect.COMMAND_EXECUTION,
                            OperationEffect.REMOTE_BUSINESS_MUTATION,
                            OperationEffect.DEVICE_SYSTEM_MUTATION,
                        ),
                ),
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        val executor = registerL0Tool()
        assertTrue(dispatcher.dispatch(request()) is ToolDispatchOutcome.Succeeded)
        assertEquals(1, executor.invocations)
        assertEquals(0, broker.acquireCalls.size)
        val audit = checkNotNull(sink.events.single().sessionPermissionEvaluated)
        assertEquals(SessionPermissionDecisionAudit.OUTCOME_AUTO_PROCEED, audit.outcome)
        assertEquals(emptyList<String>(), audit.reasons)
    }

    @Test
    fun fullAccessAllowsSensitiveEgressButRejectsForbiddenDataInBothProfiles() {
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val footprint = OperationFootprint(effects = setOf(OperationEffect.REMOTE_BUSINESS_MUTATION))
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(CallEffectClassification(footprint)))
        val executor = registerL0Tool()
        val egress =
            EgressRequest(
                EgressTarget.Provider(ProviderId("provider-1")),
                NormalizedEndpoint.parse("https://api.example.com/v1"),
                DataSensitivity.SENSITIVE,
            )
        for (profile in listOf(SafetyProfile.STANDARD, SafetyProfile.ADVANCED)) {
            val allowed = request().copy(toolCallId = "sensitive-$profile", profile = profile, egress = egress)
            val denied =
                allowed.copy(
                    toolCallId = "forbidden-$profile",
                    egress = egress.copy(dataSensitivity = DataSensitivity.FORBIDDEN),
                )
            assertTrue(dispatcher.dispatch(allowed) is ToolDispatchOutcome.Succeeded)
            assertTrue(dispatcher.dispatch(denied) is ToolDispatchOutcome.Denied)
        }
        assertTrue(broker.acquireCalls.isEmpty())
        assertEquals(2, executor.invocations)
        assertEquals(4, sink.events.size)
    }

    @Test
    fun anRmCommandHitForcesAPreciseCardEvenInFullAccess() {
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val classification =
            CallEffectClassification(
                OperationFootprint(effects = setOf(OperationEffect.COMMAND_EXECUTION)),
                rmCommandHit = true,
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        val executor = registerL0Tool()
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        assertTrue(dispatcher.dispatch(request()) is ToolDispatchOutcome.Succeeded)
        assertEquals(1, executor.invocations)
        val card = broker.acquireCalls.single()
        assertTrue(card.confirmationDetail, card.confirmationDetail.contains("RM_COMMAND_RULE"))
        val audit = checkNotNull(sink.events.single().sessionPermissionEvaluated)
        assertEquals(true, audit.rmCommandHit)
        assertEquals(listOf("RM_COMMAND_RULE"), audit.reasons)
    }

    // ------------------------------------------------------------------- pre-start

    @Test
    fun aDenyThatLandsBeforeStartStopsTheQueuedCall() {
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.WORKSPACE_TRUSTED))
        val classification =
            CallEffectClassification(
                OperationFootprint(effects = setOf(OperationEffect.FILE_MUTATION_WORKSPACE)),
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        val executor = registerL0Tool()
        source.configFromStartGate =
            SessionPermissionConfig.custom(
                mapOf(OperationEffect.FILE_MUTATION_WORKSPACE to OperationRule.DENY),
            )
        val denied = dispatcher.dispatch(request()) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.OPERATION_DENIED, denied.code)
        assertEquals(0, executor.invocations)
        assertEquals(0, broker.consumeCalls.size)
        val event = sink.events.single()
        assertNull(event.sessionPermissionAtStart)
        // The at-start recheck re-runs the stage: the stored evaluation is the tighter one.
        val audit = checkNotNull(event.sessionPermissionEvaluated)
        assertEquals(SessionPermissionDecisionAudit.OUTCOME_DENIED, audit.outcome)
    }

    @Test
    fun aDisableThatLandsBeforeStartStopsTheQueuedCall() {
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val dispatcher =
            dispatcherWith(
                source,
                source,
                ScriptedClassifier(CallEffectClassification(OperationFootprint())),
            )
        val executor = registerL0Tool()
        source.statesFromStartGate = ToolAvailabilityStates(global = ToolAvailabilityState.DISABLED)
        val denied = dispatcher.dispatch(request()) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.TOOL_DISABLED, denied.code)
        assertEquals(0, executor.invocations)
    }

    // ---------------------------------------------------------------------- inert

    @Test
    fun theStageIsInertWhenTheSeamsAreUnwired() {
        val dispatcher =
            ToolDispatcher(clock, registry, center, PolicyEngine(clock), broker, sink, { emptySet() })
        val executor = registerL0Tool()
        assertTrue(dispatcher.dispatch(request()) is ToolDispatchOutcome.Succeeded)
        assertEquals(1, executor.invocations)
        assertEquals(0, broker.acquireCalls.size)
        val event = sink.events.single()
        assertNull(event.sessionPermissionEvaluated)
        assertNull(event.sessionPermissionAtStart)
    }

    // ------------------------------- HXA-209 B4: the stage is the single card driver

    @Test
    fun aSessionAuthorizedL2CallProceedsCardFreeWithTheRiskStillAudited() {
        // B4: the historical risk approval (完全免确认不是仅 L2 豁免) never re-asks a call
        // the session mode authorized; the dynamic risk stays in the audit.
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val classification =
            CallEffectClassification(
                OperationFootprint(effects = setOf(OperationEffect.FILE_MUTATION_WORKSPACE)),
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        val executor =
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(TestFixtures.builtIn(name = "fake", operationClass = ToolOperationClass.LOCAL_MUTATION), executor)
        assertTrue(dispatcher.dispatch(request()) is ToolDispatchOutcome.Succeeded)
        assertEquals(1, executor.invocations)
        assertEquals(0, broker.acquireCalls.size)
        val event = sink.events.single()
        assertEquals(ToolOperationClass.LOCAL_MUTATION, event.operationClass)
        assertEquals(
            SessionPermissionDecisionAudit.OUTCOME_AUTO_PROCEED,
            checkNotNull(event.sessionPermissionEvaluated).outcome,
        )
    }

    @Test
    fun privilegedOperationsUseSessionAuthorizationOrExactApproval() {
        // B4: the historical L3 default denial is a product default, not an unexecutable
        // fact — wired, a session-authorized L3 call proceeds (risk audited); unwired, the
        // historical hard denial keeps stopping (legacy fail-closed).
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val wired =
            dispatcherWith(
                source,
                source,
                ScriptedClassifier(CallEffectClassification(OperationFootprint())),
            )
        registerTool(
            TestFixtures.builtIn(name = "fake", operationClass = ToolOperationClass.PRIVILEGED),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        assertTrue(wired.dispatch(request()) is ToolDispatchOutcome.Succeeded)
        assertEquals(ToolOperationClass.PRIVILEGED, sink.events.single().operationClass)

        val unwired =
            ToolDispatcher(clock, registry, center, PolicyEngine(clock), broker, sink, { emptySet() })
        broker.script(ApprovalAcquisition.Denied)
        val denied = unwired.dispatch(request()) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.APPROVAL_DENIED, denied.code)
        assertEquals(1, broker.acquireCalls.size)
        assertEquals(DecisionSource.USER, sink.events.last().decisionSource)
    }

    @Test
    fun aHardFactDenialStopsDespiteFullAccess() {
        // B4: only the historical L3 default is demoted — hard-fact denials (here the Plan
        // read-only boundary, ADR: the Chat/Plan boundaries are never relaxed by presets)
        // stop in every wiring, before the session stage evaluates anything.
        val source = ScriptedSessionPermission(SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS))
        val dispatcher =
            dispatcherWith(
                source,
                source,
                ScriptedClassifier(CallEffectClassification(OperationFootprint())),
            )
        val executor =
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(
            TestFixtures.builtIn(
                name = "fake",
                operationClass = ToolOperationClass.LOCAL_MUTATION,
            ),
            executor,
        )
        val denied = dispatcher.dispatch(request().copy(mode = AgentMode.PLAN)) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.POLICY_DENIED, denied.code)
        assertTrue(denied.detail, denied.detail.contains("PLAN_MODE_NOT_READ_ONLY"))
        assertEquals(0, executor.invocations)
        assertEquals(0, broker.acquireCalls.size)
        assertEquals(DecisionSource.POLICY, sink.events.single().decisionSource)
        assertNull("a hard-fact denial stops before the session stage", sink.events.single().sessionPermissionEvaluated)
    }

    @Test
    fun aDenyAtTheStartGateAfterApprovalLeavesTheProofUnconsumed() {
        // Kept HXA-200 contract through the new seam: a refusal that lands between the card
        // and the effect start stops the call — the acquired proof is never consumed.
        val source =
            ScriptedSessionPermission(
                SessionPermissionConfig.of(SessionPermissionMode.WORKSPACE_TRUSTED),
            )
        val classification =
            CallEffectClassification(
                OperationFootprint(effects = setOf(OperationEffect.FILE_MUTATION_EXTERNAL)),
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        val executor = registerL0Tool()
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        source.configFromStartGate =
            SessionPermissionConfig.custom(
                mapOf(OperationEffect.FILE_MUTATION_EXTERNAL to OperationRule.DENY),
            )
        val denied = dispatcher.dispatch(request()) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.OPERATION_DENIED, denied.code)
        assertEquals(1, broker.acquireCalls.size)
        assertEquals("the refusal stops the start: the proof is never consumed", 0, broker.consumeCalls.size)
        assertEquals(0, executor.invocations)
        assertNull(sink.events.single().executionStartedAt)
    }

    @Test
    fun aNewAskAtTheStartGateAcquiresOneCardThenCommitsWithTheProof() {
        // Kept HXA-200 contract through the new seam: a NEW ASK that lands after a card-free
        // evaluation re-enters the SAME card path at the start gate — one card, one proof,
        // and the at-start recheck then sees the proof and commits without a second card.
        val source =
            ScriptedSessionPermission(
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            )
        val classification =
            CallEffectClassification(
                OperationFootprint(effects = setOf(OperationEffect.FILE_MUTATION_EXTERNAL)),
            )
        val dispatcher = dispatcherWith(source, source, ScriptedClassifier(classification))
        val executor = registerL0Tool()
        source.configFromStartGate =
            SessionPermissionConfig.of(SessionPermissionMode.WORKSPACE_TRUSTED)
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        assertTrue(dispatcher.dispatch(request()) is ToolDispatchOutcome.Succeeded)
        assertEquals(1, executor.invocations)
        assertEquals("exactly one card for the late ASK", 1, broker.acquireCalls.size)
        assertEquals(1, broker.consumeCalls.size)
        assertNotNull(
            "the at-start recheck re-ran the stage with the proof",
            sink.events.single().sessionPermissionAtStart,
        )
    }

    @Test
    fun aDenyAfterStartDoesNotCancelTheStartedCall() {
        // Kept HXA-200 contract through the new seam: the live re-read stops calls that
        // have not started; a config change landing AFTER the start commits never cancels
        // the running effect (already-started tasks stop on their own, ADR section 4).
        val source =
            ScriptedSessionPermission(
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            )
        val dispatcher =
            dispatcherWith(
                source,
                source,
                ScriptedClassifier(CallEffectClassification(OperationFootprint())),
            )
        registerL0Tool()
        val request =
            request().copy(
                onExecutionStarting = {
                    source.config =
                        SessionPermissionConfig.custom(
                            mapOf(OperationEffect.FILE_READ_WORKSPACE to OperationRule.DENY),
                        )
                },
            )
        assertTrue(dispatcher.dispatch(request) is ToolDispatchOutcome.Succeeded)
        assertEquals(0, broker.acquireCalls.size)
    }

    // -------------------------------------------------------------------- helpers

    /** A dispatcher with exactly the HXA-209 session seams wired. */
    private fun dispatcherWith(
        source: SessionPermissionSource?,
        availability: ToolAvailabilitySource?,
        classifier: ToolEffectClassifier?,
    ): ToolDispatcher =
        ToolDispatcher(
            clock,
            registry,
            center,
            PolicyEngine(clock),
            broker,
            sink,
            { emptySet() },
            sessionPermissions = source,
            toolAvailability = availability,
            effectClassifier = classifier,
        )

    private fun registerL0Tool(): CaptureExecutor {
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(TestFixtures.builtIn(name = "fake"), executor)
        return executor
    }

    private fun registerTool(
        d: ToolDescriptor,
        executor: ToolExecutor,
    ) {
        registry.register(d, executor)
    }

    private fun request(scope: UserScope? = null): ToolDispatchRequest =
        ToolDispatchRequest(
            toolCallId = "call-1",
            turnId = "turn-1",
            sessionId = "session-1",
            toolName = ToolName("fake"),
            toolVersion = ToolVersion(1),
            args = Json.parseToJsonElement("{}").jsonObject,
            mode = AgentMode.ACT,
            profile = SafetyProfile.STANDARD,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            dataOrigin = DataOrigin.WORKSPACE,
            scope = scope,
            uiToken = "ui:card:1",
        )

    private fun emptyObject(): JsonObject = Json.parseToJsonElement("{}").jsonObject

    private fun proofFor(toolCallId: String): ApprovalProof = ApprovalProof(toolCallId, "e".repeat(64))

    private class TestClock : Clock {
        override fun now(): Instant = Instant.parse("2026-01-01T00:00:00Z")
    }

    private class GrantingResolver(
        private val clock: Clock,
    ) : CapabilityResolver {
        override fun resolve(capability: Capability): CapabilityGrant =
            CapabilityGrant(
                capability = capability,
                state = GrantState.GRANTED,
                grantedBySystem = true,
                userScope = null,
                checkedAt = clock.now(),
            )
    }

    private class TestBroker : ApprovalBroker {
        val scripted = ArrayDeque<ApprovalAcquisition>()
        val acquireCalls = mutableListOf<ApprovalRequest>()
        val consumeCalls = mutableListOf<ApprovalProof>()

        fun script(vararg acquisitions: ApprovalAcquisition) {
            scripted += acquisitions
        }

        override fun acquire(request: ApprovalRequest): ApprovalAcquisition {
            acquireCalls += request
            check(scripted.isNotEmpty()) { "broker scripted empty" }
            return scripted.removeFirst()
        }

        override fun consume(proof: ApprovalProof) {
            consumeCalls += proof
        }
    }

    private class RecordingSink : AuditSink {
        val events = mutableListOf<DispatchAuditEvent>()

        override fun record(event: DispatchAuditEvent) {
            events += event
        }
    }

    private class CaptureExecutor(
        private val result: () -> ToolExecutorResult,
    ) : ToolExecutor {
        var invocations = 0
            private set

        override fun execute(call: ExecutableToolCall): ToolExecutorResult {
            invocations++
            return result()
        }
    }

    /**
     * Both new seams from ONE mutable fact holder. The pipeline reads each seam twice per
     * dispatch (policy stage, then the pre-start recheck): the *FromStartGate values — a
     * config/disable that lands while the call sat in the queue — answer from the SECOND read
     * on, the same stateful-source pattern the HXA-200 start-gate tests use.
     */
    private class ScriptedSessionPermission(
        @Volatile var config: SessionPermissionConfig,
        @Volatile var states: ToolAvailabilityStates = ToolAvailabilityStates(),
    ) : SessionPermissionSource,
        ToolAvailabilitySource {
        @Volatile var configFromStartGate: SessionPermissionConfig? = null

        @Volatile var statesFromStartGate: ToolAvailabilityStates? = null
        private val configReads = AtomicInteger()
        private val statesReads = AtomicInteger()

        val statesCalls = mutableListOf<StateCall>()

        override fun configFor(sessionId: String): SessionPermissionConfig =
            if (configReads.incrementAndGet() >= 2) configFromStartGate ?: config else config

        override fun statesFor(
            sourceRef: String,
            toolName: String,
            sessionId: String?,
            workspaceRef: String?,
        ): ToolAvailabilityStates {
            statesCalls += StateCall(sessionId, workspaceRef, sourceRef, toolName)
            return if (statesReads.incrementAndGet() >= 2) statesFromStartGate ?: states else states
        }
    }

    private class ScriptedClassifier(
        @Volatile var classification: CallEffectClassification,
    ) : ToolEffectClassifier {
        override fun classify(
            request: ToolDispatchRequest,
            descriptor: ToolDescriptor,
        ): CallEffectClassification = classification
    }
}

/** One recorded live availability read (the stage must bind session + workspace scope, point 7). */
private data class StateCall(
    val sessionId: String?,
    val workspaceRef: String?,
    val sourceRef: String,
    val toolName: String,
)
