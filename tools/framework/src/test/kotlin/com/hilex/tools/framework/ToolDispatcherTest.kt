package com.hilex.tools.framework

import com.hilex.core.model.AgentMode
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.Capability
import com.hilex.core.model.Clock
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderId
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.policy.ApprovalBinding
import com.hilex.core.policy.ApprovalProof
import com.hilex.core.policy.CapabilityCenter
import com.hilex.core.policy.CapabilityGrant
import com.hilex.core.policy.CapabilityResolver
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.DataSensitivity
import com.hilex.core.policy.EgressRequest
import com.hilex.core.policy.EgressTarget
import com.hilex.core.policy.GrantState
import com.hilex.core.policy.HighSensitivityRule
import com.hilex.core.policy.MintRejectionCode
import com.hilex.core.policy.PolicyEngine
import com.hilex.core.policy.UserScope
import com.hilex.core.policy.WorkspaceScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * HXA-035 acceptance (verification-matrix row `:tools:framework:test`): the dispatcher's
 * full pipeline — validate → capability → policy → approval → timeout/cancel → execute →
 * bound result → verify → audit — including the same-turn denial invariant (the exact
 * denied high-risk action is not re-requested in the same turn; material parameter/scope
 * changes may generate a new approval) and the first real tool (`time_now`).
 */
class ToolDispatcherTest {
    private lateinit var clock: FakeClock
    private lateinit var registry: ToolRegistry

    private lateinit var broker: ScriptedBroker
    private lateinit var sink: RecordingSink
    private lateinit var dispatcher: ToolDispatcher
    private val usableCaps = mutableSetOf<Capability>()

    @Before
    fun setUp() {
        clock = FakeClock(Instant.parse("2026-01-01T00:00:00Z"))
        registry = ToolRegistry()

        val center = CapabilityCenter(RecordingResolver(usableCaps, clock))
        broker = ScriptedBroker()
        sink = RecordingSink()
        dispatcher = ToolDispatcher(clock, registry, center, PolicyEngine(clock), broker, sink)
    }

    @Test fun preparationPrecedesTheCardAndIsReleasedOnDenialOrExecutorExit() {
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val preparing =
            ToolDispatcher(
                clock,
                registry,
                CapabilityCenter(RecordingResolver(usableCaps, clock)),
                PolicyEngine(clock),
                broker,
                sink,
                prepareSynchronousInput = { _, _ ->
                    events.add("stage")
                    AutoCloseable { events.add("release") }
                },
            )
        val d = descriptor()
        registerTool(
            d,
            CaptureExecutor {
                events.add("execute")
                ToolExecutorResult.Completed(emptyObject())
            },
        )
        broker.acquireHook = { events.add("approval") }
        broker.script(ApprovalAcquisition.Denied, ApprovalAcquisition.Approved(proofFor("call-2")))
        assertTrue(preparing.dispatch(request(d.name, d.version, emptyArgs())) is ToolDispatchOutcome.Denied)
        val next = request(d.name, d.version, emptyArgs(), turnId = "next", toolCallId = "call-2")
        assertTrue(preparing.dispatch(next) is ToolDispatchOutcome.Succeeded)
        assertEquals(listOf("stage", "approval", "release", "stage", "approval", "execute", "release"), events)
    }

    @Test fun settledDispatchCannotReleaseInputHeldByAnExecutorOrStartALateWorker() {
        var releases = 0
        val input = AttemptInput(AutoCloseable { ++releases })
        val executor =
            input.guard(
                CaptureExecutor {
                    // Simulate a timeout settling the dispatch before the executor has exited.
                    input.close()
                    assertEquals(0, releases)
                    ToolExecutorResult.Completed(emptyObject())
                },
            )
        val call =
            ExecutableToolCall(
                "call",
                "fake",
                "1",
                emptyArgs(),
                ExecutionTargetType.LOCAL_ANDROID,
                clock.instant,
                NoCancellation,
            )
        assertTrue(executor.execute(call) is ToolExecutorResult.Completed)
        assertEquals(1, releases)
        assertSame(ToolExecutorResult.Cancelled, executor.execute(call))
        assertEquals(1, releases)
    }

    @Test fun receivedFailureKeepsBoundedOutputAndDoesNotClaimUnknownOrReplay() {
        val d = descriptor(operationClass = ToolOperationClass.READ_ONLY, maxOutputBytes = 20L)
        val payload = json("""{"data":"01234567890123456789"}""")
        val executor = CaptureExecutor { ToolExecutorResult.FailedWithOutput(payload) }
        registry.register(d, executor)
        val failed = dispatcher.dispatch(request(d.name, d.version, emptyArgs())) as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.TOOL_FAILED, failed.code)
        assertFalse(failed.requiresReview)
        assertFalse(failed.sideEffectFree)
        val output = requireNotNull(failed.result)
        assertTrue(output.truncated)
        assertNull(output.modelContent)
        assertTrue(output.visualArtifacts.isEmpty())
        assertTrue(output.payload.toByteArray().size <= 20)
        assertEquals(sha256Hex(CanonicalArgs.canonicalize(payload)), output.outputHash.hex)
        assertEquals(output.outputHash.hex, sink.events.single().outputHash)
        assertEquals(1, executor.calls.size)
    }

    @Test fun oversizedSemanticContentCannotBypassRawOutputValidationOrByteCap() {
        val descriptor = descriptor(operationClass = ToolOperationClass.READ_ONLY, maxOutputBytes = 10L)
        registry.register(
            descriptor,
            CaptureExecutor {
                ToolExecutorResult.Completed(emptyArgs(), modelContent = JsonPrimitive("多".repeat(4)))
            },
        )
        val outcome = dispatcher.dispatch(request(descriptor.name, descriptor.version, emptyArgs()))
        assertEquals(DispatchOutcomeCode.INVALID_OUTPUT, (outcome as ToolDispatchOutcome.ExecutionFailed).code)
        assertNull(outcome.result)
    }

    @Test fun invalidAlternateModelTreesSettleAsInvalidOutputInsteadOfEscaping() {
        var deep: kotlinx.serialization.json.JsonElement = JsonPrimitive("leaf")
        repeat(ToolJsonBudget.MAX_DEPTH + 1) { deep = kotlinx.serialization.json.JsonArray(listOf(deep)) }
        val wide = kotlinx.serialization.json.JsonArray(List(ToolJsonBudget.MAX_NODES) { JsonPrimitive(0) })
        listOf(deep, wide).forEachIndexed { index, value ->
            val d = descriptor(name = "invalid_model_$index", operationClass = ToolOperationClass.READ_ONLY)
            registry.register(
                d,
                CaptureExecutor { ToolExecutorResult.FailedWithOutput(emptyArgs(), modelContent = value) },
            )
            val failed =
                dispatcher.dispatch(
                    request(d.name, d.version, emptyArgs()),
                ) as ToolDispatchOutcome.ExecutionFailed
            assertEquals(DispatchOutcomeCode.INVALID_OUTPUT, failed.code)
            assertNull(failed.result)
        }
    }

    @Test fun businessFailureCarriesTypedSemanticContentSeparateFromValidatedOutput() {
        val descriptor = descriptor(operationClass = ToolOperationClass.READ_ONLY)
        val semantic = json("""{"reason":"retry with a valid id"}""")
        registry.register(
            descriptor,
            CaptureExecutor {
                ToolExecutorResult.FailedWithOutput(emptyArgs(), modelContent = semantic)
            },
        )
        val outcome = dispatcher.dispatch(request(descriptor.name, descriptor.version, emptyArgs()))
        val received = (outcome as ToolDispatchOutcome.ExecutionFailed).result!!
        assertEquals(semantic, received.modelContent)
        assertEquals("{}", received.payload)
    }

    private fun safeClickDetail() =
        buildJsonObject {
            put("privilegedClickReason", "NODE_FINGERPRINT:bounds")
            put("clickMatchReason", "BOUNDED_WAIT_EXPIRED")
            put("pollCount", 3)
            put("finalCaptureTruncated", false)
        }

    @Test fun permissionAndExecutorResultsAreSeparateEvenWhenTheLogWriterFails() {
        val events = java.util.concurrent.CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val scopes = java.util.concurrent.CopyOnWriteArrayList<com.hilex.core.model.RunLogScope>()
        val observing =
            ToolDispatcher(
                clock,
                registry,
                CapabilityCenter(RecordingResolver(usableCaps, clock)),
                PolicyEngine(clock),
                broker,
                sink,
                observations =
                    com.hilex.core.model.RunObservationSink { scope, name, fields, _ ->
                        scopes += scope
                        events += name to fields
                        error("diagnostic queue unavailable")
                    },
            )
        val d = descriptor()
        val safeDetail = safeClickDetail()
        val detail = JsonObject(safeDetail + ("url" to JsonPrimitive("private failure detail")))
        val executor =
            CaptureExecutor {
                ToolExecutorResult.Failed(
                    "private failure detail",
                    sideEffectFree = true,
                    auditDetail = detail,
                )
            }
        registerTool(d, executor)
        val original = request(d.name, d.version, emptyArgs()).copy(modelCallId = "local-model")
        broker.acquireHook = { approval ->
            approval.onWaiting()
            approval.onUserDecision(com.hilex.core.model.ApprovalDecision.APPROVED)
        }
        broker.script(ApprovalAcquisition.Approved(proofFor(original.toolCallId)))
        val outcome = observing.dispatch(original)
        assertEquals(DispatchOutcomeCode.TOOL_FAILED, (outcome as ToolDispatchOutcome.ExecutionFailed).code)
        assertEquals(
            listOf(
                "tool.dispatch_started",
                "tool.policy_decided",
                "tool.authorization_waiting",
                "tool.authorization_decided",
                "tool.execution_started",
                "tool.execution_finished",
            ),
            events.map { it.first },
        )
        assertEquals("\"ALLOW\"", events[3].second["decision"].toString())
        assertEquals("\"TOOL_FAILED\"", events.last().second["resultCode"].toString())
        assertTrue(scopes.all { it.toolCallId == original.toolCallId && it.modelCallId == "local-model" })
        assertEquals(safeDetail, events.last().second["executionDetail"])
        assertFalse(events.toString().contains("private failure detail"))
        assertEquals(1, executor.calls.size)
    }

    @Test fun javascriptReceiptRetainsOnlyBoundedHostDiagnostics() {
        val limits =
            buildJsonObject {
                put("timeoutMs", 100)
                put("memoryBytes", 65536)
                put("maxOutputBytes", 1024)
            }
        val safe =
            buildJsonObject {
                put("sourceSha256", "a".repeat(64))
                put("inputSha256", "b".repeat(64))
                put("outputSha256", "c".repeat(64))
                put("access", "native")
                put("status", "JS_ERROR")
                put("isolated", false)
                put("limits", limits)
                put("admittedChildCount", 3)
                put("unresolvedChildCount", 1)
            }
        val incoming =
            JsonObject(
                safe + mapOf("code" to JsonPrimitive("private source"), "input" to JsonPrimitive("private input")),
            )
        assertEquals(safe, ExecutionDetailLog.project(incoming))
    }

    @Test fun executionDetailRejectsUnknownCodesWrongTypesAndNestedContent() {
        val detail =
            buildJsonObject {
                put("privilegedClickReason", "NODE_FINGERPRINT:private")
                put("clickMatchReason", "private")
                put("pollCount", "123")
                put("finalCaptureTruncated", "true")
                put("sourceSha256", "private")
                put("observations", buildJsonObject { put("body", "private") })
                put(
                    "limits",
                    buildJsonObject {
                        put("timeoutMs", 20)
                        put("maxInputBytes", -5)
                        put("code", "private")
                    },
                )
            }
        assertEquals(
            buildJsonObject {
                put("limits", buildJsonObject { put("timeoutMs", 20) })
            },
            ExecutionDetailLog.project(detail),
        )
    }

    @Test fun userDenialAndCancelledQueuedCallNeverLogExecutorEntryOrInventADecision() {
        val events = mutableListOf<Pair<String, JsonObject>>()
        val observing =
            ToolDispatcher(
                clock,
                registry,
                CapabilityCenter(RecordingResolver(usableCaps, clock)),
                PolicyEngine(clock),
                broker,
                sink,
                observations =
                    com.hilex.core.model
                        .RunObservationSink { _, name, fields, _ -> events += name to fields },
            )
        val d = descriptor()
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(d, executor)
        val original = request(d.name, d.version, emptyArgs())
        broker.acquireHook = { approval ->
            approval.onWaiting()
            approval.onUserDecision(com.hilex.core.model.ApprovalDecision.DENIED)
        }
        broker.script(ApprovalAcquisition.Denied)
        assertEquals(
            DispatchOutcomeCode.APPROVAL_DENIED,
            (observing.dispatch(original) as ToolDispatchOutcome.Denied).code,
        )
        assertEquals(
            "\"DENY\"",
            events.single { it.first == "tool.authorization_decided" }.second["decision"].toString(),
        )
        assertFalse(events.any { it.first.startsWith("tool.execution_") })
        events.clear()
        val cancelled =
            original.copy(
                toolCallId = "another-local-call",
                cancel =
                    object : CancelSignal {
                        override fun isCancelled() = true
                    },
            )
        assertEquals(ToolDispatchOutcome.Cancelled, observing.dispatch(cancelled))
        assertEquals(listOf("tool.dispatch_started", "tool.dispatch_finished"), events.map { it.first })
        assertTrue(executor.calls.isEmpty())
    }

    @Test fun receivedFailureStillValidatesOutputSchema() {
        val d =
            descriptor(
                operationClass = ToolOperationClass.READ_ONLY,
                outputSchema = json("""{"type":"object","required":["ok"]}"""),
            )
        registry.register(d, CaptureExecutor { ToolExecutorResult.FailedWithOutput(emptyObject()) })
        val failed = dispatcher.dispatch(request(d.name, d.version, emptyArgs())) as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.INVALID_OUTPUT, failed.code)
        assertNull(failed.result)
    }

    @Test fun executorReceivesTheOriginalConversationAndApprovedScopeIdentity() {
        val d = descriptor(operationClass = ToolOperationClass.READ_ONLY)
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registry.register(d, executor)
        val original = request(d.name, d.version, emptyArgs(), scope = WorkspaceScope("original"))
        val result = dispatcher.dispatch(original)
        assertTrue(result is ToolDispatchOutcome.Succeeded)
        val call = executor.calls.single()
        assertEquals(original.sessionId, call.sessionId)
        assertEquals(original.turnId, call.turnId)
        assertEquals(original.scope!!.toScopeRef(), call.authorizationScopeRef)
    }

    @Test fun strictFileVersionReachesApprovalAndExecutionOutsidePublicArguments() {
        val d = descriptor()
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(d, executor)
        val original = request(d.name, d.version, emptyArgs())
        val version = Sha256("a".repeat(64))
        broker.script(ApprovalAcquisition.Approved(proofFor(original.toolCallId)))
        val result = dispatcher.dispatch(original.copy(observedFileVersion = version))
        assertTrue(result is ToolDispatchOutcome.Succeeded)
        val binding = broker.acquireCalls.single().binding
        assertEquals(version, binding.observedFileVersion)
        assertEquals(sha256Hex("{}"), binding.argsHash)
        val call = executor.calls.single()
        assertEquals(version, call.observedFileVersion)
        assertEquals(emptyArgs(), call.args)
    }

    @Test fun replacementWhileApprovalWaitsCannotExecuteEitherImplementation() {
        val d = descriptor()
        var ran = 0
        registry.register(
            d,
            CaptureExecutor {
                ran++
                ToolExecutorResult.Completed(emptyObject())
            },
            "old",
        )
        val exposed = registry.resolveBinding(d.name, d.version).ref
        broker.acquireHook = { approval ->
            registry.replaceOwner(
                exposed.owner,
                listOf(
                    ToolBinding(
                        d,
                        CaptureExecutor {
                            ran++
                            ToolExecutorResult.Completed(emptyObject())
                        },
                        "new",
                    ),
                ),
            )
            broker.script(ApprovalAcquisition.Approved(ApprovalProof(approval.binding.hash, approval.binding.hash)))
        }
        val result = dispatcher.dispatch(request(d.name, d.version, emptyArgs()).copy(bindingRef = exposed))
        assertEquals(DispatchOutcomeCode.UNKNOWN_TOOL, (result as ToolDispatchOutcome.Denied).code)
        assertEquals(0, ran)
        assertTrue(broker.consumeCalls.isEmpty())
    }

    @Test fun unrelatedBindingPublicationDuringApprovalDoesNotInvalidateTheRequest() {
        val d = descriptor()
        var ran = 0
        registry.register(
            d,
            CaptureExecutor {
                ran++
                ToolExecutorResult.Completed(emptyObject())
            },
        )
        val exposed = registry.resolveBinding(d.name, d.version).ref
        broker.acquireHook = { approval ->
            registry.register(
                descriptor(name = "unrelated"),
                CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
            )
            broker.script(ApprovalAcquisition.Approved(ApprovalProof(approval.binding.hash, approval.binding.hash)))
        }
        val result = dispatcher.dispatch(request(d.name, d.version, emptyArgs()).copy(bindingRef = exposed))
        assertTrue(result is ToolDispatchOutcome.Succeeded)
        assertEquals(1, ran)
        assertEquals(1, broker.consumeCalls.size)
    }

    @Test fun durableProofConsumptionDoesNotHoldTheRegistryLock() {
        val d = descriptor()
        var ran = 0
        registry.register(
            d,
            CaptureExecutor {
                ran++
                ToolExecutorResult.Completed(emptyObject())
            },
        )
        val old = registry.resolveBinding(d.name, d.version)
        broker.script(ApprovalAcquisition.Approved(ApprovalProof("approved", "a".repeat(64))))
        broker.consumeHook = {
            val pool =
                java.util.concurrent.Executors
                    .newSingleThreadExecutor()
            try {
                pool
                    .submit {
                        registry.replaceOwner(old.ref.owner, emptyList())
                        registry.snapshot()
                    }.get(2, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                pool.shutdownNow()
            }
        }
        assertTrue(dispatcher.dispatch(request(d.name, d.version, emptyArgs())) is ToolDispatchOutcome.Succeeded)
        assertEquals(1, ran)
        assertEquals(1, broker.consumeCalls.size)
        assertNull(registry.resolveBinding(old.ref))
    }

    // ------------------------------------------------------------------ validate stage

    @Test
    fun unknownToolIsRejectedStablyWithoutPolicyOrApproval() {
        val outcome = dispatcher.dispatch(request(tool("ghost"), version(1), emptyArgs()))
        val denied = outcome as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.UNKNOWN_TOOL, denied.code)
        assertTrue(denied.detail.contains("ghost"))
        assertEquals(0, broker.acquireCalls.size)
        assertEquals(1, sink.events.size)
        assertEquals(DispatchOutcomeCode.UNKNOWN_TOOL, sink.events[0].code)
        assertEquals(DecisionSource.FRAMEWORK, sink.events[0].decisionSource)
        assertEquals(null, sink.events[0].policyDecidedAt)
    }

    @Test
    fun registeredNameWithUnknownVersionIsRejectedStably() {
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val outcome = dispatcher.dispatch(request(tool("fake"), version(2), emptyArgs()))
        val denied = outcome as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.UNKNOWN_TOOL, denied.code)
        assertEquals(1, sink.events.size)
    }

    @Test
    fun rejectedBindingBatchNeverExposesAPartialContract() {
        val d = descriptor()
        val binding = ToolBinding(d, CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        assertThrows(IllegalArgumentException::class.java) { registry.registerBatch(listOf(binding, binding)) }
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val denied = outcome as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.UNKNOWN_TOOL, denied.code)
        assertEquals(DecisionSource.FRAMEWORK, sink.events.single().decisionSource)
    }

    @Test
    fun invalidArgumentsReportEveryViolationAndStopBeforeCapability() {
        val d =
            descriptor(
                inputSchema =
                    json(
                        """{"type":"object","properties":{"n":{"type":"integer","minimum":0}},""" +
                            """ "required":["n"],"additionalProperties":false}""",
                    ),
            )
        registerTool(d, CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val args = json("""{"n":-1,"extra":"x"}""")
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), args))
        val denied = outcome as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.INVALID_ARGUMENTS, denied.code)
        assertTrue("all violations must be reported: ${denied.detail}", denied.detail.contains("$[\"n\"]"))
        assertTrue(
            "all violations must be reported: ${denied.detail}",
            denied.detail.contains("additional property 'extra'"),
        )
        assertEquals(0, broker.acquireCalls.size)
        assertEquals(DispatchOutcomeCode.INVALID_ARGUMENTS, sink.events.single().code)
    }

    @Test
    fun exactIntegerExecutionKeepsOriginalArgumentsAndApprovalHash() {
        val d =
            descriptor(
                inputSchema =
                    json(
                        """{"type":"object","properties":{"n":{"type":"integer","minimum":0,""" +
                            """"maximum":9223372036854775807}},"required":["n"]}""",
                    ),
            )
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(d, executor)
        val forms = listOf("1.0", "1e2", "9007199254740993", "9223372036854775807")
        forms.forEachIndexed { index, number ->
            val args = json("""{"n":$number}""")
            broker.script(ApprovalAcquisition.Approved(proofFor("exact-$index")))
            val outcome = dispatcher.dispatch(request(d.name, d.version, args, toolCallId = "exact-$index"))
            assertTrue("$number: $outcome", outcome is ToolDispatchOutcome.Succeeded)
            val call = executor.calls.last()
            assertSame(args, call.args)
            assertEquals(number, call.args.getValue("n").toString())
            assertEquals(
                listOf(1L, 100L, 9007199254740993L, Long.MAX_VALUE)[index],
                ToolJsonNumbers.longOrNull(call.args["n"]),
            )
            assertEquals(
                sha256Hex("""{"n":$number}"""),
                broker.acquireCalls
                    .last()
                    .binding.argsHash,
            )
        }
        assertEquals(forms.size, broker.consumeCalls.size)
    }

    @Test
    fun roundedFractionsOverflowAndNumericStringsStopBeforeApprovalAndExecution() {
        val d =
            descriptor(
                inputSchema =
                    json(
                        """{"type":"object","properties":{"n":{"type":"integer","minimum":0,""" +
                            """"maximum":9223372036854775807}},"required":["n"]}""",
                    ),
            )
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(d, executor)
        val invalid = listOf("1.0000000000000000001", "9223372036854775808", "1e-400", "1e999999999", "\"1\"", "null")
        for (number in invalid) {
            val outcome = dispatcher.dispatch(request(d.name, d.version, json("""{"n":$number}""")))
            assertEquals(number, DispatchOutcomeCode.INVALID_ARGUMENTS, (outcome as ToolDispatchOutcome.Denied).code)
        }
        assertTrue(executor.calls.isEmpty())
        assertTrue(broker.acquireCalls.isEmpty())
        assertTrue(broker.consumeCalls.isEmpty())
        assertTrue(sink.events.all { it.code == DispatchOutcomeCode.INVALID_ARGUMENTS })
    }

    @Test
    fun numericEnumsAreExactThroughoutDispatch() {
        val d =
            descriptor(
                operationClass = ToolOperationClass.READ_ONLY,
                inputSchema =
                    json(
                        """{"type":"object","properties":{"n":{"enum":[1,9007199254740993]}},"required":["n"]}""",
                    ),
            )
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(d, executor)
        for (number in listOf("1.0", "1e0", "9007199254740993.0")) {
            val outcome = dispatcher.dispatch(request(d.name, d.version, json("""{"n":$number}""")))
            assertTrue("$number: $outcome", outcome is ToolDispatchOutcome.Succeeded)
        }
        for (number in listOf("1.0000000000000001", "9007199254740992", "\"1\"")) {
            val outcome = dispatcher.dispatch(request(d.name, d.version, json("""{"n":$number}""")))
            assertEquals(number, DispatchOutcomeCode.INVALID_ARGUMENTS, (outcome as ToolDispatchOutcome.Denied).code)
        }
        assertEquals(3, executor.calls.size)
    }

    @Test
    fun untypedDeepArgumentsAreDeniedBeforeApprovalOrCanonicalHashing() {
        val d = descriptor()
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(d, executor)
        var args = emptyArgs()
        repeat(1000) { args = JsonObject(mapOf("nested" to args)) }
        val outcome = dispatcher.dispatch(request(d.name, d.version, args))
        assertEquals(DispatchOutcomeCode.INVALID_ARGUMENTS, (outcome as ToolDispatchOutcome.Denied).code)
        assertTrue(outcome.detail.contains("nesting depth"))
        assertTrue(executor.calls.isEmpty())
        assertTrue(broker.acquireCalls.isEmpty())
    }

    // ------------------------------------------------- capability + policy stages

    @Test
    fun l0ReadOnlyRunsWithoutApproval() {
        registerTool(
            descriptor(operationClass = ToolOperationClass.READ_ONLY),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        assertTrue(outcome is ToolDispatchOutcome.Succeeded)
        assertEquals(0, broker.acquireCalls.size)
        assertEquals(0, broker.consumeCalls.size)
        val event = sink.events.single()
        assertEquals(DispatchOutcomeCode.SUCCESS, event.code)
        assertEquals(DecisionSource.POLICY, event.decisionSource)
        assertEquals(null, event.bindingHash)
        assertNotNull(event.outputHash)
    }

    @Test
    fun missingCapabilityIsAPolicyDenial() {
        val d = descriptor(requiredCapabilities = setOf(Capability.NOTIFICATION_READ))
        registerTool(d, CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val denied = outcome as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.POLICY_DENIED, denied.code)
        assertEquals(DecisionSource.POLICY, sink.events.single().decisionSource)
        assertEquals(0, broker.acquireCalls.size)
    }

    @Test
    fun userSelectedRouteAddsItsCapabilityToTheRegisteredContract() {
        val d = descriptor(operationClass = ToolOperationClass.READ_ONLY)
        registerTool(d, CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val native = request(tool("fake"), version(1), emptyArgs())
        val routed = native.copy(toolCallId = "background", routeCapabilities = setOf(Capability.MOBILE_USE))
        val denied = dispatcher.dispatch(routed) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.POLICY_DENIED, denied.code)
        assertTrue(dispatcher.dispatch(native) is ToolDispatchOutcome.Succeeded)
        usableCaps += Capability.MOBILE_USE
        assertTrue(dispatcher.dispatch(routed.copy(toolCallId = "fresh")) is ToolDispatchOutcome.Succeeded)
    }

    @Test
    fun losingTheRouteCapabilityDuringApprovalPreventsExecutorEntry() {
        usableCaps += Capability.MOBILE_USE
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        broker.acquireHook = { usableCaps.remove(Capability.MOBILE_USE) }
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(descriptor(), executor)
        val routed =
            request(
                tool("fake"),
                version(1),
                emptyArgs(),
            ).copy(routeCapabilities = setOf(Capability.MOBILE_USE))
        val outcome = dispatcher.dispatch(routed) as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.POLICY_DENIED, outcome.code)
        assertTrue(executor.calls.isEmpty())
    }

    @Test
    fun grantedCapabilityDoesNotBlockPolicy() {
        usableCaps += Capability.NOTIFICATION_READ
        registerTool(
            descriptor(
                operationClass = ToolOperationClass.READ_ONLY,
                requiredCapabilities = setOf(Capability.NOTIFICATION_READ),
            ),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        assertTrue(outcome is ToolDispatchOutcome.Succeeded)
    }

    @Test
    fun planModeDeniesAMutatingCallByOperationClass() {
        registerTool(
            descriptor(operationClass = ToolOperationClass.LOCAL_MUTATION),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), mode = AgentMode.PLAN))
        val denied = outcome as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.POLICY_DENIED, denied.code)
    }

    @Test
    fun chatAndPlanModeCeilingsAreRecheckedInsideTheDispatcher() {
        registerTool(
            descriptor(operationClass = ToolOperationClass.LOCAL_MUTATION),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        val chatDisabled = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), mode = AgentMode.CHAT))
        assertEquals(DispatchOutcomeCode.POLICY_DENIED, (chatDisabled as ToolDispatchOutcome.Denied).code)
        val chatTooRisky =
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs(), mode = AgentMode.CHAT, chatToolsEnabled = true),
            )
        assertEquals(DispatchOutcomeCode.POLICY_DENIED, (chatTooRisky as ToolDispatchOutcome.Denied).code)
        val planTooRisky = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), mode = AgentMode.PLAN))
        assertEquals(DispatchOutcomeCode.POLICY_DENIED, (planTooRisky as ToolDispatchOutcome.Denied).code)
        assertEquals(0, broker.acquireCalls.size)
    }

    @Test
    fun goalUsesTheSameDispatcherPolicyAndApprovalPipelineAsAct() {
        val proof = proofFor("call-1")
        broker.script(ApprovalAcquisition.Approved(proof))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        assertTrue(
            dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), mode = AgentMode.GOAL))
                is ToolDispatchOutcome.Succeeded,
        )
        assertEquals(1, broker.acquireCalls.size)
        assertEquals(1, broker.consumeCalls.size)
        assertEquals(DecisionSource.USER, sink.events.single().decisionSource)
    }

    // ---------------------------------------------------------------- approval stage

    @Test
    fun l2CallRequiresApprovalAndTheProofIsConsumedExactlyOnceAtExecutionStart() {
        val proof = proofFor("call-1")
        broker.script(ApprovalAcquisition.Approved(proof))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        assertTrue(outcome is ToolDispatchOutcome.Succeeded)
        assertEquals(1, broker.acquireCalls.size)
        assertEquals(1, broker.consumeCalls.size)
        assertEquals(proof, broker.consumeCalls.single())
        assertEquals(
            "audit must record the exact binding that was presented to the broker",
            broker.acquireCalls
                .single()
                .binding.hash,
            sink.events.single().bindingHash,
        )
        assertEquals(DecisionSource.USER, sink.events.single().decisionSource)
    }

    @Test
    fun aLiveAdvancedEgressRuleReachesTheBrokerSoTheCardShowsABoundedRule() {
        // HXA-036 (高敏出网规则单独标为有界 Policy 规则): ADVANCED + a live exactly-bound
        // rule that releases the SENSITIVE egress. The tool's own L2 risk still gates the
        // call, so the broker is called — and must receive the covering rule for display.
        val scope = WorkspaceScope("ws-9")
        val endpoint = NormalizedEndpoint.parse("https://api.example.com/v1")
        val target = EgressTarget.Provider(ProviderId("provider-1"))
        val created = clock.instant.minusSeconds(3_600L)
        val rule =
            HighSensitivityRule(
                target,
                endpoint,
                DataSensitivity.SENSITIVE,
                scope,
                created,
                created.plusSeconds(86_400L),
            )
        val center = CapabilityCenter(RecordingResolver(usableCaps, clock))
        dispatcher =
            ToolDispatcher(
                clock,
                registry,
                center,
                PolicyEngine(clock),
                broker,
                sink,
                ruleProvider = { setOf(rule) },
            )
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val request =
            request(tool("fake"), version(1), emptyArgs(), profile = SafetyProfile.ADVANCED, scope = scope).copy(
                egress = EgressRequest(target, endpoint, DataSensitivity.SENSITIVE),
            )
        val outcome = dispatcher.dispatch(request)
        assertTrue(outcome is ToolDispatchOutcome.Succeeded)
        assertSame(
            "the covering bounded rule must reach the approval card",
            rule,
            broker.acquireCalls.single().boundedEgressRule,
        )
    }

    @Test
    fun userDenialBlocksTheSameActionInTheSameTurnWithoutReasking() {
        broker.script(ApprovalAcquisition.Denied)
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(descriptor(), executor)
        val first = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), toolCallId = "call-1"))
        val firstDenied = first as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.APPROVAL_DENIED, firstDenied.code)

        // The model re-issues the EXACT action (same tool/version/scope/session/target/args)
        // as a NEW call instance: it must NOT be asked again.
        val second = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), toolCallId = "call-2"))
        val secondDenied = second as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.SAME_TURN_DENIED, secondDenied.code)
        assertEquals("the user must not be asked twice for the same action", 1, broker.acquireCalls.size)
        assertEquals(0, broker.consumeCalls.size)
        assertEquals("nothing may execute a denied action", 0, executor.invocations)
        assertEquals(2, sink.events.size)
        assertEquals(DecisionSource.USER, sink.events[1].decisionSource)
        assertEquals(DispatchOutcomeCode.SAME_TURN_DENIED, sink.events[1].code)
    }

    @Test
    fun materiallyDifferentArgsAllowANewApprovalInTheSameTurn() {
        broker.script(ApprovalAcquisition.Denied, ApprovalAcquisition.Approved(proofFor("call-2")))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val first =
            dispatcher.dispatch(
                request(tool("fake"), version(1), json("""{"target":"a"}"""), toolCallId = "call-1"),
            )
        assertTrue(first is ToolDispatchOutcome.Denied)
        val second =
            dispatcher.dispatch(
                request(tool("fake"), version(1), json("""{"target":"b"}"""), toolCallId = "call-2"),
            )
        assertTrue("a material argument change may generate a new approval", second is ToolDispatchOutcome.Succeeded)
        assertEquals(2, broker.acquireCalls.size)
    }

    @Test
    fun materiallyDifferentScopeAllowsANewApprovalInTheSameTurn() {
        broker.script(ApprovalAcquisition.Denied, ApprovalAcquisition.Approved(proofFor("call-2")))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val deniedScope = WorkspaceScope("ws-1")
        val first =
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs(), scope = deniedScope, toolCallId = "call-1"),
            )
        assertTrue(first is ToolDispatchOutcome.Denied)
        val second =
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs(), scope = WorkspaceScope("ws-2"), toolCallId = "call-2"),
            )
        assertTrue(second is ToolDispatchOutcome.Succeeded)
        assertEquals(2, broker.acquireCalls.size)
    }

    @Test
    fun aDifferentTurnMayAskAgainForTheSameAction() {
        broker.script(ApprovalAcquisition.Denied, ApprovalAcquisition.Approved(proofFor("call-2")))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val first =
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs(), turnId = "turn-1", toolCallId = "call-1"),
            )
        assertTrue(first is ToolDispatchOutcome.Denied)
        val second =
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs(), turnId = "turn-2", toolCallId = "call-2"),
            )
        assertTrue(second is ToolDispatchOutcome.Succeeded)
        assertEquals(2, broker.acquireCalls.size)
    }

    @Test
    fun endTurnClearsTheDenialSet() {
        broker.script(ApprovalAcquisition.Denied, ApprovalAcquisition.Approved(proofFor("call-2")))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        val first = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), toolCallId = "call-1"))
        assertTrue(first is ToolDispatchOutcome.Denied)
        dispatcher.endTurn("turn-1")
        val second = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), toolCallId = "call-2"))
        assertTrue("after endTurn the same action may be asked again", second is ToolDispatchOutcome.Succeeded)
        assertEquals(2, broker.acquireCalls.size)
    }

    @Test
    fun nonConsumableApprovalsAreStableDenialsAndNeverExecute() {
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        broker.script(
            ApprovalAcquisition.Rejected(MintRejectionCode.PENDING),
            ApprovalAcquisition.Rejected(MintRejectionCode.EXPIRED),
            ApprovalAcquisition.Rejected(MintRejectionCode.CONSUMED),
            ApprovalAcquisition.Rejected(MintRejectionCode.NOT_FOUND),
        )
        val expected =
            listOf(
                DispatchOutcomeCode.APPROVAL_PENDING,
                DispatchOutcomeCode.APPROVAL_EXPIRED,
                DispatchOutcomeCode.APPROVAL_CONSUMED,
                DispatchOutcomeCode.APPROVAL_NOT_FOUND,
            )
        // Each rejection is a DIFFERENT action identity (distinct argument bytes): the
        // per-action fingerprint recording must not bleed across actions — every scripted
        // rejection in the list is still reached.
        expected.forEachIndexed { index, code ->
            val outcome =
                dispatcher.dispatch(
                    request(tool("fake"), version(1), json("""{"k":"a$index"}"""), toolCallId = "call-$index"),
                )
            val denied = outcome as ToolDispatchOutcome.Denied
            assertEquals(code, denied.code)
        }
        assertEquals(0, broker.consumeCalls.size)
        assertEquals(4, sink.events.size)
        assertEquals(
            expected.map { it to DecisionSource.FRAMEWORK },
            sink.events.map { it.code to it.decisionSource },
        )
    }

    // ---------------------------------------------------------- timeout/cancel/execute

    @Test
    fun timeoutIsAStableErrorAndTheProofIsSpentBecauseExecutionStarted() {
        val proof = proofFor("call-1")
        broker.script(ApprovalAcquisition.Approved(proof))
        val executor = CaptureExecutor { ToolExecutorResult.TimedOut }
        registerTool(descriptor(), executor)
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val failed = outcome as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.TIMEOUT, failed.code)
        assertEquals(1, executor.calls.size)
        assertEquals(clock.instant.plusSeconds(30), executor.calls.single().deadline)
        assertEquals("the proof is spent the moment execution starts", 1, broker.consumeCalls.size)
        assertEquals(DispatchOutcomeCode.TIMEOUT, sink.events.single().code)
    }

    @Test
    fun executorConfirmedSideEffectFreeTimeoutDoesNotRequireReview() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        registerTool(
            descriptor(),
            CaptureExecutor {
                ToolExecutorResult.TimedOutWithEffectTruth(
                    "isolated timeout",
                    sideEffectFree = true,
                    requiresReview = false,
                )
            },
        )
        val failed =
            dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs())) as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.TIMEOUT, failed.code)
        assertTrue(failed.sideEffectFree)
        assertFalse(failed.requiresReview)
        assertEquals("isolated timeout", failed.detail)
    }

    @Test
    fun runtimeBudgetIsSampledAfterApprovalAndPersistenceBeforeReachingTheExecutor() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        val executor = CaptureExecutor { ToolExecutorResult.TimedOut }
        registerTool(descriptor(), executor)
        var remaining = 20_000L
        val call =
            request(tool("fake"), version(1), emptyArgs()).copy(
                onExecutionStarting = { remaining = 250L },
                remainingExecutionMillis = { remaining },
            )
        dispatcher.dispatch(call)
        assertEquals(clock.instant.plusMillis(250), executor.calls.single().deadline)
        assertEquals(1, broker.consumeCalls.size)
    }

    @Test
    fun runtimeBudgetCannotWidenTheDescriptorDeadline() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        val executor = CaptureExecutor { ToolExecutorResult.TimedOut }
        registerTool(descriptor(), executor)
        dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()).copy(remainingExecutionMillis = { 60_000L }))
        assertEquals(clock.instant.plusSeconds(30), executor.calls.single().deadline)
    }

    @Test
    fun exhaustedRuntimeBudgetDoesNotEnterTheExecutor() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(descriptor(), executor)
        val outcome =
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs()).copy(remainingExecutionMillis = { -1L }),
            ) as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.TIMEOUT, outcome.code)
        assertTrue(executor.calls.isEmpty())
        assertTrue(outcome.sideEffectFree)
        assertFalse(outcome.requiresReview)
    }

    @Test
    fun cancellationDuringBlockedExecutionSettlesBeforeTheDescriptorDeadline() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        val entered = java.util.concurrent.CountDownLatch(1)
        val interrupted = java.util.concurrent.CountDownLatch(1)
        val executor =
            CaptureExecutor {
                entered.countDown()
                try {
                    Thread.sleep(30_000)
                    ToolExecutorResult.Completed(emptyObject())
                } finally {
                    interrupted.countDown()
                }
            }
        registerTool(descriptor(), executor)
        val cancel =
            object : CancelSignal {
                override fun isCancelled(): Boolean = entered.count == 0L
            }
        val started = System.nanoTime()
        val outcome =
            dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), cancel = cancel))
                as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.CANCELLED_AFTER_START, outcome.code)
        assertTrue(outcome.requiresReview)
        assertFalse(outcome.sideEffectFree)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
        assertWatchdogAudit("WATCHDOG_CANCEL_SIGNAL")
        assertTrue(interrupted.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(1, executor.calls.size)
    }

    @Test
    fun anExecutorThatIgnoresItsDeadlineIsSettledAsTimeoutByTheDispatcher() {
        // The executor contract says the implementation honors call.deadline — but a blocking
        // I/O call cannot be interrupted from inside, so the DISPATCHER enforces the deadline
        // itself: the dispatch settles as the stable TIMEOUT at the deadline, without waiting
        // for (or hanging on) the stuck executor.
        val proof = proofFor("call-1")
        broker.script(ApprovalAcquisition.Approved(proof))
        val executor =
            CaptureExecutor {
                Thread.sleep(30_000)
                ToolExecutorResult.Completed(emptyObject())
            }
        registerTool(descriptor(timeout = 400.milliseconds), executor)
        val startedAtMillis = System.currentTimeMillis()
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val elapsedMillis = System.currentTimeMillis() - startedAtMillis
        val failed = outcome as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.TIMEOUT, failed.code)
        assertTrue(failed.requiresReview)
        assertFalse(failed.sideEffectFree)
        assertTrue(
            "the watchdog settles at the deadline, not when the executor returns (took ${elapsedMillis}ms)",
            elapsedMillis < 15_000,
        )
        assertWatchdogAudit("WATCHDOG_DEADLINE")
        assertEquals("the stuck executor was entered exactly once", 1, executor.calls.size)
        assertEquals(DispatchOutcomeCode.TIMEOUT, sink.events.single().code)
    }

    @Test fun watchdogClosesEffectAdmissionBeforeInterruptingALateWorker() = checkFencedWatchdog(false)

    @Test fun watchdogPreservesUncertaintyAfterEffectAdmission() = checkFencedWatchdog(true)

    private fun checkFencedWatchdog(dispatchFirst: Boolean) {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        val late = java.util.concurrent.CompletableFuture<ToolExecutorResult.TimedOutWithEffectTruth?>()
        val executor =
            object : ToolExecutor {
                override val deadlineEffects = ToolDeadlineEffects("no dispatch", "unknown; inspect first")

                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    val enter = requireNotNull(call.beginDeadlineEffect)
                    if (dispatchFirst) check(enter() == null)
                    try {
                        Thread.sleep(30_000)
                    } catch (_: InterruptedException) {
                        late.complete(enter())
                    }
                    return ToolExecutorResult.Completed(emptyObject())
                }
            }
        registerTool(descriptor(timeout = 400.milliseconds), executor)
        val result =
            dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs())) as
                ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.TIMEOUT, result.code)
        assertEquals(!dispatchFirst, result.sideEffectFree)
        assertEquals(dispatchFirst, result.requiresReview)
        val lateResult = requireNotNull(late.get(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(result.requiresReview, lateResult.requiresReview)
        assertTrue(result.detail.startsWith(lateResult.detail))
        assertTrue(result.detail.contains("budgetMs=400"))
        assertTrue(
            result.detail
                .substringAfter("elapsedMs=")
                .substringBefore(' ')
                .toLong() >= 400,
        )
        assertWatchdogAudit("WATCHDOG_DEADLINE")
    }

    private fun assertWatchdogAudit(source: String) {
        val expected =
            buildJsonObject {
                put("cancelSource", source)
                put("observedAtEpochMillis", clock.instant.toEpochMilli())
            }
        assertEquals(expected, sink.events.single().executionDetail)
    }

    @Test
    fun anExecutorThrowingBeforeTheDeadlinePropagatesAsIfCalledInline() {
        val proof = proofFor("call-1")
        broker.script(ApprovalAcquisition.Approved(proof))
        val boom = IllegalStateException("executor exploded")
        registerTool(descriptor(), CaptureExecutor { throw boom })
        assertThrows(IllegalStateException::class.java) {
            dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        }
    }

    @Test
    fun cancelBeforeStartStopsWithZeroSideEffectsAndConsumesNothing() {
        val proof = proofFor("call-1")
        broker.script(ApprovalAcquisition.Approved(proof))
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(descriptor(), executor)
        val cancel = ManualCancel()
        cancel.cancelled = true
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), cancel = cancel))
        assertEquals(ToolDispatchOutcome.Cancelled, outcome)
        assertEquals(0, executor.invocations)
        assertEquals("nothing started, so the proof is never spent", 0, broker.consumeCalls.size)
        assertTrue("a pre-cancelled call must never present a card", broker.acquireCalls.isEmpty())
        assertNull(sink.events.single().approvalAcquiredAt)
        assertNull(sink.events.single().executionStartedAt)
        assertEquals(DispatchOutcomeCode.CANCELLED_BEFORE_START, sink.events.single().code)
    }

    @Test
    fun cancelAfterStartIsAStableErrorWithUnknownSideEffectState() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Cancelled })
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val failed = outcome as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.CANCELLED_AFTER_START, failed.code)
        assertTrue(failed.requiresReview)
        assertFalse(failed.sideEffectFree)
    }

    @Test
    fun executorConfirmedSideEffectFreeCancellationDoesNotRequireReview() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        registerTool(
            descriptor(),
            CaptureExecutor {
                ToolExecutorResult.CancelledWithEffectTruth(
                    "isolated cancellation",
                    sideEffectFree = true,
                    requiresReview = false,
                )
            },
        )
        val failed =
            dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs())) as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.CANCELLED_AFTER_START, failed.code)
        assertTrue(failed.sideEffectFree)
        assertFalse(failed.requiresReview)
        assertEquals("isolated cancellation", failed.detail)
    }

    @Test
    fun aStopBetweenApprovalAndStartConsumesNothingAndNeverExecutes() {
        // The user approves and hits stop in the same window: the broker hands back the
        // Approved acquisition and the turn-stop signal lands BEFORE execution starts.
        // The dispatcher's pre-start gate wins over the granted approval: Cancelled,
        // zero side effects, and the proof is NEVER spent (consume runs after the gate).
        val proof = proofFor("call-1")
        val cancel = ManualCancel()
        broker.script(ApprovalAcquisition.Approved(proof))
        broker.acquireHook = { req -> (req.cancel as? ManualCancel)?.cancelled = true }
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(descriptor(), executor)
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), cancel = cancel))
        assertEquals(ToolDispatchOutcome.Cancelled, outcome)
        assertEquals("a stop before start must never run the tool", 0, executor.invocations)
        assertEquals("the granted proof is never spent once the gate stops the call", 0, broker.consumeCalls.size)
        val event = sink.events.single()
        assertEquals(DispatchOutcomeCode.CANCELLED_BEFORE_START, event.code)
        assertNotNull("the acquisition happened before the gate", event.approvalAcquiredAt)
        assertNull(event.executionStartedAt)
    }

    @Test
    fun toolFailureSurfacesItsStableDetail() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Failed("disk full") })
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val failed = outcome as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.TOOL_FAILED, failed.code)
        assertEquals("disk full", failed.detail)
    }

    @Test
    fun ambiguousExternalDeliveryPropagatesTheNeedsReviewSignal() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        registerTool(
            descriptor(),
            CaptureExecutor { ToolExecutorResult.Failed("delivery ambiguous", requiresReview = true) },
        )

        val failed =
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs()),
            ) as ToolDispatchOutcome.ExecutionFailed

        assertTrue(failed.requiresReview)
        assertFalse(failed.sideEffectFree)
        assertThrows(IllegalArgumentException::class.java) {
            ToolExecutorResult.Failed("invalid", sideEffectFree = true, requiresReview = true)
        }
    }

    // ----------------------------------------------------------- bound result/verify

    @Test
    fun outputViolatingTheRegisteredOutputSchemaNeverReachesTheModel() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        val d =
            descriptor(
                outputSchema =
                    json(
                        """{"type":"object","properties":{"ok":{"type":"boolean"}},"required":["ok"],""" +
                            """ "additionalProperties":false}""",
                    ),
            )
        val effects =
            java.util.concurrent.atomic
                .AtomicInteger()
        registerTool(
            d,
            CaptureExecutor {
                effects.incrementAndGet()
                ToolExecutorResult.Completed(json("""{"unexpected":1}"""))
            },
        )
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val failed = outcome as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.INVALID_OUTPUT, failed.code)
        assertEquals(1, effects.get())
        assertTrue(failed.requiresReview)
        assertFalse(failed.sideEffectFree)
        assertEquals(null, sink.events.single().outputHash)
    }

    @Test
    fun oversizedOutputIsTruncatedWithTheFullHashPreserved() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        val d = descriptor(maxOutputBytes = 20L)
        val fullOutput = json("""{"data":"01234567890123456789"}""")
        registerTool(d, CaptureExecutor { ToolExecutorResult.Completed(fullOutput) })
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val succeeded = outcome as ToolDispatchOutcome.Succeeded
        val result = succeeded.result
        assertTrue(result.truncated)
        assertTrue("payload must respect the byte cap", result.payload.toByteArray(Charsets.UTF_8).size <= 20)
        val expected = sha256Hex("""{"data":"01234567890123456789"}""")
        assertEquals("the hash covers the FULL pre-truncation output", expected, result.outputHash.hex)
        assertTrue(sink.events.single().outputTruncated)
        assertEquals(expected, sink.events.single().outputHash)
    }

    // One 4-byte UTF-8 char (U+1F600 😀) — a Kotlin surrogate pair in UTF-16. Real
    // length: 9-byte `{"data":"` prefix + 4-byte char + 2-byte `"}"` suffix = 15 bytes.
    private fun surrogatePairPayload(): String = "{\"data\":\"" + "😀" + "\"}"

    @Test
    fun astralCharIsNotOverCountedWhenItExactlyFitsTheBudget() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        val fullOutput = surrogatePairPayload() // 15 UTF-8 bytes
        // The 4-byte char must count as 4, not two 3-byte surrogates (6). Counting it
        // as 6 pushes the real 15-byte output over a 15-byte cap and truncates it.
        val d = descriptor(maxOutputBytes = 15L)
        registerTool(d, CaptureExecutor { ToolExecutorResult.Completed(json(fullOutput)) })
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val succeeded = outcome as ToolDispatchOutcome.Succeeded
        val result = succeeded.result
        assertFalse(result.truncated)
        assertEquals(fullOutput, result.payload)
    }

    @Test
    fun truncationNeverSplitsASurrogatePairIntoAnOrphanHighSurrogate() {
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        val fullOutput = surrogatePairPayload() // 15 UTF-8 bytes
        // A 12-byte cap admits the 9-byte `{"data":"` prefix but not the whole 4-byte
        // char. The cut must land BEFORE the pair (clean ASCII), never in the middle:
        // the pair is one atomic unit. Counting each surrogate as 3 bytes lets the
        // high surrogate in (9+3=12 fits) but not the low one, ending the payload on
        // an unpaired high surrogate.
        val d = descriptor(maxOutputBytes = 12L)
        registerTool(d, CaptureExecutor { ToolExecutorResult.Completed(json(fullOutput)) })
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val succeeded = outcome as ToolDispatchOutcome.Succeeded
        val result = succeeded.result
        assertTrue(result.truncated)
        // The payload must be exactly the clean ASCII prefix — no orphan high surrogate.
        assertEquals("{\"data\":\"", result.payload)
        assertTrue(result.payload.toByteArray(Charsets.UTF_8).size <= 12)
    }

    @Test
    fun successfulDispatchAuditsOneEventWithMonotonicStageTimestamps() {
        val proof = proofFor("call-1")
        broker.script(ApprovalAcquisition.Approved(proof))
        registerTool(descriptor(), CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val event = sink.events.single()
        assertEquals("call-1", event.correlationId)
        assertEquals("turn-1", event.turnId)
        assertEquals("session-1", event.sessionId)
        assertEquals("fake", event.toolName)
        assertEquals("1", event.toolVersion)
        assertTrue(event.startedAt <= (event.policyDecidedAt ?: 0))
        assertTrue((event.policyDecidedAt ?: 0) <= (event.approvalAcquiredAt ?: 0))
        assertTrue((event.approvalAcquiredAt ?: 0) <= (event.executionStartedAt ?: 0))
        assertTrue((event.executionStartedAt ?: 0) <= event.finishedAt)
        assertNotNull(event.bindingHash)
        assertNotNull(event.actionFingerprint)
        assertNotNull(event.outputHash)
        assertFalse(event.outputTruncated)
    }

    // ------------------------------------------------------------------- fail closed

    @Test
    fun aFailingAuditSinkPropagatesInsteadOfReportingSuccess() {
        val failing =
            object : AuditSink {
                override fun record(event: DispatchAuditEvent): Unit = error("audit storage down")
            }
        val strict =
            ToolDispatcher(
                clock,
                registry,
                CapabilityCenter(RecordingResolver(usableCaps, clock)),
                PolicyEngine(clock),
                broker,
                failing,
            )
        registerTool(
            descriptor(operationClass = ToolOperationClass.READ_ONLY),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        try {
            strict.dispatch(request(tool("fake"), version(1), emptyArgs()))
            fail("expected the audit failure to propagate")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message?.contains("audit storage down") ?: false)
        }
    }

    // ------------------------------------------------------------ action fingerprint

    @Test
    fun theFingerprintIsInstanceBlindAndArgSensitive() {
        val base =
            ApprovalBinding(
                toolCallId = "call-1",
                toolName = "fake",
                toolVersion = "1",
                schemaHash = "a".repeat(64),
                contractHash = "f".repeat(64),
                scopeRef = "unscoped",
                sessionId = "session-1",
                executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                uiToken = "ui:card:1",
                argsHash = "b".repeat(64),
            )
        val otherInstance = base.copy(toolCallId = "call-2", uiToken = "ui:card:2")
        assertEquals(dispatcher.actionFingerprint(base), dispatcher.actionFingerprint(otherInstance))
        val differentArgs = base.copy(argsHash = "c".repeat(64))
        assertTrue(dispatcher.actionFingerprint(base) != dispatcher.actionFingerprint(differentArgs))
        val differentTarget = base.copy(executionTarget = ExecutionTargetType.LOCAL_QUICKJS)
        assertTrue(dispatcher.actionFingerprint(base) != dispatcher.actionFingerprint(differentTarget))
    }

    // ------------------------------------------------------------ HXA-042 contract gate

    @Test
    fun theDispatcherBindsTheLiveDescriptorsFullContractHash() {
        // HXA-042 gate wiring: the binding presented to the broker carries the LIVE
        // descriptor's contractHash (ADR-0011), so a later contract that changes only a
        // security field (keeping name/version/schema) hashes to a DIFFERENT binding and a
        // stale approval cannot authorize it. The audit bindingHash is the same live hash.
        val d = descriptor()
        registerTool(d, CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) })
        broker.script(ApprovalAcquisition.Approved(proofFor("call-1")))
        dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val binding = broker.acquireCalls.single().binding
        assertEquals("the binding carries the schema contract", d.schemaHash.hex, binding.schemaHash)
        assertEquals(
            "the binding carries the FULL security-descriptor contract",
            d.contractHash.hex,
            binding.contractHash,
        )
        assertEquals(binding.hash, sink.events.single().bindingHash)
        // A security-field-only variant (same name/version/schema) is a different binding:
        // the schema hash is unchanged, the contract hash is not — so a stale approval
        // minted for `d` hashes to a different binding than the variant's.
        val variant = d.copy(operationClass = ToolOperationClass.PRIVILEGED)
        assertTrue("schema unchanged", variant.schemaHash.hex == d.schemaHash.hex)
        assertTrue("contract changed", variant.contractHash.hex != d.contractHash.hex)
    }

    // ------------------------------------------------------------- time_now end-to-end

    @Test
    fun timeNowRunsTheNoApprovalPathEndToEnd() {
        TimeNowTool.register(registry, clock)
        val outcome = dispatcher.dispatch(request(tool(TimeNowTool.NAME), version(TimeNowTool.VERSION), emptyArgs()))
        val succeeded = outcome as ToolDispatchOutcome.Succeeded
        assertEquals(0, broker.acquireCalls.size)
        val payload = Json.parseToJsonElement(succeeded.result.payload).jsonObject
        assertEquals(
            clock.instant.toString(),
            (payload["utcIso"] as? kotlinx.serialization.json.JsonPrimitive)?.content,
        )
        assertEquals(DispatchOutcomeCode.SUCCESS, sink.events.single().code)
        assertFalse(succeeded.result.truncated)
        // the output validated against the registered output schema at the verify stage
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(TimeNowTool.descriptor().outputSchema, payload),
        )
    }

    @Test
    fun timeNowRejectsNonEmptyArgumentsAtTheValidateStage() {
        TimeNowTool.register(registry, clock)
        val outcome =
            dispatcher.dispatch(
                request(tool(TimeNowTool.NAME), version(TimeNowTool.VERSION), json("""{"tz":"utc"}""")),
            )
        val denied = outcome as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.INVALID_ARGUMENTS, denied.code)
        assertEquals(0, broker.acquireCalls.size)
    }

    // ------------------------------------------------- Single business execution and truthful failures

    @Test
    fun confirmedNoEffectFailureIsReturnedWithoutRepeatingTheAction() {
        var attempts = 0
        registerTool(
            descriptor(operationClass = ToolOperationClass.READ_ONLY),
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    attempts++
                    return ToolExecutorResult.Failed("temporary connection failure", sideEffectFree = true)
                }
            },
        )
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        assertTrue(outcome is ToolDispatchOutcome.ExecutionFailed)
        assertEquals(1, attempts)
        assertEquals(1, sink.events.size)
    }

    @Test
    fun nonIdempotentToolIsNotRetriedEvenWhenFailureReportsNoEffects() {
        var attempts = 0
        registerTool(
            descriptor(operationClass = ToolOperationClass.READ_ONLY).copy(idempotency = Idempotency.NON_IDEMPOTENT),
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    attempts++
                    return ToolExecutorResult.Failed("not started", sideEffectFree = true)
                }
            },
        )
        val outcome = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        assertTrue(outcome is ToolDispatchOutcome.ExecutionFailed)
        assertEquals(1, attempts)
        assertEquals(1, sink.events.size)
    }

    @Test
    fun anUnconfirmedFailureIsTerminal() {
        var attempts = 0
        registerTool(
            descriptor(operationClass = ToolOperationClass.READ_ONLY),
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    attempts++
                    return ToolExecutorResult.Failed("unknown state")
                }
            },
        )
        val outcome =
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs()),
            )
        val failed = outcome as ToolDispatchOutcome.ExecutionFailed
        assertEquals(DispatchOutcomeCode.TOOL_FAILED, failed.code)
        assertEquals("no side-effect confirmation, no retry", 1, attempts)
        assertEquals(1, sink.events.size)
        assertEquals(1, sink.events.single().attemptId)
    }

    @Test
    fun anUnexpectedThrowSettlesTheAttemptAuditBeforePropagating() {
        registerTool(
            descriptor(operationClass = ToolOperationClass.READ_ONLY),
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult = error("companion binder crashed")
            },
        )
        // The executor's runtime exception propagates (fail closed: the caller settles the
        // slot), BUT the attempt still gets its exactly-one audit row first.
        val thrown =
            assertThrows(IllegalStateException::class.java) {
                dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
            }
        assertTrue(thrown.message?.contains("companion binder crashed") == true)
        val event = sink.events.single()
        assertEquals(DispatchOutcomeCode.TOOL_FAILED, event.code)
        assertEquals(DecisionSource.FRAMEWORK, event.decisionSource)
        assertEquals(1, event.attemptId)
        // No retry: an unexpected throw means the side-effect state is UNKNOWN.
        assertEquals(1, sink.events.size)
    }

    @Test
    fun aStopWhileAwaitingApprovalSettlesTheAttemptAsCancelledNotFailed() {
        // The production broker blocks until the user decides or the turn stops, then
        // throws its cancel exception. The attempt's honest audit outcome is Cancelled
        // (the tool never started — no side effects): the SAME outcome the caller settles
        // durably. Recording TOOL_FAILED here would contradict the CANCELLED settlement
        // and paint an ordinary user stop as a tool failure on the audit page.
        val cancel = ManualCancel()
        broker.acquireThrows =
            { request ->
                (request.cancel as? ManualCancel)?.cancelled = true
                IllegalStateException("approval wait cancelled (turn stopped)")
            }
        registerTool(
            descriptor(),
            CaptureExecutor { error("the tool must never run after a stop") },
        )
        val thrown =
            assertThrows(IllegalStateException::class.java) {
                dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()).copy(cancel = cancel))
            }
        assertTrue(thrown.message?.contains("approval wait cancelled") == true)
        val event = sink.events.single()
        assertEquals(DispatchOutcomeCode.CANCELLED_BEFORE_START, event.code)
        assertEquals(DecisionSource.FRAMEWORK, event.decisionSource)
        assertNull("a cancelled-before-start attempt never executed", event.executionStartedAt)
    }

    @Test
    fun aRejectedDeniedIsRecordedSoTheSameActionIsNotRePresentedInTheTurn() {
        // The broker surfaces an already-DENIED record as Rejected(DENIED) from its mint
        // chain: the same action must then be SAME_TURN_DENIED, not re-presented.
        val proof = proofFor("call-1")
        broker.script(
            ApprovalAcquisition.Rejected(MintRejectionCode.DENIED),
            ApprovalAcquisition.Approved(proof),
        )
        registerTool(
            descriptor(),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        val first = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        val denied = first as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.APPROVAL_DENIED, denied.code)
        // Same action, new call id: the fingerprint guard stops it without a second card.
        val second = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs(), toolCallId = "call-2"))
        val secondDenied = second as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.SAME_TURN_DENIED, secondDenied.code)
        assertEquals("the card must not be presented twice for the same action", 1, broker.acquireCalls.size)
    }

    @Test
    fun anExpiredRejectionIsARecordStateSoASubstantiallyNewActionMayStillBeAsked() {
        // EXPIRED is a per-RECORD storage state (the card window lapsed), not a decision
        // about the action: it must NOT poison the action fingerprint. The SAME action is
        // re-asked (fresh card, approved); a materially CHANGED action is independently
        // approvable.
        val proof = proofFor("call-1")
        broker.script(
            ApprovalAcquisition.Rejected(MintRejectionCode.EXPIRED),
            ApprovalAcquisition.Approved(proof),
            ApprovalAcquisition.Approved(proof),
        )
        registerTool(
            descriptor(),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        val first = dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()))
        assertEquals(
            DispatchOutcomeCode.APPROVAL_EXPIRED,
            (first as ToolDispatchOutcome.Denied).code,
        )
        // Same action, new card: allowed to be asked again.
        assertTrue(
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs(), toolCallId = "call-2"),
            ) is ToolDispatchOutcome.Succeeded,
        )
        // A materially changed action (new argument bytes = new fingerprint): approvable.
        assertTrue(
            dispatcher.dispatch(
                request(tool("fake"), version(1), json("""{"k":"changed"}"""), toolCallId = "call-3"),
            ) is ToolDispatchOutcome.Succeeded,
        )
        assertEquals(3, broker.acquireCalls.size)
    }

    @Test
    fun aQueuedCallKeepsItsQueuedStampInEveryAttemptAuditRow() {
        registerTool(
            descriptor(operationClass = ToolOperationClass.READ_ONLY),
            CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) },
        )
        // queuedAt is the ENQUEUE time: it must not lie in the future of the dispatch.
        val queuedAt = clock.instant.minusMillis(500).toEpochMilli()
        dispatcher.dispatch(request(tool("fake"), version(1), emptyArgs()).copy(queuedAt = queuedAt))
        val event = sink.events.single()
        assertEquals(queuedAt, event.queuedAt)
        assertTrue(event.startedAt >= requireNotNull(event.queuedAt))
    }

    @Test
    fun executionPersistenceRunsAfterProofConsumptionAndBeforeExecutor() {
        val proof = proofFor("call-1")
        broker.script(ApprovalAcquisition.Approved(proof))
        val order = mutableListOf<String>()
        registerTool(
            descriptor(),
            CaptureExecutor {
                assertEquals(listOf("persist"), order)
                order += "execute"
                ToolExecutorResult.Completed(emptyObject())
            },
        )
        val outcome =
            dispatcher.dispatch(
                request(tool("fake"), version(1), emptyArgs()).copy(
                    onExecutionStarting = {
                        assertEquals(listOf(proof), broker.consumeCalls)
                        order += "persist"
                    },
                ),
            )
        assertTrue(outcome is ToolDispatchOutcome.Succeeded)
        assertEquals(listOf("persist", "execute"), order)
    }

    @Test
    fun rejectedAndCancelledCallsNeverPublishExecutionStarted() {
        var starts = 0
        val req = request(tool("fake"), version(1), emptyArgs()).copy(onExecutionStarting = { starts++ })
        assertTrue(dispatcher.dispatch(req) is ToolDispatchOutcome.Denied)
        registerTool(
            descriptor(operationClass = ToolOperationClass.READ_ONLY),
            CaptureExecutor { error("cancelled call must not execute") },
        )
        val cancelled =
            req.copy(
                cancel =
                    object : CancelSignal {
                        override fun isCancelled(): Boolean = true
                    },
            )
        assertTrue(dispatcher.dispatch(cancelled) is ToolDispatchOutcome.Cancelled)
        assertEquals(0, starts)
    }

    @Test
    fun executionPersistenceFailurePreventsEffectsAndIsAudited() {
        val executor = CaptureExecutor { ToolExecutorResult.Completed(emptyObject()) }
        registerTool(descriptor(operationClass = ToolOperationClass.READ_ONLY), executor)
        val req =
            request(tool("fake"), version(1), emptyArgs()).copy(
                onExecutionStarting = { error("storage unavailable") },
            )
        assertThrows(IllegalStateException::class.java) { dispatcher.dispatch(req) }
        assertEquals(0, executor.invocations)
        assertEquals(DispatchOutcomeCode.TOOL_FAILED, sink.events.single().code)
    }

    // ---------------------------------------------------------------------- helpers

    private fun tool(name: String): ToolName = ToolName(name)

    private fun version(v: Int): ToolVersion = ToolVersion(v)

    private fun emptyArgs(): JsonObject = json("{}")

    private fun emptyObject(): JsonObject = json("{}")

    private fun json(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    private fun proofFor(toolCallId: String): ApprovalProof = ApprovalProof(toolCallId, "e".repeat(64))

    // Eight contract fields: the fixture mirrors the descriptor's dispatch-relevant shape.
    @Suppress("LongParameterList")
    private fun descriptor(
        name: String = "fake",
        version: Int = 1,
        operationClass: ToolOperationClass = ToolOperationClass.LOCAL_MUTATION,
        inputSchema: JsonObject = json("""{"type":"object"}"""),
        outputSchema: JsonObject = json("""{"type":"object"}"""),
        requiredCapabilities: Set<Capability> = emptySet(),
        maxOutputBytes: Long = 1024L * 1024L,
        timeout: Duration = 30.seconds,
    ): ToolDescriptor =
        ToolDescriptor(
            name = tool(name),
            version = version(version),
            description = "test tool",
            inputSchema = inputSchema,
            outputSchema = outputSchema,
            operationClass = operationClass,
            timeout = timeout,
            maxOutputBytes = maxOutputBytes,
            requiredCapabilities = requiredCapabilities,
            idempotency = Idempotency.IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
        )

    private fun registerTool(
        d: ToolDescriptor,
        executor: ToolExecutor,
    ) {
        registry.register(d, executor)
    }

    // One parameter per request fact the tests exercise.
    @Suppress("LongParameterList")
    private fun request(
        tool: ToolName,
        version: ToolVersion,
        args: JsonObject,
        mode: AgentMode = AgentMode.ACT,
        chatToolsEnabled: Boolean = false,
        profile: SafetyProfile = SafetyProfile.STANDARD,
        scope: UserScope? = null,
        turnId: String = "turn-1",
        toolCallId: String = "call-1",
        cancel: CancelSignal = NoCancellation,
    ): ToolDispatchRequest =
        ToolDispatchRequest(
            toolCallId = toolCallId,
            turnId = turnId,
            sessionId = "session-1",
            toolName = tool,
            toolVersion = version,
            args = args,
            mode = mode,
            chatToolsEnabled = chatToolsEnabled,
            profile = profile,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            dataOrigin = DataOrigin.WORKSPACE,
            scope = scope,
            uiToken = "ui:card:1",
            cancel = cancel,
        )

    private fun sha256Hex(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { b -> "%02x".format(b) }
    }

    private class FakeClock(
        var instant: Instant,
    ) : Clock {
        override fun now(): Instant = instant

        fun plusSeconds(seconds: Long): Instant = instant.plusMillis(seconds * 1000L)
    }

    private class RecordingResolver(
        private val usable: MutableSet<Capability>,
        private val clock: Clock,
    ) : CapabilityResolver {
        override fun resolve(capability: Capability): CapabilityGrant =
            CapabilityGrant(
                capability = capability,
                state = if (capability in usable) GrantState.GRANTED else GrantState.UNAVAILABLE,
                grantedBySystem = true,
                userScope = null,
                checkedAt = clock.now(),
            )
    }

    private class ScriptedBroker : ApprovalBroker {
        val scripted = ArrayDeque<ApprovalAcquisition>()
        val acquireCalls = mutableListOf<ApprovalRequest>()
        val consumeCalls = mutableListOf<ApprovalProof>()

        /** When it returns non-null, acquire throws that (the broker's cancel exception). */
        var acquireThrows: (ApprovalRequest) -> Throwable? = { null }

        /** Runs right before a scripted acquisition is returned — a deterministic race seam. */
        var acquireHook: (ApprovalRequest) -> Unit = {}
        var consumeHook: () -> Unit = {}

        fun script(vararg acquisitions: ApprovalAcquisition) {
            scripted.addAll(acquisitions)
        }

        override fun acquire(request: ApprovalRequest): ApprovalAcquisition {
            acquireCalls += request
            acquireThrows(request)?.let { throw it }
            acquireHook(request)
            check(scripted.isNotEmpty()) { "broker scripted empty" }
            return scripted.removeFirst()
        }

        override fun consume(proof: ApprovalProof) {
            consumeHook()
            consumeCalls += proof
        }
    }

    private class RecordingSink : AuditSink {
        val events = mutableListOf<DispatchAuditEvent>()

        override fun record(event: DispatchAuditEvent) {
            events += event
        }
    }

    private class ManualCancel : CancelSignal {
        var cancelled = false

        override fun isCancelled(): Boolean = cancelled
    }

    private class CaptureExecutor(
        private val result: () -> ToolExecutorResult,
    ) : ToolExecutor {
        val calls = mutableListOf<ExecutableToolCall>()
        var invocations = 0
            private set

        override fun execute(call: ExecutableToolCall): ToolExecutorResult {
            invocations++
            calls += call
            return result()
        }
    }
}
