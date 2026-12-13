package com.hilex.tools.framework

import com.hilex.core.model.AgentMode
import com.hilex.core.model.BoundToolResult
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.Capability
import com.hilex.core.model.Clock
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.Hex
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolAvailabilityState
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.policy.ApprovalBinding
import com.hilex.core.policy.ApprovalProof
import com.hilex.core.policy.CapabilityCenter
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.EgressRequest
import com.hilex.core.policy.HighSensitivityRule
import com.hilex.core.policy.MintRejectionCode
import com.hilex.core.policy.NetworkOriginScope
import com.hilex.core.policy.PermissionDenyCode
import com.hilex.core.policy.PermissionReason
import com.hilex.core.policy.PermissionReasonCode
import com.hilex.core.policy.PolicyDecision
import com.hilex.core.policy.PolicyDenialCode
import com.hilex.core.policy.PolicyEngine
import com.hilex.core.policy.PolicyEvaluation
import com.hilex.core.policy.SessionPermissionResolution
import com.hilex.core.policy.SessionPermissionResolver
import com.hilex.core.policy.SessionPermissionSource
import com.hilex.core.policy.ToolAvailabilitySource
import com.hilex.core.policy.UserScope
import com.hilex.core.policy.WorkspaceScope
import com.hilex.core.policy.effectiveAvailability
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService

/**
 * The trusted dispatch request (roadmap HXA-035): one model-requested tool call plus the
 * per-call trusted facts the pipeline needs.
 *
 * The identity fields ([toolCallId], [turnId], [sessionId], [toolName], [toolVersion]) and
 * the PolicyInput contract fields (mode, profile, scope, data origin, execution target,
 * egress facet, change flags, LAN scopes) are produced by the trusted execution path — the
 * agent loop and the app — never by tool arguments. [uiToken] binds the presenting
 * approval surface into the approval hash (HXA-034). [args] is the raw model argument
 * object; validation and canonical hashing happen in the dispatcher.
 */
@Suppress("LongParameterList") // one field per PolicyInput contract fact + call identity + approval/UI binding
data class ToolDispatchRequest(
    val toolCallId: String,
    val turnId: String,
    val sessionId: String,
    val toolName: ToolName,
    val toolVersion: ToolVersion,
    val args: JsonObject,
    val mode: AgentMode,
    val chatToolsEnabled: Boolean = false,
    val profile: SafetyProfile,
    val executionTarget: ExecutionTargetType,
    val dataOrigin: DataOrigin,
    val scope: UserScope?,
    val uiToken: String,
    val egress: EgressRequest? = null,
    val originSeenInSession: Boolean = true,
    val lanScopes: Set<NetworkOriginScope> = emptySet(),
    val overwritesExisting: Boolean = false,
    val codeOrCommandChanged: Boolean = false,
    val sourceBindingChanged: Boolean = false,
    val cancel: CancelSignal = NoCancellation,
    /** Trusted scheduler timestamp, audit-only; never part of the approval binding. */
    val queuedAt: Long? = null,
    val bindingRef: com.hilex.core.model.ToolBindingRef? = null,
    val bindingPinned: Boolean = false,
    /** Trusted caller persistence hook, after approval consumption and before each executor attempt. */
    val onExecutionStarting: () -> Unit = {},
    internal val onExecutorEntry: () -> Unit = {},
    /** Trusted runtime budget, sampled after approval and persistence; never supplied by tool arguments. */
    val remainingExecutionMillis: () -> Long = { Long.MAX_VALUE },
    val observedFileVersion: Sha256? = null,
    val modelCallId: String? = null,
    val logOperationClass: ToolOperationClass? = null,
    val queuedNanos: Long? = null,
    /** Original model request bindings for Skill list annotations; never accepted from tool arguments. */
    val skillListBindings: Map<String, Map<String, String>> = emptyMap(),
    /** Additional capabilities of the user-selected execution route, bound by the trusted caller. */
    val routeCapabilities: Set<Capability> = emptySet(),
)

/**
 * The tool dispatcher (roadmap HXA-035; architecture doc section 5.3/7.1): the SINGLE
 * entry point between model-requested tool calls and tool registry (doc 11:
 * "Dispatcher 唯一入口；target 在 approval hash 中，失败不回退到低隔离执行域").
 *
 * Pipeline per dispatch:
 * 1. **validate** — resolve the registered contract (unregistered tool/version is a stable
 *    rejection), resolve the registered implementation, validate the arguments against the
 *    registered input schema (ALL violations reported, fail closed);
 * 2. **capability** — live Capability Center check of the descriptor's
 *    `requiredCapabilities`; missing capabilities feed the policy engine's default denial;
 * 3. **policy + session permission** — the Policy Engine over the trusted fact set
 *    (HXA-033) with hard-fact denials stopping first, then the HXA-209 session permission
 *    stage (ADR-PERMISSIONS-001): the two-state availability and the ONE resolver over the
 *    classified effect footprint — the single card driver when wired (a refusal stops
 *    before any surface; an ASK composes into the card; all-ALLOW is card-free);
 * 4. **approval** — only when the stage above requires it: build the [ApprovalBinding]
 *    from trusted facts only, check the same-turn denial set (below), acquire a typed
 *    [ApprovalProof] through the [ApprovalBroker] — a consumable credential, nothing else;
 * 5. **timeout/cancel** — a cancel signal set before start stops the dispatch with zero
 *    side effects; the deadline is the descriptor's hard timeout passed to the executor AND
 *    enforced by the dispatcher: an executor that does not return by its deadline settles
 *    as the stable TIMEOUT. Its thread is interrupted best-effort; physical capacity remains
 *    occupied until the executor actually exits, even if it ignores the interrupt;
 * 6. **execute** — the registered implementation; the approval proof, if any, is consumed
 *    exactly when execution STARTS (the authorization is spent the moment the effect
 *    begins; a cancelled-before-start call never spends it);
 * 7. **bound result / verify** — the output must validate against the registered output
 *    schema (a tool violating its own contract is a stable error; its output never reaches
 *    the model), then canonicalized, hashed and truncated to the byte cap;
 * 8. **audit** — exactly one [DispatchAuditEvent] per ATTEMPT (no bodies, only hashes,
 *    stage timestamps, the decision source and its execution identity).
 *
 * Same-turn denial invariant (roadmap HXA-035 / security doc section 7.3): when the user
 * DENIES an approval, the dispatcher records the ACTION FINGERPRINT (the binding hash with
 * the call-instance id and the UI token removed — [actionFingerprint]) for that turn. A
 * later dispatch in the same turn whose fingerprint matches is rejected with
 * [DispatchOutcomeCode.SAME_TURN_DENIED] WITHOUT asking the user again — the exact same
 * high-risk action is not re-requested. A material change to arguments or scope changes
 * the fingerprint and therefore may generate a new approval. The set is cleared by
 * [endTurn] and bounded ([MAX_TRACKED_TURNS], least-recently-used eviction).
 *
 * Fail closed: a throwing [AuditSink] or [CapabilityCenter] propagates — a dispatch that
 * cannot be audited or capability-checked is not a successful dispatch (AGENTS.md).
 *
 * Suppression notes: one method per pipeline stage — the security pipeline is one class by
 * design (splitting fragments it). LongParameterList: the HXA-209 seams add three
 * parameters to the SAME constructor — one seam per pipeline input. LargeClass: the stage
 * functions keep their decision and their audit in one place.
 */
@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
class ToolDispatcher(
    private val clock: Clock,
    private val registry: ToolRegistry,
    private val capabilityCenter: CapabilityCenter,
    private val policyEngine: PolicyEngine,
    private val approvals: ApprovalBroker,
    private val audit: AuditSink,
    private val ruleProvider: () -> Set<HighSensitivityRule> = { emptySet() },
    /**
     * HXA-209 (ADR-PERMISSIONS-001 section 2): the live read seam for the session
     * authorization config. Null (the default) means the session permission stage is INERT —
     * the dispatcher keeps its historical behavior (the legacy fail-closed path for
     * non-session contexts; production always wires the stage). When wired, every call is
     * classified through [effectClassifier] into the single [SessionPermissionResolver]
     * AFTER the hard gates; a refusal (tool disable or a DENY rule) stops the call before
     * any approval surface (section 2 step 2) and the stage is the SINGLE card driver — an
     * ASK composes into the SAME per-call card and all-ALLOW is card-free.
     * Concrete hard boundaries remain mandatory in every authorization mode.
     */
    private val sessionPermissions: SessionPermissionSource? = null,
    private val toolAvailability: ToolAvailabilitySource? = null,
    private val effectClassifier: ToolEffectClassifier? = null,
    /** Application-wide execution ownership; independent of capability and authorization. */
    private val executionOwnership: ExecutionOwnership? = null,
    private val prepareSynchronousInput: (ToolDispatchRequest, ToolDescriptor) -> AutoCloseable? = { _, _ -> null },
    observations: com.hilex.core.model.RunObservationSink = com.hilex.core.model.RunObservationSink.NONE,
    private val imageRecipient: (
        ToolDispatchRequest,
        ToolDescriptor,
        SessionPermissionDecisionAudit?,
    ) -> ApprovalImageRecipient? =
        { _, _, _ -> null },
) {
    internal val lifecycle = ToolLifecycleLog(observations)

    init {
        val wired = sessionPermissions != null
        require((toolAvailability != null) == wired && (effectClassifier != null) == wired) {
            "the session permission seams must be wired together (or not at all)"
        }
    }

    private fun pinBinding(request: ToolDispatchRequest): ToolDispatchRequest =
        if (request.bindingPinned || request.bindingRef != null) {
            request
        } else {
            request.copy(
                bindingRef = orNull { registry.resolveBinding(request.toolName, request.toolVersion).ref },
                bindingPinned = true,
            )
        }

    private val deadlineRunner = ToolDeadlineRunner(clock, EXECUTOR_SERVICE)

    private val deniedLock = Any()
    private val deniedByTurn: LinkedHashMap<String, MutableSet<String>> = LinkedHashMap(16, 0.75f, true)

    /**
     * The single entry point; see the class KDoc for the pipeline.
     *
     * A business tool is executed once. Transient connection recovery belongs to an adapter
     * that can establish its request boundary; a failed action is returned to the model.
     * The original proof is consumed once and is never refunded for automatic action replay.
     *
     * Both catches below are deliberately broad: the dispatcher's contract is that ANY
     * unexpected stage/dependency throw (not just one declared type) still settles the
     * attempt durably before propagating, and a throwing audit sink must not lose the
     * original root cause. Catching less would let an undeclared type escape unaudited.
     */

    @Suppress("TooGenericExceptionCaught") // Every started attempt must settle audit before rethrowing.
    fun dispatch(unboundRequest: ToolDispatchRequest): ToolDispatchOutcome {
        val request = pinBinding(unboundRequest)
        val startedAt = clock.now()
        val ctx = DispatchContext(synchronous = true)
        return try {
            runAttempt(request, startedAt, ctx)
        } catch (failure: Throwable) {
            ctx.stopped =
                DispatchContext.StopResult(
                    thrownDispatchOutcome(request.cancel.isCancelled(), ctx.workerStartNanos != null, failure),
                    DecisionSource.FRAMEWORK,
                )
            auditFailurePreservingCause(failure) { finishStop(request, startedAt, ctx) }
            throw failure
        } finally {
            ctx.preparedInput?.close()
        }
    }

    /** Ordinary executors use single execution with a deadline; trusted observers release their worker. */
    fun dispatchCompletion(unboundRequest: ToolDispatchRequest): CompletableFuture<ToolDispatchOutcome> {
        val request = pinBinding(unboundRequest)
        if (!isCompletion(request)) return CompletableFuture.completedFuture(dispatch(request))
        return observeAttempt(request)
    }

    internal fun isCompletion(request: ToolDispatchRequest): Boolean =
        request.bindingRef?.let(registry::resolveBinding)?.executor.let {
            it is JobObservationExecutor || (it is JobLaunchWaitExecutor && it.usesCompletion(request.args))
        }

    @Suppress("TooGenericExceptionCaught") // Preparation faults and final audit failures stay visible.
    private fun observeAttempt(request: ToolDispatchRequest): CompletableFuture<ToolDispatchOutcome> {
        val startedAt = clock.now()
        val ctx = DispatchContext()
        return try {
            val proof = prepareAttempt(request, ctx)
            if (ctx.stopped != null) {
                CompletableFuture.completedFuture(finishStop(request, startedAt, ctx))
            } else {
                startObservation(request, proof, startedAt, ctx)
            }
        } catch (failure: Throwable) {
            ctx.stopped =
                DispatchContext.StopResult(
                    thrownDispatchOutcome(request.cancel.isCancelled(), ctx.workerStartNanos != null, failure),
                    DecisionSource.FRAMEWORK,
                )
            auditFailurePreservingCause(failure) { finishStop(request, startedAt, ctx) }
            throw failure
        }
    }

    private fun startObservation(
        request: ToolDispatchRequest,
        proof: ApprovalProof?,
        startedAt: Instant,
        ctx: DispatchContext,
    ): CompletableFuture<ToolDispatchOutcome> {
        val descriptor = requireNotNull(ctx.descriptor)
        val executor = requireNotNull(ctx.executor)
        val prepared =
            prepareExecution(request, proof, ctx)
                ?: return CompletableFuture.completedFuture(finishStop(request, startedAt, ctx))
        val permitted = { mayStart(request, descriptor, ctx.attemptProof, DispatchContext()) }
        val submission =
            when (executor) {
                is JobObservationExecutor -> {
                    recordExecutorEntry(request, ctx)
                    executor.start(prepared.call, permitted)
                }

                is JobLaunchWaitExecutor -> {
                    val guarded = executionOwnership?.guard(executor) ?: executor
                    val launched =
                        executionRunner(executor).executeWithinDeadline(
                            guarded,
                            prepared.call,
                            onWorkerStart = { recordExecutorEntry(request, ctx) },
                        )
                    if (launched == null) {
                        JobObservationSubmission.immediate(
                            ToolExecutorResult.Failed(
                                "JOB_LAUNCH_FAILED: inspect original identity; nothing replayed",
                                false,
                                true,
                            ),
                        )
                    } else {
                        executor.afterLaunch(prepared.call, launched, permitted)
                    }
                }

                else -> {
                    error("Completion executor changed")
                }
            }
        return JobObservationPublication.settle(submission) { result, failure ->
            if (failure != null) {
                finishExecutionFailure(
                    request,
                    startedAt,
                    ctx,
                    ToolExecutorResult.Failed(
                        "JOB_COMPLETION_FAILED: inspect the original execution; nothing was replayed.",
                        sideEffectFree = executor is JobObservationExecutor,
                        requiresReview = executor !is JobObservationExecutor,
                    ),
                )
            } else {
                finishObservation(request, startedAt, ctx, prepared, requireNotNull(result), permitted)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Finalization faults preserve the dispatch audit/exception contract.
    private fun finishObservation(
        request: ToolDispatchRequest,
        startedAt: Instant,
        ctx: DispatchContext,
        prepared: PreparedExecution,
        result: ToolExecutorResult,
        permitted: () -> Boolean,
    ): ToolDispatchOutcome =
        try {
            val checked =
                if ((result is ToolExecutorResult.Completed || result is ToolExecutorResult.FailedWithOutput) &&
                    !permitted()
                ) {
                    ToolExecutorResult.CancelledWithEffectTruth(
                        "JOB_OBSERVATION_REVOKED: no new job result was disclosed.",
                        ctx.executor is JobObservationExecutor,
                        ctx.executor !is JobObservationExecutor,
                    )
                } else {
                    result
                }
            settleExecutionResult(request, startedAt, ctx, prepared.started, checked)
        } catch (failure: Throwable) {
            ctx.stopped =
                DispatchContext.StopResult(
                    thrownDispatchOutcome(request.cancel.isCancelled(), ctx.workerStartNanos != null, failure),
                    DecisionSource.FRAMEWORK,
                )
            auditFailurePreservingCause(failure) { finishStop(request, startedAt, ctx) }
            throw failure
        }

    /**
     * One attempt: stages 1-7. Returns the settled outcome (its single audit event already
     * emitted inside the stage's finish). An unexpected throw from any stage/dependency
     * propagates — the caller in [dispatch] settles the audit before rethrowing.
     */
    private fun runAttempt(
        request: ToolDispatchRequest,
        startedAt: Instant,
        ctx: DispatchContext,
    ): ToolDispatchOutcome {
        val proof = prepareAttempt(request, ctx)
        return if (ctx.stopped != null) {
            finishStop(request, startedAt, ctx)
        } else {
            executeStage(request, proof, ctx, startedAt)
        }
    }

    /** Shared schema, capability, policy and approval admission for synchronous and observation execution. */
    private fun prepareAttempt(
        request: ToolDispatchRequest,
        ctx: DispatchContext,
    ): ApprovalProof? {
        lifecycle.event(request, "dispatch_started") {
            request.queuedNanos?.let { put("queueMs", (System.nanoTime() - it).coerceAtLeast(0L) / 1_000_000) }
        }
        val descriptor = validateStage(request, ctx)
        if (descriptor != null && request.cancel.isCancelled()) {
            recordFrameworkStop(ctx, "CANCEL_SIGNAL_BEFORE_EXECUTION")
            stopped<Unit>(ctx, ToolDispatchOutcome.Cancelled, DecisionSource.FRAMEWORK)
            return null
        }
        return if (descriptor != null) policyStage(request, descriptor, ctx) else null
    }

    /**
     * Stages 2-4: capability (live check), policy, approval. Returns the proof to spend at
     * execution start, or null for an allowed call. On a stop the outcome is recorded on
     * [ctx] and null is returned as well; [dispatch] distinguishes the two via
     * [DispatchContext.stopped].
     *
     */
    @Suppress("ReturnCount") // one fail-closed early return per stop; the composed-card,
    // legacy-card and card-free outcomes are distinct and each must stay legible
    private fun policyStage(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
        ctx: DispatchContext,
        admissionProof: ApprovalProof? = null,
    ): ApprovalProof? {
        val evaluation = capabilityCenter.evaluate(descriptor.requiredCapabilities + request.routeCapabilities)
        val policy =
            policyEngine.evaluate(
                buildDispatchPolicyInput(request, descriptor, evaluation.missing.toSet()),
                ruleProvider(),
            )
        ctx.policyDecidedAt = clock.now().toEpochMilli()
        ctx.operationClass = policy.operationClass
        lifecycle.policy(request, policy.decision)
        // ADR section 2 step 1: hard-fact denials stop before any authorization source —
        // ungranted capabilities, credential/reserved/LAN egress, and the Chat/Plan
        // boundaries that no preset relaxes. Authorization follows these hard checks.
        val deny = policy.decision as? PolicyDecision.Deny
        if (deny != null) {
            return stopped(
                ctx,
                ToolDispatchOutcome.Denied(
                    DispatchOutcomeCode.POLICY_DENIED,
                    "policy ${deny.code.name}: ${deny.detail}",
                ),
                DecisionSource.POLICY,
            )
        }
        // ADR section 2 steps 2/4: the session permission stage is the SINGLE card driver —
        // a refusal (tool disable, DENY rule) stops before any surface; an ASK composes its
        // precise reasons into the SAME per-call card; all-ALLOW proceeds card-free.
        val permission = sessionPermissionResolution(request, descriptor, ctx)
        if (ctx.stopped != null) return null
        if (ctx.synchronous && ctx.preparedInput == null) {
            try {
                ctx.preparedInput = prepareSynchronousInput(request, descriptor)?.let(::AttemptInput)
            } catch (_: IllegalArgumentException) {
                return stopped(
                    ctx,
                    ToolDispatchOutcome.Denied(
                        DispatchOutcomeCode.INVALID_ARGUMENTS,
                        "Tool input is unavailable for this call.",
                    ),
                    DecisionSource.FRAMEWORK,
                )
            }
        }
        if (permission is SessionPermissionResolution.RequiresApproval) {
            // The historical risk/egress approval is not re-prompted on its own, but when
            // this call's egress is per-call gated the card still shows the data
            // category/origin facts — the existing approval checks keep their meaning.
            val detail =
                (policy.decision as? PolicyDecision.RequiresApproval)?.let { egress ->
                    "${egress.detail}; ${composedPermissionDetail(permission, policy)}"
                } ?: composedPermissionDetail(permission, policy)
            return acquireAtAdmission(request, descriptor, detail, ctx, admissionProof, policy.matchedEgressRule)
        }
        // Unwired (non-session context): the historical decision maps 1:1 — a risk/egress
        // approval still cards. When wired, a null permission is the session AutoProceed:
        // the call is card-free and the legacy card must NOT re-fire for it.
        if (permission == null) {
            val legacy = policy.decision as? PolicyDecision.RequiresApproval
            if (legacy != null) {
                return acquireAtAdmission(
                    request,
                    descriptor,
                    legacy.detail,
                    ctx,
                    admissionProof,
                    policy.matchedEgressRule,
                )
            }
        }
        return null
    }

    /** Reuse only an unconsumed admission proof during live rechecks, never refund an executed call. */
    private fun acquireAtAdmission(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
        detail: String,
        ctx: DispatchContext,
        existing: ApprovalProof?,
        rule: HighSensitivityRule?,
    ): ApprovalProof? {
        if (existing != null) {
            ctx.approvalAcquiredAt = clock.now().toEpochMilli()
            ctx.attemptProof = existing
            return existing
        }
        return acquireApproval(request, descriptor, PolicyDecision.RequiresApproval(detail), ctx, rule)
    }

    /**
     * HXA-209 B3 (ADR section 2 step 4): the session permission stage for one call. Inert (null)
     * when the seams are unwired. Otherwise the two-state tool availability is re-read LIVE
     * (disabled at any scope → stop before any card), the call's effect footprint is classified
     * by the wired [ToolEffectClassifier] and the ONE [SessionPermissionResolver] decides: a
     * denial is a stop (no card, no proof), an approval requirement is returned for the caller
     * to compose into the per-call card. The decision audit is recorded on [ctx] on every live
     * evaluation — the at-start recheck runs through this same method.
     */
    @Suppress("ReturnCount") // unwired seam, tool disable, policy stop and the live resolution
    // are distinct decisions; collapsing them hides the audit boundary
    private fun sessionPermissionResolution(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
        ctx: DispatchContext,
    ): SessionPermissionResolution? {
        val source = sessionPermissions ?: return null
        val disabled = disabledToolAvailability(request, descriptor)
        if (disabled != null) {
            stopped<Unit>(
                ctx,
                ToolDispatchOutcome.Denied(
                    DispatchOutcomeCode.TOOL_DISABLED,
                    "$disabled is disabled for this session and its scope",
                ),
                DecisionSource.USER,
            )
            return null
        }
        val classifier =
            effectClassifier ?: error("the effect classifier is unwired while the session permission stage is wired")
        val config = source.configFor(request.sessionId)
        val classification = classifier.classify(request, descriptor)
        val resolution =
            SessionPermissionResolver.resolve(config, classification.footprint, classification.rmCommandHit)
        ctx.sessionPermissionEvaluated =
            SessionPermissionDecisionAudit.from(config, classification, resolution)
        if (resolution is SessionPermissionResolution.Denied) {
            stopped<Unit>(
                ctx,
                ToolDispatchOutcome.Denied(
                    denialCode(resolution.code),
                    "session permission denied: ${resolution.reasons.describe()}",
                ),
                DecisionSource.USER,
            )
            return null
        }
        return resolution
    }

    /**
     * The live two-state availability of one tool identity (ADR section 1.1): outer disable
     * always wins, else the narrowest explicit state, default ENABLED.
     */
    private fun disabledToolAvailability(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
    ): String? {
        val source = toolAvailability ?: return null
        val keys = BashBackgroundPermission.keys(descriptor, BashBackgroundPermission.requested(request.args))
        val disabled =
            keys.firstOrNull { key ->
                val states =
                    source.statesFor(
                        sourceRef = descriptor.origin.canonicalOf(),
                        toolName = key,
                        sessionId = request.sessionId,
                        workspaceRef = (request.scope as? WorkspaceScope)?.workspaceId,
                    )
                effectiveAvailability(states.global, states.workspace, states.session) == ToolAvailabilityState.DISABLED
            }
        return when (disabled) {
            null -> null
            BashBackgroundPermission.AVAILABILITY_KEY -> "background bash execution"
            else -> "tool $disabled"
        }
    }

    /** The stable audit codes for a session-permission denial (HXA-209 B3). */
    private fun denialCode(code: PermissionDenyCode): DispatchOutcomeCode =
        when (code) {
            PermissionDenyCode.HARD_POLICY, PermissionDenyCode.TOOL_DISABLED -> DispatchOutcomeCode.POLICY_DENIED
            PermissionDenyCode.OPERATION_DENIED -> DispatchOutcomeCode.OPERATION_DENIED
            PermissionDenyCode.OPERATION_DENIED_DOMAIN -> DispatchOutcomeCode.OPERATION_DENIED_DOMAIN
        }

    /**
     * The card text for a session-permission approval (ADR section 2 step 4): the resolver's
     * precise reasons plus the operation class composed here. The composed
     * text never claims an auto-approval — the approval is the user's precise one-time decision
     * (section 5).
     */
    private fun composedPermissionDetail(
        permission: SessionPermissionResolution.RequiresApproval,
        policy: PolicyEvaluation,
    ): String = "Operation:${policy.operationClass}; " + permission.reasons.joinToString("; ") { it.reasonToken() }

    /** Clears the same-turn denial set for [turnId] (the agent loop calls this at turn end). */
    fun endTurn(turnId: String) {
        synchronized(deniedLock) {
            deniedByTurn.remove(turnId)
        }
    }

    /**
     * The action identity for the same-turn denial invariant: the SHA-256 of the
     * [ApprovalBinding.canonicalJson] with the call-instance id and the UI token removed.
     * The approval PROOF still binds the exact call (including toolCallId and uiToken);
     * only the "is this the same action the user just refused" check is instance-blind.
     */
    internal fun actionFingerprint(binding: ApprovalBinding): String =
        sha256Hex(binding.copy(toolCallId = ACTION_IDENTITY, uiToken = ACTION_IDENTITY).canonicalJson)

    /**
     * Stage 1: resolve the registered contract, the registered implementation and validate
     * the arguments. Returns the descriptor on success; on failure records
     * [DispatchContext.stopped] and returns null. `IllegalArgumentException` is the
     * registry's exact "unknown (name, version)" signal: mapping that specific exception
     * from that specific call to a stable rejection code is the stage's job, and the
     * exception text is deliberately not forwarded — the stable code plus the request
     * identity is the audit content. Any other failure propagates: a broken registry is
     * the fail-closed path documented on the class, never a silent success.
     */
    private fun validateStage(
        request: ToolDispatchRequest,
        ctx: DispatchContext,
    ): ToolDescriptor? {
        val binding =
            request.bindingRef
                ?.let(registry::resolveBinding)
                ?.takeIf { it.ref.name == request.toolName && it.ref.version == request.toolVersion }
        val descriptor = binding?.descriptor
        val executor = binding?.executor
        val validation: ToolSchemaValidation =
            descriptor?.let { ToolSchemaValidator.validate(it.inputSchema, request.args) }
                ?: ToolSchemaValidation.Valid
        ctx.descriptor = descriptor
        ctx.executor = executor
        return when {
            descriptor == null -> {
                stopped(
                    ctx,
                    ToolDispatchOutcome.Denied(
                        DispatchOutcomeCode.UNKNOWN_TOOL,
                        "unregistered tool: ${request.toolName.value} v${request.toolVersion.value}",
                    ),
                    DecisionSource.FRAMEWORK,
                )
            }

            validation is ToolSchemaValidation.Invalid -> {
                stopped(
                    ctx,
                    ToolDispatchOutcome.Denied(
                        DispatchOutcomeCode.INVALID_ARGUMENTS,
                        "arguments violate the registered schema: ${validation.reasons.joinToString("; ")}",
                    ),
                    DecisionSource.FRAMEWORK,
                )
            }

            else -> {
                descriptor
            }
        }
    }

    /**
     * A registry (name, version) lookup that turns the "unknown" signal into null.
     * `IllegalArgumentException` is exactly the signal the binding registry throws for an
     * unknown (name, version) pair — swallowing ONLY that type (with no text) is what
     * maps it to a stable rejection code downstream; every other exception propagates.
     */
    @Suppress("SwallowedException") // intentional: the registry "unknown" signal -> null, text dropped on purpose
    private fun <T> orNull(block: () -> T): T? =
        try {
            block()
        } catch (e: IllegalArgumentException) {
            null
        }

    /** Stage 4: same-turn check + typed acquisition; null (with [DispatchContext.stopped]) on stop. */
    private fun acquireApproval(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
        decision: PolicyDecision.RequiresApproval,
        ctx: DispatchContext,
        matchedEgressRule: HighSensitivityRule?,
    ): ApprovalProof? {
        val recipient = imageRecipient(request, descriptor, ctx.sessionPermissionEvaluated)
        val binding = buildBinding(request, descriptor).copy(imageRecipientHash = recipient?.hash)
        ctx.bindingHash = binding.hash
        val fingerprint = actionFingerprint(binding)
        ctx.actionFingerprint = fingerprint
        if (fingerprint in deniedFor(request.turnId)) {
            return stopped(
                ctx,
                ToolDispatchOutcome.Denied(
                    DispatchOutcomeCode.SAME_TURN_DENIED,
                    "already denied this exact action in this turn; materially new arguments or scope required",
                ),
                DecisionSource.USER,
            )
        }
        val acquisition =
            approvals.acquire(
                ApprovalRequest(
                    binding,
                    decision.detail,
                    ctx.operationClass ?: error("operation class unset before the approval stage"),
                    request.cancel,
                    matchedEgressRule,
                    imageRecipient = recipient,
                ).let { lifecycle.observeApproval(it, request, ctx.sessionPermissionEvaluated) },
            )
        return resolveAcquisition(acquisition, request.turnId, fingerprint, ctx)
    }

    private fun resolveAcquisition(
        acquisition: ApprovalAcquisition,
        turnId: String,
        fingerprint: String,
        ctx: DispatchContext,
    ): ApprovalProof? {
        if (acquisition != ApprovalAcquisition.DeliveryFailed) ctx.approvalAcquiredAt = clock.now().toEpochMilli()
        return when (acquisition) {
            is ApprovalAcquisition.Approved -> {
                ctx.attemptProof = acquisition.proof
                acquisition.proof
            }

            is ApprovalAcquisition.Rejected -> {
                // A record the user DECIDED DENIED is a user-side stop for the SAME action
                // identity: record the fingerprint so the exact action is not re-presented
                // in this turn (HXA-035 invariant — the broker may surface this as
                // Rejected(DENIED) from its mint chain, not only as the dedicated Denied
                // object). The other codes are per-RECORD storage states (consumed,
                // not-found, pending, expired window) and say nothing about the action:
                // a materially changed action (new fingerprint) must still be approvable.
                if (acquisition.code == MintRejectionCode.DENIED) {
                    markDenied(turnId, fingerprint)
                }
                stopped(
                    ctx,
                    ToolDispatchOutcome.Denied(
                        rejectionCode(acquisition.code),
                        "approval not consumable: ${acquisition.code.name.lowercase()}",
                    ),
                    if (acquisition.code == MintRejectionCode.DENIED) DecisionSource.USER else DecisionSource.FRAMEWORK,
                )
            }

            ApprovalAcquisition.DeliveryFailed -> {
                stopped(
                    ctx,
                    ToolDispatchOutcome.ExecutionFailed(
                        DispatchOutcomeCode.TOOL_FAILED,
                        "Approval request delivery failed before tool execution.",
                        sideEffectFree = true,
                    ),
                    DecisionSource.FRAMEWORK,
                )
            }

            ApprovalAcquisition.Denied -> {
                markDenied(turnId, fingerprint)
                stopped(
                    ctx,
                    ToolDispatchOutcome.Denied(
                        DispatchOutcomeCode.APPROVAL_DENIED,
                        "the user denied this exact action",
                    ),
                    DecisionSource.USER,
                )
            }
        }
    }

    /** Reserve control capacity only for the trusted execution wrapper. */
    private fun executionRunner(executor: ToolExecutor): ToolDeadlineRunner =
        if (executionOwnership?.isControlExecutor(executor) == true) {
            ToolDeadlineRunner(clock, ToolExecutionPools.control)
        } else {
            deadlineRunner
        }

    /** Stages 5-6: cancel gate, then execution — spending the proof exactly when it starts. */
    private fun executeStage(
        request: ToolDispatchRequest,
        proof: ApprovalProof?,
        ctx: DispatchContext,
        startedAt: Instant,
    ): ToolDispatchOutcome {
        checkNotNull(ctx.descriptor) { "executeStage reached before validate" }
        val executor = ctx.executor ?: error("executeStage reached before validate")
        val prepared = prepareExecution(request, proof, ctx) ?: return finishStop(request, startedAt, ctx)
        val execStart = prepared.started
        val call = prepared.call
        val guardedExecutor = executionOwnership?.guard(executor) ?: executor
        val result =
            executionRunner(executor).executeWithinDeadline(
                ctx.preparedInput?.guard(guardedExecutor) ?: guardedExecutor,
                call,
                onWorkerStart = { recordExecutorEntry(request, ctx) },
            ) { source ->
                recordFrameworkStop(ctx, source)
            }
        return settleExecutionResult(request, startedAt, ctx, execStart, result)
    }

    private fun recordExecutorEntry(
        request: ToolDispatchRequest,
        ctx: DispatchContext,
    ) {
        lifecycle.event(request, "execution_started")
        ctx.executionStartedAt = clock.now().toEpochMilli()
        ctx.workerStartNanos = System.nanoTime()
        request.onExecutorEntry()
    }

    private fun recordFrameworkStop(
        ctx: DispatchContext,
        source: String,
    ) {
        ctx.executionDetail =
            buildJsonObject {
                put("cancelSource", source)
                put("observedAtEpochMillis", clock.now().toEpochMilli())
            }
    }

    private data class PreparedExecution(
        val started: Instant,
        val call: ExecutableToolCall,
    )

    private fun prepareExecution(
        request: ToolDispatchRequest,
        proof: ApprovalProof?,
        ctx: DispatchContext,
    ): PreparedExecution? {
        val start = commitExecutionStart(request, proof, ctx) ?: return null
        request.onExecutionStarting()
        return PreparedExecution(start, buildCall(request, requireNotNull(ctx.descriptor), start))
    }

    /** Both execution paths publish through this single output verification and audit boundary. */
    private fun settleExecutionResult(
        request: ToolDispatchRequest,
        startedAt: Instant,
        ctx: DispatchContext,
        execStart: Instant,
        result: ToolExecutorResult?,
    ): ToolDispatchOutcome {
        val descriptor = requireNotNull(ctx.descriptor)
        // A watchdog settlement has its own observation; never infer what the worker observed.
        ctx.executionDetail = executorAuditDetail(result) ?: ctx.executionDetail
        return when (result) {
            null -> {
                finish(
                    request,
                    startedAt,
                    ctx,
                    ToolDispatchOutcome.ExecutionFailed(
                        DispatchOutcomeCode.TIMEOUT,
                        "tool deadline expired before executor submission; no effects were produced",
                        sideEffectFree = true,
                    ),
                    DecisionSource.FRAMEWORK,
                )
            }

            is ToolExecutorResult.Received -> {
                bindOutput(result.output, result.modelContent, descriptor, execStart, ctx)?.let { bound ->
                    ctx.outputHash = bound.outputHash.hex
                    ctx.outputTruncated = bound.truncated
                    val received =
                        bound.copy(
                            visualArtifact = result.visualArtifact,
                            visualArtifacts = if (bound.truncated) emptyList() else result.visualArtifacts,
                            mediaOmissions = result.mediaOmissions,
                        )
                    val outcome =
                        when (result) {
                            is ToolExecutorResult.FailedWithOutput -> {
                                ToolDispatchOutcome.ExecutionFailed(
                                    DispatchOutcomeCode.TOOL_FAILED,
                                    "Tool returned a failure result",
                                    result = received,
                                )
                            }

                            is ToolExecutorResult.Completed -> {
                                ToolDispatchOutcome.Succeeded(received)
                            }
                        }
                    finish(request, startedAt, ctx, outcome, sourceOf(ctx.attemptProof))
                } ?: finishStop(request, startedAt, ctx)
            }

            else -> {
                finishExecutionFailure(request, startedAt, ctx, result)
            }
        }
    }

    /**
     * Commits the execution start — spending the proof exactly when the effect begins. When a
     * new ASK (or a refusal) lands in the live re-read between the first evaluation and start,
     * the loop re-acquires through the SAME per-call card path — an already-acquired exact
     * proof satisfies it without a second card, a stop wins.
     */
    private fun commitExecutionStart(
        request: ToolDispatchRequest,
        initialProof: ApprovalProof?,
        ctx: DispatchContext,
    ): Instant? {
        var proof = initialProof
        val descriptor = ctx.descriptor ?: error("missing descriptor")
        while (ctx.stopped == null) {
            val started: Instant? =
                if (request.cancel.isCancelled()) {
                    recordFrameworkStop(ctx, "CANCEL_SIGNAL_BEFORE_EXECUTION")
                    stopped(ctx, ToolDispatchOutcome.Cancelled, DecisionSource.FRAMEWORK)
                } else if (!mayStart(request, descriptor, proof, ctx)) {
                    null
                } else {
                    admitAndConsume(request, proof, ctx)
                }
            if (started != null || ctx.stopped != null) return started
            // A new ASK arrived after the first evaluation. Acquire, then recheck again.
            proof = policyStage(request, descriptor, ctx, proof)
        }
        return null
    }

    private fun admitAndConsume(
        request: ToolDispatchRequest,
        proof: ApprovalProof?,
        ctx: DispatchContext,
    ): Instant? {
        // Admission orders revocation under a short memory-only lock. The admitted
        // ctx.executor remains pinned; durable proof consumption never holds that lock.
        val admitted = registry.admit(requireNotNull(request.bindingRef)) { true }
        if (admitted != true) {
            return stopped(
                ctx,
                ToolDispatchOutcome.Denied(
                    DispatchOutcomeCode.UNKNOWN_TOOL,
                    "tool binding was replaced or revoked before admission; rediscover before a new call",
                ),
                DecisionSource.FRAMEWORK,
            )
        }
        if (proof == null) {
            val permission = ctx.sessionPermissionEvaluated
            lifecycle.authorization(
                request,
                "ALLOW",
                if (permission ==
                    null
                ) {
                    "POLICY"
                } else {
                    "SESSION_PERMISSION"
                },
                permission,
            )
        }
        proof?.let { approvals.consume(it) }
        val started = clock.now()
        ctx.sessionPermissionAtStart = ctx.sessionPermissionEvaluated
        return started
    }

    /** Request assembly reads already-persisted facts only; this never asks approval or starts a query. */
    fun mayReadJobObservation(
        request: ToolDispatchRequest,
        evidence: JsonObject,
    ): Boolean {
        val binding = request.bindingRef?.let(registry::resolveBinding) ?: return false
        val executor = binding.executor as? JobObservationExecutor
        return executor != null && mayStart(request, binding.descriptor, null, DispatchContext()) &&
            executor.acceptsEvidence(request.sessionId, evidence)
    }

    @Suppress("ReturnCount") // Keep binding, permission and policy refusals explicit.
    private fun mayStart(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
        proof: ApprovalProof?,
        ctx: DispatchContext,
    ): Boolean {
        if (request.bindingRef?.let(registry::resolveBinding)?.descriptor != descriptor) {
            stopped<Unit>(
                ctx,
                ToolDispatchOutcome.Denied(DispatchOutcomeCode.UNKNOWN_TOOL, "tool contract changed before start"),
                DecisionSource.FRAMEWORK,
            )
            return false
        }
        val capabilities = capabilityCenter.evaluate(descriptor.requiredCapabilities + request.routeCapabilities)
        val policy =
            policyEngine.evaluate(
                buildDispatchPolicyInput(request, descriptor, capabilities.missing.toSet()),
                ruleProvider(),
            )
        // HXA-209 (ADR section 4): the session permission stage is re-run LIVE right before
        // the effect begins — a mode change, a new DENY or a tool disable that landed while
        // the call sat in the queue is honored, never silently waived. A refusal stops the
        // start (the stage returns null when it stops — the stop must win over the checks
        // below); an approval requirement is satisfied only by the exact proof already
        // acquired (the recheck through the same stage keeps the at-start audit fact).
        val permission = sessionPermissionResolution(request, descriptor, ctx)
        if (ctx.stopped != null) return false
        if (permission is SessionPermissionResolution.RequiresApproval && proof == null) return false
        // Recheck concrete policy denials immediately before execution.
        val deny = policy.decision as? PolicyDecision.Deny
        if (deny != null) {
            stopped<Unit>(
                ctx,
                ToolDispatchOutcome.Denied(
                    DispatchOutcomeCode.POLICY_DENIED,
                    "policy ${deny.code.name}: ${deny.detail}",
                ),
                DecisionSource.POLICY,
            )
            return false
        }
        // Unwired (legacy fail-closed): a live risk/egress approval still needs its proof.
        if (
            sessionPermissions == null &&
            policy.decision is PolicyDecision.RequiresApproval &&
            proof == null
        ) {
            return false
        }
        return true
    }

    /** The non-completed executor outcomes: stable codes, side-effect state as the executor confirms it. */
    private fun finishExecutionFailure(
        request: ToolDispatchRequest,
        startedAt: Instant,
        ctx: DispatchContext,
        result: ToolExecutorResult,
    ): ToolDispatchOutcome {
        val failure =
            when (result) {
                ToolExecutorResult.TimedOut -> {
                    ToolDispatchOutcome.ExecutionFailed(
                        DispatchOutcomeCode.TIMEOUT,
                        "tool exceeded its deadline; verify possible effects before retrying",
                        requiresReview = true,
                    )
                }

                is ToolExecutorResult.TimedOutWithEffectTruth -> {
                    ToolDispatchOutcome.ExecutionFailed(
                        DispatchOutcomeCode.TIMEOUT,
                        result.detail,
                        result.sideEffectFree,
                        result.requiresReview,
                    )
                }

                ToolExecutorResult.Cancelled -> {
                    ToolDispatchOutcome.ExecutionFailed(
                        DispatchOutcomeCode.CANCELLED_AFTER_START,
                        "cancellation fired after execution started; side-effect state is unknown",
                        requiresReview = true,
                    )
                }

                is ToolExecutorResult.CancelledWithEffectTruth -> {
                    ToolDispatchOutcome.ExecutionFailed(
                        DispatchOutcomeCode.CANCELLED_AFTER_START,
                        result.detail,
                        result.sideEffectFree,
                        result.requiresReview,
                    )
                }

                is ToolExecutorResult.Failed -> {
                    ToolDispatchOutcome.ExecutionFailed(
                        DispatchOutcomeCode.TOOL_FAILED,
                        result.detail,
                        result.sideEffectFree,
                        result.requiresReview,
                    )
                }

                else -> {
                    error("unhandled executor result: $result")
                }
            }
        return finish(request, startedAt, ctx, failure, DecisionSource.FRAMEWORK)
    }

    /** The executor deadline takes the stricter descriptor timeout and current runtime budget. */
    private fun buildCall(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
        execStart: Instant,
    ): ExecutableToolCall =
        ExecutableToolCall(
            toolCallId = request.toolCallId,
            toolName = request.toolName.value,
            toolVersion = request.toolVersion.value.toString(),
            args = request.args,
            executionTarget = request.executionTarget,
            deadline =
                execStart.plusMillis(
                    minOf(descriptor.timeout.inWholeMilliseconds, request.remainingExecutionMillis().coerceAtLeast(0)),
                ),
            cancel = request.cancel,
            sessionId = request.sessionId,
            turnId = request.turnId,
            skillListBindings = request.skillListBindings,
            observedFileVersion = request.observedFileVersion,
            authorizationScopeRef = request.scope?.toScopeRef(),
            agentMode = request.mode,
            chatToolsEnabled = request.chatToolsEnabled,
        )

    /** Stage 7: output schema verification + canonical hash + byte-cap truncation. */
    private fun bindOutput(
        output: JsonElement,
        modelContent: JsonElement,
        descriptor: ToolDescriptor,
        execStart: Instant,
        ctx: DispatchContext,
    ): BoundToolResult? {
        val validation = ToolSchemaValidator.validate(descriptor.outputSchema, output)
        if (validation is ToolSchemaValidation.Invalid) {
            return stopped(
                ctx,
                ToolDispatchOutcome.ExecutionFailed(
                    DispatchOutcomeCode.INVALID_OUTPUT,
                    "tool output violates the registered output schema: ${validation.reasons.joinToString("; ")}",
                    sideEffectFree = ctx.executor is JobObservationExecutor,
                    requiresReview = ctx.executor !is JobObservationExecutor,
                ),
                DecisionSource.FRAMEWORK,
            )
        }
        val canonical = CanonicalArgs.canonicalize(output)
        val fullHash = Sha256(sha256Hex(canonical))
        val maxBytes = descriptor.maxOutputBytes.toInt()
        var used = 0
        var end = 0
        while (end < canonical.length) {
            // A surrogate pair is one 4-byte UTF-8 char: budget and truncate it as an
            // atomic unit so the cut never splits a pair into an orphan surrogate, and a
            // 4-byte char is not over-counted as two 3-byte chars (which would truncate
            // early and end the payload on an unpaired high surrogate).
            val c = canonical[end]
            val isPair =
                c.isHighSurrogate() &&
                    end + 1 < canonical.length &&
                    canonical[end + 1].isLowSurrogate()
            val charBytes = if (isPair) 4 else charUtf8Length(c)
            if (used + charBytes > maxBytes) break
            used += charBytes
            end += if (isPair) 2 else 1
        }
        val truncated = end < canonical.length
        val payload = canonical.substring(0, end)
        val millis = Duration.between(execStart, clock.now()).toMillis()
        return if (modelContent !== output && !ToolJsonBudget.fitsOutput(modelContent, maxBytes)) {
            stopped(
                ctx,
                ToolDispatchOutcome.ExecutionFailed(
                    DispatchOutcomeCode.INVALID_OUTPUT,
                    "tool model content is invalid or exceeds the registered output bound",
                    requiresReview = true,
                ),
                DecisionSource.FRAMEWORK,
            )
        } else {
            BoundToolResult(
                payload,
                fullHash,
                truncated,
                millis,
                modelContent = modelContent.takeUnless { truncated },
            )
        }
    }

    /** Finishes a dispatch that a stage stopped: emits the audit event and returns the stop outcome. */
    private fun finishStop(
        request: ToolDispatchRequest,
        startedAt: Instant,
        ctx: DispatchContext,
    ): ToolDispatchOutcome {
        val stop = ctx.stopped ?: error("stage stopped without recording an outcome")
        return finish(request, startedAt, ctx, stop.outcome, stop.source)
    }

    /**
     * Records a terminal stop on the per-dispatch context and returns null (stage stop).
     * Generic in the stage's return type so `return stopped(ctx, ...)` compiles for
     * ToolDescriptor?, ApprovalProof? and BoundToolResult? alike.
     */
    private fun <T> stopped(
        ctx: DispatchContext,
        outcome: ToolDispatchOutcome,
        source: DecisionSource,
    ): T? {
        ctx.stopped = DispatchContext.StopResult(outcome, source)
        return null
    }

    /** Stage 8: emit the single audit event and return the outcome. */
    private fun finish(
        request: ToolDispatchRequest,
        startedAt: Instant,
        ctx: DispatchContext,
        outcome: ToolDispatchOutcome,
        source: DecisionSource,
    ): ToolDispatchOutcome {
        val code =
            when (outcome) {
                is ToolDispatchOutcome.Denied -> outcome.code
                is ToolDispatchOutcome.ExecutionFailed -> outcome.code
                ToolDispatchOutcome.Cancelled -> DispatchOutcomeCode.CANCELLED_BEFORE_START
                is ToolDispatchOutcome.Succeeded -> DispatchOutcomeCode.SUCCESS
            }
        val fact =
            DispatchAuditEvent(
                correlationId = request.toolCallId,
                turnId = request.turnId,
                sessionId = request.sessionId,
                toolName = request.toolName.value,
                toolVersion = request.toolVersion.value.toString(),
                queuedAt = request.queuedAt,
                startedAt = startedAt.toEpochMilli(),
                policyDecidedAt = ctx.policyDecidedAt,
                approvalAcquiredAt = ctx.approvalAcquiredAt,
                executionStartedAt = ctx.executionStartedAt,
                finishedAt = clock.now().toEpochMilli(),
                code = code,
                decisionSource = source,
                operationClass = ctx.operationClass,
                bindingHash = ctx.bindingHash,
                actionFingerprint = ctx.actionFingerprint,
                outputHash = ctx.outputHash,
                outputTruncated = ctx.outputTruncated,
                attemptId = ctx.attemptId,
                executionDetail = ctx.executionDetail,
                jobObservation =
                    ctx.executor is JobObservationExecutor && code == DispatchOutcomeCode.SUCCESS &&
                        !ctx.outputTruncated && ctx.executionDetail != null,
                sessionPermissionEvaluated = ctx.sessionPermissionEvaluated,
                sessionPermissionAtStart = ctx.sessionPermissionAtStart,
            )
        audit.record(fact)
        lifecycle.settled(request, outcome, fact, ctx.workerStartNanos)
        return outcome
    }

    /** The approval binding: registry contract facts + trusted request facts; args hashed canonically. */
    private fun buildBinding(
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
    ): ApprovalBinding =
        ApprovalBinding(
            toolCallId = request.toolCallId,
            toolName = descriptor.name.value,
            toolVersion = descriptor.version.value.toString(),
            schemaHash = descriptor.schemaHash.hex,
            // ADR-0011 (HXA-042): the FULL security-descriptor contract is bound, so a contract
            // that keeps (name, version, schema) constant but changes a security field yields a
            // different binding — a stale approval can never authorize the changed contract.
            contractHash = descriptor.contractHash.hex,
            scopeRef = request.scope?.toScopeRef() ?: UNSCOPED_SCOPE_REF,
            sessionId = request.sessionId,
            executionTarget = request.executionTarget,
            uiToken = request.uiToken,
            observedFileVersion = request.observedFileVersion,
            argsHash = sha256Hex(CanonicalArgs.canonicalize(request.args)),
            implementationIdentity =
                request.bindingRef
                    ?.let { ref ->
                        kotlinx.serialization.json
                            .JsonArray(
                                listOf(ref.owner, ref.implementationRevision)
                                    .map { kotlinx.serialization.json.JsonPrimitive(it) },
                            ).toString()
                    }.orEmpty(),
        )

    private fun deniedFor(turnId: String): Set<String> =
        synchronized(deniedLock) {
            deniedByTurn[turnId]?.toSet() ?: emptySet()
        }

    private fun markDenied(
        turnId: String,
        fingerprint: String,
    ) {
        synchronized(deniedLock) {
            deniedByTurn.getOrPut(turnId) { mutableSetOf() }.add(fingerprint)
            if (deniedByTurn.size > MAX_TRACKED_TURNS) {
                val lru = deniedByTurn.keys.first()
                if (lru != turnId) deniedByTurn.remove(lru)
            }
        }
    }

    private fun rejectionCode(code: MintRejectionCode): DispatchOutcomeCode =
        when (code) {
            MintRejectionCode.NOT_FOUND -> DispatchOutcomeCode.APPROVAL_NOT_FOUND
            MintRejectionCode.PENDING -> DispatchOutcomeCode.APPROVAL_PENDING
            MintRejectionCode.DENIED -> DispatchOutcomeCode.APPROVAL_DENIED
            MintRejectionCode.EXPIRED -> DispatchOutcomeCode.APPROVAL_EXPIRED
            MintRejectionCode.CONSUMED -> DispatchOutcomeCode.APPROVAL_CONSUMED
        }

    private fun sourceOf(proof: ApprovalProof?): DecisionSource =
        if (proof !=
            null
        ) {
            DecisionSource.USER
        } else {
            DecisionSource.POLICY
        }

    private fun sha256Hex(text: String): String =
        Hex.encode(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private fun charUtf8Length(c: Char): Int =
        when {
            c.code < 0x80 -> 1
            c.code < 0x800 -> 2
            c.code < 0x10000 -> 3
            else -> 4
        }

    companion object {
        /** The action-identity placeholder for the call-instance id and UI token (see [actionFingerprint]). */
        const val ACTION_IDENTITY = "action"

        /** Calls without a user scope bind this canonical scope ref (never blank — the hash needs a value). */
        const val UNSCOPED_SCOPE_REF = "unscoped"

        /** Bounded memory for same-turn denial sets (least-recently-used eviction). */
        const val MAX_TRACKED_TURNS = 128

        /** Bounded real workers; timed-out tasks retain capacity until the executor actually exits. */
        val EXECUTOR_SERVICE: ExecutorService = ToolExecutionPools.ordinary
    }

    /** Per-dispatch mutable state shared by the stage methods (one instance per dispatch). */
    private class DispatchContext(
        val synchronous: Boolean = false,
    ) {
        var preparedInput: AttemptInput? = null

        /** HXA-209 B3: the session-permission decision facts (evaluation and at-start recheck). */
        var sessionPermissionEvaluated: SessionPermissionDecisionAudit? = null
        var sessionPermissionAtStart: SessionPermissionDecisionAudit? = null

        /** 1-based attempt number within this dispatch (doc 11 section 3.3 attemptId). */
        val attemptId: Int = 1
        var policyDecidedAt: Long? = null
        var operationClass: ToolOperationClass? = null
        var approvalAcquiredAt: Long? = null

        @Volatile var workerStartNanos: Long? = null
        var executionStartedAt: Long? = null
        var bindingHash: String? = null
        var actionFingerprint: String? = null
        var outputHash: String? = null
        var outputTruncated: Boolean = false
        var executionDetail: JsonObject? = null
        var stopped: StopResult? = null
        var descriptor: ToolDescriptor? = null
        var executor: ToolExecutor? = null

        /** The proof THIS attempt will spend at execution start (null = approval-free). */
        var attemptProof: ApprovalProof? = null

        data class StopResult(
            val outcome: ToolDispatchOutcome,
            val source: DecisionSource,
        )
    }
}

private fun executorAuditDetail(result: ToolExecutorResult?): kotlinx.serialization.json.JsonObject? =
    when (result) {
        is ToolExecutorResult.Completed -> result.auditDetail
        is ToolExecutorResult.FailedWithOutput -> result.auditDetail
        is ToolExecutorResult.Failed -> result.auditDetail
        is ToolExecutorResult.TimedOutWithEffectTruth -> result.auditDetail
        is ToolExecutorResult.CancelledWithEffectTruth -> result.auditDetail
        else -> null
    }
