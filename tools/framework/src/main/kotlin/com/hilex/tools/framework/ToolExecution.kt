package com.hilex.tools.framework

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolVersion
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Instant

/**
 * One registered tool implementation, atomically bound with its exact descriptor in ToolRegistry.
 * Availability is distinct from installation; a missing or revoked binding fails before execution.
 * Trusted Job observers enter through dispatchCompletion; this synchronous method never waits for them.
 */
interface ToolExecutor {
    /** Optional trusted binding contract, never derived from a descriptor or tool arguments. */
    val deadlineEffects: ToolDeadlineEffects? get() = null

    /** Opt in only when execute observes call.cancel and can return its own terminal effect facts. */
    val supportsCooperativeCancellation: Boolean get() = false

    /**
     * Runs one validated call. [call.deadline] is an absolute bound the implementation must
     * honor: when it cannot finish before the deadline it returns
     * [ToolExecutorResult.TimedOut] (the dispatcher turns that into the stable timeout
     * error, security doc section 7.3).
     */
    fun execute(call: ExecutableToolCall): ToolExecutorResult
}

/** A binding either only observes, or must cross the supplied fence before its first possible effect. */
class ToolDeadlineEffects(
    val noEffectDetail: String,
    val uncertainDetail: String? = null,
) {
    internal fun noEffectTimeout() =
        ToolExecutorResult.TimedOutWithEffectTruth(noEffectDetail, sideEffectFree = true, requiresReview = false)
}

internal class ToolDeadlineFence(
    private val effects: ToolDeadlineEffects,
) {
    private var entered = false
    private var closed = false

    /** Null admits dispatch. Once the watchdog proves no dispatch, even a late worker cannot enter. */
    @Synchronized
    fun enterEffect(): ToolExecutorResult.TimedOutWithEffectTruth? {
        check(effects.uncertainDetail != null) { "An observation cannot dispatch an effect" }
        if (closed) return settle()
        entered = true
        return null
    }

    @Synchronized
    internal fun settle(): ToolExecutorResult.TimedOutWithEffectTruth {
        closed = true
        return if (entered) {
            ToolExecutorResult.TimedOutWithEffectTruth(requireNotNull(effects.uncertainDetail), false, true)
        } else {
            effects.noEffectTimeout()
        }
    }
}

/** Admission was cancelled before invoking the bound executor; no effect could have started. */
internal fun ToolExecutor.cancelledBeforeStart(): ToolExecutorResult =
    if (supportsCooperativeCancellation) {
        ToolExecutorResult.CancelledWithEffectTruth(
            "Cancelled before execution started.",
            sideEffectFree = true,
            requiresReview = false,
        )
    } else {
        ToolExecutorResult.Cancelled
    }

/**
 * What the dispatcher hands to an executor: fully validated and bound. Arguments already
 * passed the input schema (all violations), the execution target is the platform-decided
 * binding, and the deadline encodes the descriptor's hard timeout (doc 02 section 7.1
 * Timeout/Cancellation 包装).
 */
data class ExecutableToolCall(
    val toolCallId: String,
    val toolName: String,
    val toolVersion: String,
    val args: JsonObject,
    val executionTarget: ExecutionTargetType,
    val deadline: Instant,
    val cancel: CancelSignal,
    /** Trusted local ownership context; never supplied by model arguments. */
    val sessionId: String? = null,
    val turnId: String? = null,
    /** Exact user scope resolved by the Dispatcher, never a model argument. */
    val authorizationScopeRef: String? = null,
    /** Original trusted user mode. A generated script cannot replace Plan with Act. */
    val agentMode: com.hilex.core.model.AgentMode = com.hilex.core.model.AgentMode.ACT,
    val chatToolsEnabled: Boolean = false,
    /** Ephemeral per-execution callback; never part of model arguments, canonical hashes or durable records. */
    val hostToolBridge: HostToolBridge? = null,
    val observedFileVersion: Sha256? = null,
    /** Per-attempt fence shared only by the watchdog and this bound executor. */
    val beginDeadlineEffect: (() -> ToolExecutorResult.TimedOutWithEffectTruth?)? = null,
    /** Original model request bindings for Skill list annotations; never accepted from tool arguments. */
    val skillListBindings: Map<String, Map<String, String>> = emptyMap(),
)

/**
 * The executor's terminal report for one call; exactly one of the four. [Completed] and [Failed]
 * carry the optional bounded, REDACTED [Completed.auditDetail] (HXA-053) — executor-reported
 * hashes, sizes and fixed limits, NEVER an argument or output body (doc 11: audit records no
 * bodies). The dispatcher routes it onto the single per-dispatch audit event so an execution with
 * its own audit fields (QuickJS source/output SHA-256, input summary, applied limits, terminal JS
 * status — doc 03 section 4.8) reaches the audit chain through the SAME single-emitter pipeline as
 * every other tool. Null for tools that report none.
 */
sealed interface ToolExecutorResult {
    /** A completed remote or local invocation with output awaiting the same schema and byte checks. */
    sealed interface Received : ToolExecutorResult {
        val output: JsonElement
        val modelContent: JsonElement
        val visualArtifact: com.hilex.core.model.VisualArtifact?
        val visualArtifacts: List<com.hilex.core.model.VisualArtifact>
        val mediaOmissions: Set<com.hilex.core.model.ToolMediaOmission>
    }

    /**
     * Finished within the deadline; [output] is the raw (unvalidated) tool output.
     * [auditDetail] is the optional redacted executor metadata — never model-visible (the model
     * sees [output] only), routed to the audit event by the dispatcher.
     */
    data class Completed(
        override val output: JsonElement,
        val auditDetail: JsonObject? = null,
        override val visualArtifact: com.hilex.core.model.VisualArtifact? = null,
        override val modelContent: JsonElement = output,
        override val visualArtifacts: List<com.hilex.core.model.VisualArtifact> = emptyList(),
        override val mediaOmissions: Set<com.hilex.core.model.ToolMediaOmission> = emptySet(),
    ) : Received

    /** A received business failure with output, not an unknown transport outcome or replay instruction. */
    data class FailedWithOutput(
        override val output: JsonElement,
        val auditDetail: JsonObject? = null,
        override val visualArtifact: com.hilex.core.model.VisualArtifact? = null,
        override val modelContent: JsonElement = output,
        override val visualArtifacts: List<com.hilex.core.model.VisualArtifact> = emptyList(),
        override val mediaOmissions: Set<com.hilex.core.model.ToolMediaOmission> = emptySet(),
    ) : Received

    /**
     * A terminal tool failure with a stable, model-visible message.
     *
     * [sideEffectFree] is the platform executor's CONFIRMED report that this attempt
     * produced no side effect. It reports execution truth to the model/recovery path;
     * Dispatcher never uses the flag to replay the business action. Examples: the companion Runtime's
     * Binder died before the Job was accepted, a connection failed before the request was
     * sent. When in doubt this MUST stay false — an unconfirmed failure is terminal and
     * the next run of the same action is a NEW ToolCall with a new approval.
     *
     * [auditDetail] is the optional redacted executor metadata routed to the audit event (the
     * model sees [detail] only).
     */
    data class Failed(
        val detail: String,
        val sideEffectFree: Boolean = false,
        /** True when execution may have produced effects that cannot yet be verified. */
        val requiresReview: Boolean = false,
        val auditDetail: JsonObject? = null,
    ) : ToolExecutorResult {
        init {
            require(!sideEffectFree || !requiresReview) {
                "a confirmed side-effect-free failure cannot require side-effect review"
            }
        }
    }

    /** The deadline was reached (or the implementation chose to stop at it). */
    data object TimedOut : ToolExecutorResult

    /** Executor-confirmed effect truth for a deadline terminal. Generic watchdog timeouts use [TimedOut]. */
    data class TimedOutWithEffectTruth(
        val detail: String,
        val sideEffectFree: Boolean,
        val requiresReview: Boolean,
        val auditDetail: JsonObject? = null,
    ) : ToolExecutorResult {
        init {
            require(!sideEffectFree || !requiresReview) {
                "a confirmed side-effect-free timeout cannot require side-effect review"
            }
        }
    }

    /** The cancel signal fired while running; side-effect state is unknown to the framework. */
    data object Cancelled : ToolExecutorResult

    /** Executor-confirmed effect truth for a cancellation that happened after execution started. */
    data class CancelledWithEffectTruth(
        val detail: String,
        val sideEffectFree: Boolean,
        val requiresReview: Boolean,
        val auditDetail: JsonObject? = null,
    ) : ToolExecutorResult {
        init {
            require(!sideEffectFree || !requiresReview) {
                "a confirmed side-effect-free cancellation cannot require side-effect review"
            }
        }
    }
}

/** Settlement owns the preparation until the physical worker takes it (and only then releases it at exit). */
internal class AttemptInput(
    input: AutoCloseable,
) : AutoCloseable {
    private val pending =
        java.util.concurrent.atomic
            .AtomicReference<AutoCloseable?>(input)

    override fun close() {
        pending.getAndSet(null)?.close()
    }

    fun guard(executor: ToolExecutor): ToolExecutor =
        object : ToolExecutor by executor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                val input = pending.getAndSet(null) ?: return ToolExecutorResult.Cancelled
                return input.use { executor.execute(call) }
            }
        }
}
