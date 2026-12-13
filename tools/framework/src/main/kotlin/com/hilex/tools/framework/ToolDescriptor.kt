package com.hilex.tools.framework

import com.hilex.core.model.Capability
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.Hex
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.model.isReviewModeAdmitted
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/**
 * The stable, registry-registered contract of one tool (architecture doc
 * section 7, HXA-030).
 *
 * Identity is ([name], [version]): the name is the stable model-visible name
 * (built-in snake_case names or source-qualified remote names), the version is the
 * monotonic tool API version. The [schemaHash] binds the INPUT + OUTPUT
 * schema contract: any schema change is a new hash, and the hash participates
 * in approval binding (doc 10 section 4.3: a schema change invalidates all
 * approvals for the tool).
 *
 * [operationClass] describes the operation: Plan mode admits [ToolOperationClass.READ_ONLY]
 * or closed [ToolOperationClass.METADATA] operations (core:agent ModePolicy consumes this
 * descriptor). [requiredCapabilities] uses core:model's unified
 * [Capability] enum; capability states describe what the app CAN do and never
 * replace per-call Tool Policy. [executionTarget] is the target KIND the tool
 * runs on (the concrete target instance is bound at dispatch, HXA-035).
 *
 * [timeout] and [maxOutputBytes] are the hard LIMITS the dispatcher enforces
 * (doc 02 section 7.1: Timeout/Cancellation 包装 + 输出大小限制); they are
 * part of the contract, not runtime tuning.
 *
 * Both [inputSchema] and [outputSchema] must satisfy the tool schema SUBSET
 * ([ToolSchema], HXA-031) at construction — an unknown keyword, an out-of-type
 * keyword, or a malformed keyword value makes the descriptor unconstructible,
 * which is how "unknown keyword 拒绝注册" is enforced for every source.
 */
@Suppress("LongParameterList") // one parameter per doc 02 section 7 contract field (+ execution target + origin)
data class ToolDescriptor(
    val name: ToolName,
    val version: ToolVersion,
    val description: String,
    val inputSchema: JsonObject,
    val outputSchema: JsonObject,
    val operationClass: ToolOperationClass,
    val timeout: Duration,
    val maxOutputBytes: Long,
    val requiredCapabilities: Set<Capability>,
    val idempotency: Idempotency,
    val executionTarget: ExecutionTargetType,
    val origin: ToolOrigin,
    /** Same-origin tools to expose together when available. Discovery only; never authority or execution. */
    val discoveryCompanions: Set<ToolName> = emptySet(),
    /** Retrieval only; omitted category defaults to the name namespace. */
    val discovery: ToolDiscoveryHints = ToolDiscoveryHints(),
    /** Optional author projection for model requests. Execution and approval always use [inputSchema]. */
    val modelInputOverride: JsonObject? = null,
) {
    private val operationVariants = ToolOperationVariants.MOBILE_SCREEN.takeIf { it.supports(this) }

    val discoveryOperationClass: ToolOperationClass
        get() = operationVariants?.discoveryClass ?: operationClass

    fun operationClassFor(args: JsonObject): ToolOperationClass = operationVariants?.classify(args) ?: operationClass

    val modelInputSchema: JsonObject get() = modelInputOverride ?: inputSchema

    init {
        modelInputOverride?.let { model ->
            val violations = ToolSchema.check(model)
            require(
                violations.isEmpty(),
            ) { "invalid model input schema for ${name.value}: ${violations.joinToString()}" }
        }
        require(description.isNotBlank()) { "tool description must not be blank" }
        require(description.length <= MAX_DESCRIPTION_LENGTH) {
            "tool description exceeds $MAX_DESCRIPTION_LENGTH characters"
        }
        require(timeout > Duration.ZERO) { "tool timeout must be positive" }
        require(timeout <= MAX_TIMEOUT) {
            "tool timeout exceeds the $MAX_TIMEOUT framework cap (long-running work belongs to Goals, not tools)"
        }
        require(maxOutputBytes > 0) { "maxOutputBytes must be positive" }
        require(maxOutputBytes <= MAX_OUTPUT_BYTES_CAP) {
            "maxOutputBytes exceeds the ${MAX_OUTPUT_BYTES_CAP} byte framework cap"
        }
        // Schema subset gate (HXA-031, "unknown keyword 拒绝注册"): a
        // descriptor with an out-of-subset schema cannot be constructed, so
        // no source and no registry path can register one (single
        // enforcement point).
        val inputViolations = ToolSchema.check(inputSchema)
        require(inputViolations.isEmpty()) {
            "invalid input schema for ${name.value}: ${inputViolations.joinToString("; ")}"
        }
        val outputViolations = ToolSchema.check(outputSchema)
        require(outputViolations.isEmpty()) {
            "invalid output schema for ${name.value}: ${outputViolations.joinToString("; ")}"
        }
        // Namespace separation (doc 02 section 7.1): MCP names come from MCP
        // origins only, built-in names from built-in origins only.
        if (origin == ToolOrigin.BuiltInOrigin || origin is ToolOrigin.PluginOrigin) {
            require(Regex("[a-z][a-z0-9_]{0,63}").matches(name.value)) {
                "product tool names must use lowercase snake_case: ${name.value}"
            }
        }
        require(name.value != "bash" || origin == ToolOrigin.BuiltInOrigin) { "bash is a built-in tool name" }
        val isMcpName = name.value.startsWith(MCP_NAME_PREFIX)
        val isA2aName = name.value.startsWith(A2A_NAME_PREFIX)
        require((origin is ToolOrigin.McpOrigin) == isMcpName && (origin is ToolOrigin.A2aOrigin) == isA2aName) {
            "origin/name mismatch: ${name.value} has origin ${origin::class.simpleName}"
        }
        if (origin is ToolOrigin.McpOrigin || origin is ToolOrigin.A2aOrigin) {
            // MCP tools call OUT to a server: from the device's point of view
            // the effect is at least NETWORK. A server-provided readOnlyHint
            // can never classify (or reclassify) a tool as READ_ONLY
            // (doc 02 section 7 / doc 10 section 4.4).
            require(!operationClass.isReviewModeAdmitted) {
                "remote tool ${name.value} can never be classified READ_ONLY or METADATA"
            }
        }
    }

    /**
     * Stable SHA-256 over the canonical input + output schema (see
     * [ToolSchemaCanonicalizer]). Deterministic for the same parsed schema
     * regardless of key order; different for any semantic difference.
     */
    val schemaHash: Sha256 = schemaHashOf(inputSchema, outputSchema)

    /**
     * The full security-descriptor contract hash (ADR-0011, HXA-042): SHA-256 over a
     * canonical form of the execution contract — the identity [schemaHash] already carries,
     * plus the security contract the schema hash cannot see (operation class,
     * hard timeout, output cap, required capabilities, idempotency, execution target, and
     * origin).
     *
     * [schemaHash] binds ONLY the schema; [contractHash] is the superset that also covers
     * the security fields. Binding [contractHash] into [com.hilex.core.policy.ApprovalBinding]
     * is what makes a contract that keeps `(name, version, schemaHash)` constant but changes a
     * security field (a longer timeout, a bigger output cap, a newly-required capability, a
     * different operation class) a DIFFERENT approval binding — so an approval minted for the old
     * contract is rejected (roadmap HXA-042 gate). [schemaHash] stays on the descriptor (and
     * on the binding) on its own: it names the schema contract for the model table and audit
     * independently of the security set.
     * [discoveryCompanions] only controls catalog exposure and is excluded from this security hash.
     */
    val contractHash: Sha256 = contractHashOf(this)

    companion object {
        /** The `mcp_` name prefix (doc 02 section 7.1, doc 10 section 4.3). */
        const val MCP_NAME_PREFIX = "mcp_"

        /** The `a2a_` namespace is reserved for user-enabled remote Agent Skills. */
        const val A2A_NAME_PREFIX = "a2a_"

        const val MAX_DESCRIPTION_LENGTH = 1024

        /**
         * A tool that runs for days is a Goal, not a tool: the dispatcher's
         * timeout is a hard bound on one model-visible call (doc 02 section
         * 7.1), and unbounded tool timeouts would break the turn state machine.
         */
        val MAX_TIMEOUT: Duration = 24.hours

        /** The tool output byte cap must stay below the transport's 8 MiB wire body bound. */
        const val MAX_OUTPUT_BYTES_CAP: Long = 8 * 1024 * 1024

        /** A byte that can never occur in the canonical form: the hash input is unambiguous. */
        private const val SCHEMA_HASH_SEPARATOR = "\u0000"

        /**
         * The stable schema hash: SHA-256 over the canonical input schema, a
         * separator byte that cannot occur in the canonical form, and the
         * canonical output schema.
         */
        fun schemaHashOf(
            inputSchema: JsonObject,
            outputSchema: JsonObject,
        ): Sha256 {
            val canonical =
                ToolSchemaCanonicalizer.canonicalize(inputSchema) +
                    SCHEMA_HASH_SEPARATOR +
                    ToolSchemaCanonicalizer.canonicalize(outputSchema)
            return Sha256(
                Hex.encode(MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))),
            )
        }

        /**
         * Versioned JSON arrays preserve field boundaries, including remote origin fields.
         * Source availability keys ([ToolOrigin.canonicalOf]) are NOT unambiguous security
         * encodings: user/remote fields may contain their delimiter. Keep those existing
         * preference keys separate so a hash correction cannot reset disabled tools.
         * Display-only MCP hints remain excluded. The v2 encoding invalidates old approvals.
         */
        fun contractHashOf(descriptor: ToolDescriptor): Sha256 =
            Sha256(
                Hex.encode(
                    MessageDigest.getInstance("SHA-256").digest(
                        descriptor.contractCanonicalForm().toByteArray(Charsets.UTF_8),
                    ),
                ),
            )

        /** Fixed-order, escaped strings; schema identity retains its existing encoding. */
        private fun ToolDescriptor.contractCanonicalForm(): String =
            JsonArray(
                listOf(
                    "helix-tool-contract-v1",
                    name.value,
                    version.value.toString(),
                    description,
                    schemaHash.hex,
                    operationClass.name,
                    timeout.inWholeMilliseconds.toString(),
                    maxOutputBytes.toString(),
                    // ADR-0011: capabilities canonicalize BY NAME — a set's iteration order is not
                    // stable across equal constructions, and the digest must not depend on it.
                    requiredCapabilities.sortedBy { it.name }.joinToString(separator = ",") { it.name },
                    idempotency.name,
                    executionTarget.name,
                ).map(::JsonPrimitive) +
                    listOf(origin.contractIdentity()) +
                    listOfNotNull(operationVariants?.name?.let(::JsonPrimitive)),
            ).toString()

        private fun ToolOrigin.contractIdentity(): JsonArray =
            JsonArray(
                when (this) {
                    ToolOrigin.BuiltInOrigin -> {
                        listOf("built-in")
                    }

                    is ToolOrigin.PluginOrigin -> {
                        listOf("plugin", pluginId, pluginVersion, runtimeId)
                    }

                    is ToolOrigin.McpOrigin -> {
                        listOf("mcp", serverId, protocolVersion, sourceSchemaHash)
                    }

                    is ToolOrigin.A2aOrigin -> {
                        listOf(
                            "a2a",
                            agentId,
                            skillId,
                            interfaceOrigin,
                            binding,
                            protocolVersion,
                            cardHash,
                            skillHash,
                        )
                    }
                }.map(::JsonPrimitive),
            )
    }
}
