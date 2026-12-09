package com.hilex.extensions.mcp

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.McpServerId
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.policy.DataSensitivity
import com.hilex.core.policy.EgressRequest
import com.hilex.core.policy.EgressTarget
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.McpToolSource
import com.hilex.tools.framework.McpToolSpec
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

fun interface McpToolCaller {
    /** Executes only after Dispatcher policy/approval; registry must honor deadline/cancel. */
    fun call(
        call: ExecutableToolCall,
        serverToolName: String,
    ): McpToolResult
}

data class McpSessionSendSummary(
    val serverId: McpServerId,
    val origin: String,
    val dataSensitivity: DataSensitivity,
    val argumentBytes: Int,
    val argumentHash: String,
)

data class McpToolDispatchFacts(
    val egress: EgressRequest,
    val sendSummary: McpSessionSendSummary,
    val originSeenInSession: Boolean,
    val sourceBindingChanged: Boolean,
    val checkpointRequired: Boolean,
)

class McpSessionCheckpointTracker {
    private val lock = Any()
    private var lastEndpoint: String? = null
    private val schemaByTool = mutableMapOf<String, String>()
    private val sensitivityByTool = mutableMapOf<String, DataSensitivity>()

    fun evaluate(
        endpoint: String,
        toolName: String,
        schemaHash: String,
        sensitivity: DataSensitivity,
    ): McpCheckpointChange =
        synchronized(lock) {
            val previousEndpoint = lastEndpoint
            val previousSchema = schemaByTool[toolName]
            val previousSensitivity = sensitivityByTool[toolName]
            val change =
                McpCheckpointChange(
                    endpointChanged = previousEndpoint != null && previousEndpoint != endpoint,
                    schemaChanged = previousSchema != null && previousSchema != schemaHash,
                    sensitivityChanged = previousSensitivity != null && previousSensitivity != sensitivity,
                    firstSend = previousEndpoint == null || previousSchema == null || previousSensitivity == null,
                )
            lastEndpoint = endpoint
            schemaByTool[toolName] = schemaHash
            sensitivityByTool[toolName] = sensitivity
            change
        }
}

data class McpCheckpointChange(
    val endpointChanged: Boolean,
    val schemaChanged: Boolean,
    val sensitivityChanged: Boolean,
    val firstSend: Boolean,
) {
    val required: Boolean = endpointChanged || schemaChanged || sensitivityChanged || firstSend
}

class McpDynamicToolBridge(
    private val config: McpServerConfig,
    private val identity: McpServerIdentity,
    metadata: List<McpToolMetadata>,
    caller: McpToolCaller,
    resourceCaller: McpToolCaller? = null,
    media: McpResultMedia = McpResultMedia(),
) {
    init {
        require(config.enabled) { "MCP tools can only be registered from a user-enabled server" }
    }

    private val allMetadata = metadata + if (resourceCaller != null) McpResourceTools.metadata() else emptyList()

    init {
        require(allMetadata.map { it.name }.distinct().size == allMetadata.size) {
            "Remote tool conflicts with host resource tool name"
        }
    }

    private val source =
        McpToolSource(
            serverId = config.id.value,
            protocolVersion = identity.negotiatedProtocolVersion,
            specs = allMetadata.map { tool -> tool.toSpec() },
        )
    private val descriptors =
        source.load().zip(allMetadata) { descriptor, tool ->
            if (resourceCaller != null && tool.name in McpResourceTools.names) {
                descriptor.withModelInputShape("additionalProperties", fieldDescriptions = true)
            } else {
                descriptor
            }
        }
    private val executors =
        descriptors.zip(allMetadata).associate { (descriptor, tool) ->
            descriptor to
                McpToolExecutor(
                    tool.name,
                    if (resourceCaller != null && tool.name in McpResourceTools.names) resourceCaller else caller,
                    media,
                )
        }

    fun register(
        registry: ToolRegistry,
        beforePublish: () -> Unit = {},
    ) {
        registry.replaceMcpServer(
            config.id.value,
            executors.map { (descriptor, executor) ->
                com.hilex.tools.framework.ToolBinding(
                    descriptor,
                    executor,
                    MessageDigest
                        .getInstance(
                            "SHA-256",
                        ).digest((config.endpoint.full + "\n" + descriptor.contractHash.hex).toByteArray())
                        .joinToString("") {
                            "%02x".format(it)
                        },
                )
            },
            beforePublish = beforePublish,
        )
    }

    fun descriptors(): List<ToolDescriptor> = descriptors

    fun matchesConfiguration(current: McpServerConfig): Boolean = config == current

    fun serverIdentity(): McpServerIdentity = identity

    fun dispatchFacts(
        descriptor: ToolDescriptor,
        arguments: JsonObject,
        sensitivity: DataSensitivity,
        tracker: McpSessionCheckpointTracker,
    ): McpToolDispatchFacts {
        val origin = descriptor.origin as? com.hilex.tools.framework.ToolOrigin.McpOrigin
        require(origin?.serverId == config.id.value) { "descriptor does not belong to this MCP server" }
        val canonicalArguments = arguments.canonicalJson()
        val checkpoint =
            tracker.evaluate(
                endpoint = config.endpoint.full,
                toolName = descriptor.name.value,
                schemaHash = origin.sourceSchemaHash,
                sensitivity = sensitivity,
            )
        return McpToolDispatchFacts(
            egress = EgressRequest(EgressTarget.Mcp(config.id), config.endpoint, sensitivity),
            sendSummary =
                McpSessionSendSummary(
                    serverId = config.id,
                    origin = config.endpoint.origin,
                    dataSensitivity = sensitivity,
                    argumentBytes = canonicalArguments.toByteArray(Charsets.UTF_8).size,
                    argumentHash = canonicalArguments.sha256(),
                ),
            originSeenInSession = !checkpoint.firstSend && !checkpoint.endpointChanged,
            sourceBindingChanged = checkpoint.schemaChanged,
            checkpointRequired = checkpoint.required,
        )
    }

    private fun McpToolMetadata.toSpec(): McpToolSpec =
        McpToolSpec(
            serverToolName = name,
            version = ToolVersion(1),
            description = description?.take(ToolDescriptor.MAX_DESCRIPTION_LENGTH) ?: "MCP tool $name",
            inputSchema = inputSchema,
            outputSchema = MCP_RESULT_SCHEMA,
            operationClass = ToolOperationClass.NETWORK,
            timeout = 60.seconds,
            maxOutputBytes = 2L * 1024 * 1024,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            sourceSchemaHash = schemaHash,
            serverProvidedHints = serverProvidedHints,
        )
}

private class McpToolExecutor(
    private val serverToolName: String,
    private val caller: McpToolCaller,
    private val media: McpResultMedia,
) : ToolExecutor {
    @Suppress("ReturnCount") // cancellation and deadline are terminal pre-network exits
    override fun execute(call: ExecutableToolCall): ToolExecutorResult {
        if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
        if (java.time.Instant.now() >= call.deadline) return ToolExecutorResult.TimedOut
        return runCatching { caller.call(call, serverToolName) }
            .fold(
                onSuccess = { result -> received(call, result) },
                onFailure = { failure ->
                    mcpFailure(call, failure)
                },
            )
    }

    private fun received(
        call: ExecutableToolCall,
        result: McpToolResult,
    ): ToolExecutorResult {
        val audit =
            buildJsonObject {
                put("mcpServerResultError", result.isError)
                put("mcpResultBlocks", result.blocks.size)
                put("mcpStructuredResult", result.structuredContent != null)
                put("mcpConnectionAttempts", result.connectionAttempts)
                put("mcpConnectionClosed", result.connectionClosed)
            }
        return try {
            val (output, visuals, omissions) = media.capture(call, result)
            if (result.isError) {
                ToolExecutorResult.FailedWithOutput(
                    output,
                    audit,
                    visualArtifacts = visuals,
                    mediaOmissions = omissions,
                )
            } else {
                ToolExecutorResult.Completed(output, audit, visualArtifacts = visuals, mediaOmissions = omissions)
            }
        } catch (_: CancellationException) {
            stoppedAfterReply(call, audit)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            stoppedAfterReply(call, audit)
        }
    }

    private fun stoppedAfterReply(
        call: ExecutableToolCall,
        audit: JsonObject,
    ): ToolExecutorResult {
        val detail = "MCP request=REPLIED; originalCallId=${call.toolCallId}; capture interrupted. Inspect effects."
        return if (java.time.Instant.now() >= call.deadline) {
            ToolExecutorResult.TimedOutWithEffectTruth(detail, false, true, audit)
        } else {
            ToolExecutorResult.CancelledWithEffectTruth(detail, false, true, audit)
        }
    }
}

private fun String.sha256(): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }

private val MCP_RESULT_SCHEMA =
    buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("isError", buildJsonObject { put("type", "boolean") })
                put(
                    "blocks",
                    buildJsonObject {
                        put("type", "array")
                        put(
                            "items",
                            buildJsonObject {
                                put("type", "object")
                                put("additionalProperties", true)
                            },
                        )
                    },
                )
                put(
                    "structuredContent",
                    buildJsonObject {
                        put("type", "object")
                        put("additionalProperties", true)
                    },
                )
            },
        )
        put(
            "required",
            buildJsonArray {
                add(JsonPrimitive("isError"))
                add(JsonPrimitive("blocks"))
            },
        )
        put("additionalProperties", false)
    }

private fun mcpFailure(
    call: ExecutableToolCall,
    failure: Throwable,
): ToolExecutorResult {
    val facts = failure as? McpCallProgress
    val sent = facts?.requestSent ?: true
    // NOT_SENT describes tools/call only: credential refresh or bootstrap may already have effects.
    val state = if (sent) "UNKNOWN" else "NOT_SENT"
    val guidance = if (sent) "Inspect remote effects; cancellation is not rollback" else "No tool request submitted"
    val cause = failure.cause ?: failure
    resourceFailureFeedback(cause, sent, facts?.connectionAttempts, call.toolCallId)?.let { return it }
    val resourceFailure = resourceFailureCode(cause)
    val detail =
        "MCP request=$state; originalCallId=${call.toolCallId}; " +
            "cause=${cause::class.simpleName}$resourceFailure; $guidance"
    val audit =
        buildJsonObject {
            put("requestSent", sent)
            put("connectionAttempts", facts?.connectionAttempts ?: 1)
        }
    val timedOut =
        failure is TimeoutCancellationException ||
            (failure is McpCallCancellation && failure.deadlineExceeded)
    return when {
        timedOut -> {
            ToolExecutorResult.TimedOutWithEffectTruth(detail, false, sent, audit)
        }

        failure is CancellationException || failure is InterruptedException -> {
            ToolExecutorResult.CancelledWithEffectTruth(detail, false, sent, audit)
        }

        else -> {
            ToolExecutorResult.Failed(detail, sideEffectFree = false, requiresReview = sent, auditDetail = audit)
        }
    }
}

private fun resourceFailureCode(cause: Throwable): String =
    (cause as? McpResourceException)
        ?.reason
        ?.name
        ?.let { "; resourceFailure=$it" }
        .orEmpty()
