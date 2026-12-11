package com.hilex.app.documents

import com.hilex.core.model.AgentMode
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.Capability
import com.hilex.core.model.Clock
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolVersion
import com.hilex.core.policy.ApprovalProof
import com.hilex.core.policy.CapabilityCenter
import com.hilex.core.policy.CapabilityGrant
import com.hilex.core.policy.CapabilityResolver
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.PolicyEngine
import com.hilex.core.policy.WorkspaceScope
import com.hilex.core.workspace.FileScopePath
import com.hilex.extensions.documents.DocumentParser
import com.hilex.extensions.documents.DocumentResult
import com.hilex.extensions.documents.DocumentTools
import com.hilex.tools.framework.ApprovalAcquisition
import com.hilex.tools.framework.ApprovalBroker
import com.hilex.tools.framework.ApprovalRequest
import com.hilex.tools.framework.AuditSink
import com.hilex.tools.framework.DispatchAuditEvent
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolDispatchRequest
import com.hilex.tools.framework.ToolDispatcher
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolImagePublication
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Real registry/dispatcher/document executor; parsing is irrelevant to the blocked snapshot boundary. */
internal class SnapshotDispatchFixture(
    snapshots: RoomDocumentSnapshots,
    private val scope: String,
) {
    val entered = AtomicInteger()
    val exited = AtomicInteger()
    val audit = CopyOnWriteArrayList<DispatchAuditEvent>()
    private val clock =
        object : Clock {
            override fun now(): Instant = Instant.now()
        }
    private val registry = ToolRegistry()
    private val dispatcher: ToolDispatcher

    init {
        val binding =
            DocumentTools
                .bindings(
                    snapshots,
                    DocumentParser { _, _, _ ->
                        DocumentResult(
                            buildJsonObject {
                                put("status", "INSPECTED")
                                put("coverage", "metadata")
                                put("partial", false)
                                put("truncated", false)
                                putJsonArray("warnings") { }
                                put("pageCount", 1)
                            },
                        )
                    },
                    ToolImagePublication { _, _, _ -> error("Inspect must not publish an image") },
                ).single { it.descriptor.name.value == "documents_inspect" }
        registry.register(
            binding.descriptor,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    entered.incrementAndGet()
                    try {
                        return binding.executor.execute(call)
                    } finally {
                        exited.incrementAndGet()
                    }
                }
            },
        )
        dispatcher =
            ToolDispatcher(
                clock,
                registry,
                CapabilityCenter(
                    object : CapabilityResolver {
                        override fun resolve(capability: Capability): CapabilityGrant =
                            error("Document inspection has no platform capability grant")
                    },
                ),
                PolicyEngine(clock),
                object : ApprovalBroker {
                    override fun acquire(request: ApprovalRequest): ApprovalAcquisition =
                        error("Synthetic scoped read must not ask for new access")

                    override fun consume(proof: ApprovalProof) = error("No approval was acquired")
                },
                object : AuditSink {
                    override fun record(event: DispatchAuditEvent) {
                        audit += event
                    }
                },
            )
    }

    fun dispatch(
        id: String,
        session: String,
        cancel: CancelSignal,
        budgetMillis: Long = 20_000,
    ) = dispatcher.dispatch(
        ToolDispatchRequest(
            toolCallId = id,
            turnId = "turn-$id",
            sessionId = session,
            toolName = ToolName("documents_inspect"),
            toolVersion = ToolVersion(1),
            args = buildJsonObject { put("path", FileScopePath(scope, "report.pdf").toModelReference()) },
            mode = AgentMode.ACT,
            profile = SafetyProfile.STANDARD,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            dataOrigin = DataOrigin.WORKSPACE,
            scope = WorkspaceScope(scope),
            uiToken = "private-snapshot-fixture",
            cancel = cancel,
            remainingExecutionMillis = { budgetMillis },
        ),
    )
}
