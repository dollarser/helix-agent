package com.hilex.app.application.tools

import com.hilex.core.agent.ToolLoopProgress
import com.hilex.core.model.Capability
import com.hilex.core.model.ToolOperationClass
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.JobObservationEvidence
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Uses persisted canonical business arguments and complete content fingerprints, never UI summaries alone. */
internal class DurableToolLoopProgress(
    private val store: ToolGatewayStore,
    private val registry: ToolRegistry,
) {
    fun evaluate(turnId: String): ToolLoopProgress.Decision {
        val history = store.loopHistory(turnId)
        val descriptors = registry.all().associateBy { it.name.value to it.version.value.toString() }
        return fromHistory(history.calls, history.results::get, { history.observations[it.id] }) { name, version ->
            descriptors[name to version]
        }
    }

    companion object {
        private fun observationFact(payload: JsonObject): ToolLoopProgress.Fact? =
            try {
                val fingerprint = JobObservationEvidence.fingerprint(payload)
                val awaiting = JobObservationEvidence.waiting(payload)
                ToolLoopProgress.Fact(fingerprint, awaiting)
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: IllegalStateException) {
                null
            }

        fun fromHistory(
            calls: List<ToolDispatchCall>,
            resultFor: (String) -> ToolLoopResult?,
            observationFor: (ToolDispatchCall) -> JsonObject? = { null },
            descriptorFor: (String, String) -> ToolDescriptor?,
        ): ToolLoopProgress.Decision {
            // Resolve each durable row once, so both classifiers see the same bounded facts.
            val history =
                calls.takeLast(ToolLoopProgress.WINDOW).map { call ->
                    HistoryEntry(call, resultFor(call.id), descriptorFor(call.name, call.version))
                }
            val observations =
                history.map { (call, result, descriptor) ->
                    if (call.state == "COMPLETED" && result?.verified == true) {
                        val fact = observationFor(call)?.let(::observationFact)
                        if (fact != null) return@map fact
                    }
                    val denied = call.state in setOf("DENIED", "FAILED") && result?.status in setOf("DENIED", "FAILED")
                    val stableRead = stableRead(descriptor, call, result)
                    ToolLoopProgress.Fact(
                        if (result == null || (!denied && !stableRead)) {
                            null
                        } else {
                            listOf(
                                call.name,
                                call.version,
                                call.argsHash,
                                result.status,
                                result.contentRef,
                                result.summary,
                            ).let { values -> JsonArray(values.map { JsonPrimitive(it) }).toString() }
                        },
                    )
                }
            val exact = ToolLoopProgress.evaluateFacts(observations)
            if (exact != ToolLoopProgress.Decision.CONTINUE) return exact
            val workflow = workflow(history)
            return if (ToolLoopProgress.repeatingObservationWorkflow(workflow)) {
                ToolLoopProgress.Decision.REASSESS
            } else {
                ToolLoopProgress.Decision.CONTINUE
            }
        }

        private fun stableRead(
            descriptor: ToolDescriptor?,
            call: ToolDispatchCall,
            result: ToolLoopResult?,
        ): Boolean =
            descriptor?.operationClass == ToolOperationClass.READ_ONLY &&
                descriptor.idempotency == Idempotency.IDEMPOTENT &&
                descriptor.requiredCapabilities
                    .intersect(
                        setOf(Capability.ACCESSIBILITY_AUTOMATION, Capability.MOBILE_USE),
                    ).isEmpty() && call.state == "COMPLETED" && result?.verified == true

        private data class HistoryEntry(
            val call: ToolDispatchCall,
            val result: ToolLoopResult?,
            val descriptor: ToolDescriptor?,
        )

        private fun workflow(history: List<HistoryEntry>): List<ToolLoopProgress.WorkflowStep?> =
            history.map { (call, result, descriptor) ->
                if (call.state != "COMPLETED" || result?.verified != true ||
                    descriptor?.requiredCapabilities?.contains(Capability.MOBILE_USE) != true
                ) {
                    null
                } else {
                    ToolLoopProgress.WorkflowStep(
                        "${call.name}:${call.version}",
                        descriptor.operationClass == ToolOperationClass.READ_ONLY ||
                            call.name in setOf("mobile_capture_series", "mobile_screen"),
                    )
                }
            }
    }
}
