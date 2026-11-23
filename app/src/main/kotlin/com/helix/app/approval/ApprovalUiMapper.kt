package com.helix.app.approval

import com.helix.app.R
import com.helix.app.tool.SessionToolEffectClassifier
import com.helix.core.model.DispatchOutcomeCode
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.SafetyProfile
import com.helix.core.model.ToolOperationClass
import com.helix.core.policy.ApprovalBinding
import com.helix.core.policy.DataOrigin
import com.helix.core.policy.DataSensitivity
import com.helix.core.policy.EgressTarget
import com.helix.core.policy.HighSensitivityRule
import com.helix.feature.conversation.presentation.ApprovalCardState
import com.helix.feature.conversation.presentation.ApprovalCardUi
import com.helix.feature.conversation.presentation.ApprovalLabel
import com.helix.feature.conversation.presentation.BoundedRuleUi
import com.helix.feature.conversation.presentation.CodeExecutionUi
import com.helix.runtime.quickjs.JsExecutionLimits
import com.helix.tools.framework.CanonicalArgs
import com.helix.tools.framework.DecisionSource
import com.helix.tools.framework.ToolDescriptor
import com.helix.tools.framework.ToolJsonNumbers
import com.helix.tools.framework.ToolOrigin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import com.helix.feature.conversation.R as ConversationR

/**
 * Maps the execution-path facts onto [ApprovalCardUi] (roadmap HXA-036). Pure and
 * JVM-testable: every label rule (operation, target, source, category, state) lives here so the
 * rendered card and the tests share one implementation. One object on purpose: the
 * display mapping is a single surface — splitting it would fragment the card's contract.
 *
 * HXA-069: every user-visible label is emitted as a STABLE string-resource ID (+ args) —
 * never locale text — so this object holds no [android.content.Context]; the Android UI
 * resolves the IDs via `stringResource`.
 */
@Suppress("TooManyFunctions")
object ApprovalUiMapper {
    /** The verifier line: what the pipeline checks after execution (doc 02 section 7.1 变更后验证)
     * — a string-resource ID (HXA-069), resolved by the UI.
     */
    val VERIFIER_TEXT: Int = R.string.approval_verifier_text

    /** 预期影响: the registered contract's description — what the tool says it does (a stable,
     * developer-registered contract text — pass-through, not localized here).
     */
    fun expectedImpact(description: String): String = description

    /** 来源: an exhaustive localized label for every registered [ToolOrigin]. */
    fun sourceLabel(origin: ToolOrigin): ApprovalLabel =
        when (origin) {
            ToolOrigin.BuiltInOrigin -> ApprovalLabel(R.string.approval_source_builtin)
            is ToolOrigin.PluginOrigin -> ApprovalLabel(R.string.approval_source_plugin, listOf(origin.pluginId))
            is ToolOrigin.McpOrigin -> ApprovalLabel(R.string.approval_source_mcp, listOf(origin.serverId))
            is ToolOrigin.A2aOrigin -> ApprovalLabel(R.string.approval_source_a2a, listOf(origin.agentId))
        }

    /**
     * User-facing execution failure summary. Raw executor details remain locale-independent for
     * persistence, audit, and model/tool result handling; they must not cross into Compose UI.
     */
    fun executionFailureLabel(
        origin: ToolOrigin?,
        requiresReview: Boolean,
    ): Int =
        if (requiresReview) {
            ConversationR.string.tool_failure_requires_review
        } else {
            when (origin) {
                is ToolOrigin.McpOrigin -> R.string.tool_failure_mcp

                is ToolOrigin.A2aOrigin -> R.string.tool_failure_a2a

                is ToolOrigin.PluginOrigin,
                ToolOrigin.BuiltInOrigin,
                null,
                -> R.string.tool_failure_generic
            }
        }

    fun providerMcpIdLabel(
        isMcp: Boolean,
        serverId: String?,
    ): String? = if (isMcp) serverId else null

    /** 目标: the isolation boundary the tool runs in — a string-resource ID (HXA-069). */
    fun targetLabel(
        target: ExecutionTargetType,
        native: Boolean = false,
    ): Int =
        when (target) {
            ExecutionTargetType.LOCAL_ANDROID -> {
                R.string.approval_target_local_android
            }

            ExecutionTargetType.LOCAL_QUICKJS -> {
                if (native) R.string.approval_target_native_quickjs else R.string.approval_target_local_quickjs
            }

            ExecutionTargetType.LOCAL_PROOT -> {
                R.string.approval_target_local_proot
            }

            ExecutionTargetType.LOCAL_CLI_RUNTIME -> {
                R.string.approval_target_local_cli
            }

            ExecutionTargetType.LOCAL_ROOT -> {
                R.string.approval_target_local_root
            }
        }

    /** Concrete operation label; permission reasons and affected scope are displayed separately. */
    fun operationLabel(operation: ToolOperationClass): Int =
        when (operation) {
            ToolOperationClass.READ_ONLY -> R.string.operation_read
            ToolOperationClass.METADATA -> R.string.operation_metadata
            ToolOperationClass.LOCAL_MUTATION -> R.string.operation_file_change
            ToolOperationClass.NETWORK -> R.string.operation_network
            ToolOperationClass.EXTERNAL_ACTION -> R.string.operation_external
            ToolOperationClass.CODE_EXECUTION -> R.string.operation_execute
            ToolOperationClass.PRIVILEGED -> R.string.operation_privileged
        }

    /** Stable user-visible labels for the dispatch outcome codes (audit page + card) —
     * string-resource IDs (HXA-069).
     * The complexity is the exhaustive label table for the closed enum — one branch per
     * code, no logic (a new code without a label is a compile error). */
    @Suppress("CyclomaticComplexMethod", "LongMethod")
    fun codeLabel(code: DispatchOutcomeCode): Int =
        when (code) {
            DispatchOutcomeCode.UNKNOWN_TOOL -> {
                R.string.approval_code_unknown_tool
            }

            DispatchOutcomeCode.NO_IMPLEMENTATION -> {
                R.string.approval_code_no_implementation
            }

            DispatchOutcomeCode.INVALID_ARGUMENTS -> {
                R.string.approval_code_invalid_arguments
            }

            DispatchOutcomeCode.BUDGET_EXHAUSTED -> {
                ConversationR.string.model_error_goal_budget_limit
            }

            DispatchOutcomeCode.POLICY_DENIED -> {
                R.string.approval_code_policy_denied
            }

            DispatchOutcomeCode.SAME_TURN_DENIED -> {
                R.string.approval_code_same_turn_denied
            }

            DispatchOutcomeCode.APPROVAL_PENDING -> {
                R.string.approval_code_approval_pending
            }

            DispatchOutcomeCode.APPROVAL_DENIED -> {
                R.string.approval_code_approval_denied
            }

            DispatchOutcomeCode.APPROVAL_EXPIRED -> {
                R.string.approval_code_approval_expired
            }

            DispatchOutcomeCode.APPROVAL_CONSUMED -> {
                R.string.approval_code_approval_consumed
            }

            DispatchOutcomeCode.APPROVAL_NOT_FOUND -> {
                R.string.approval_code_approval_not_found
            }

            DispatchOutcomeCode.CANCELLED_BEFORE_START -> {
                R.string.approval_code_cancelled_before_start
            }

            DispatchOutcomeCode.SUCCESS -> {
                R.string.approval_code_success
            }

            DispatchOutcomeCode.TIMEOUT -> {
                R.string.approval_code_timeout
            }

            DispatchOutcomeCode.CANCELLED_AFTER_START -> {
                R.string.approval_code_cancelled_after_start
            }

            DispatchOutcomeCode.TOOL_FAILED -> {
                R.string.approval_code_tool_failed
            }

            DispatchOutcomeCode.INVALID_OUTPUT -> {
                R.string.approval_code_invalid_output
            }

            DispatchOutcomeCode.TOOL_DISABLED -> {
                R.string.approval_code_tool_disabled
            }

            DispatchOutcomeCode.OPERATION_DENIED -> {
                R.string.approval_code_operation_denied
            }

            DispatchOutcomeCode.OPERATION_DENIED_DOMAIN -> {
                R.string.approval_code_operation_denied_domain
            }
        }

    /** 决策来源: a string-resource ID (HXA-069). */
    fun sourceLabel(source: DecisionSource): Int =
        when (source) {
            DecisionSource.POLICY -> R.string.approval_decision_source_policy
            DecisionSource.USER -> R.string.approval_decision_source_user
            DecisionSource.FRAMEWORK -> R.string.approval_decision_source_framework
        }

    /**
     * 代码/命令: fixed code/command tools carry their source as a string argument
     * (doc 02 section 7.1: 源码/命令属于参数). Extracted from the canonical argument
     * object under the well-known keys; null when the tool takes no code/command.
     */
    fun codeOrCommand(arguments: JsonObject): String? {
        val code = stringArg(arguments, "code")
        if (!code.isNullOrBlank()) return code
        val command = stringArg(arguments, "command")
        return command.takeIf { !it.isNullOrBlank() }
    }

    /**
     * The code-execution section (doc 03 §5) for a CODE_EXECUTION tool: the FULL code, its
     * SHA-256 short digest, the input SOURCE + size (not the body), the execution domain
     * network boundary, and applied limits. Null for every other operation class and when
     * there is no code, script or argv to show. Pure/JVM-testable like the rest of the mapper.
     */
    @Suppress("ReturnCount") // one early-exit per source shape (QuickJS / PRoot-script / PRoot-argv)
    fun codeExecutionUi(
        descriptor: ToolDescriptor,
        arguments: JsonObject,
    ): CodeExecutionUi? {
        if (descriptor.operationClass != ToolOperationClass.CODE_EXECUTION) return null
        // QuickJS (doc 03 §5): the FULL code + its hash + input source + fixed §4.1 limits.
        stringArg(arguments, "code")?.takeIf { it.isNotBlank() }?.let { code ->
            val input = inputSource(arguments["input"])
            val limits = limitsLabel()
            return CodeExecutionUi(
                code = code,
                codeSha256Short = sha256Short(code),
                inputSourceRes = input.res,
                inputSourceArgs = input.args,
                limitsRes = limits.res,
                limitsArgs = limits.args,
                networkRes = quickJsNetwork(arguments),
            )
        }
        // PRoot (HXA-085, doc local-code-execution §6.5): the FULL explicit script
        // (审批 UI 必须展示完整 script) or the argv line, the deadline, and the fixed
        // execution boundary. ADR-RUNTIME-001 PRoot shares host network permissions;
        // tool schema versions do not determine the execution domain network boundary.
        val script = stringArg(arguments, "script")?.takeIf { it.isNotBlank() }
        val argv = (arguments["argv"] as? JsonArray)?.toString()
        val inputs = prootInputs(descriptor, arguments)
        val limits = prootLimitsLabel(descriptor, arguments)
        return when {
            script != null -> {
                CodeExecutionUi(
                    code = script,
                    codeSha256Short = sha256Short(script),
                    inputSourceRes = inputs.res,
                    inputSourceArgs = inputs.args,
                    limitsRes = limits.res,
                    limitsArgs = limits.args,
                    networkRes = ConversationR.string.approval_yes,
                )
            }

            argv != null -> {
                CodeExecutionUi(
                    code = argv,
                    codeSha256Short = sha256Short(argv),
                    inputSourceRes = inputs.res,
                    inputSourceArgs = inputs.args,
                    limitsRes = limits.res,
                    limitsArgs = limits.args,
                    networkRes = ConversationR.string.approval_yes,
                )
            }

            else -> {
                null
            }
        }
    }

    private fun absentEgressLabel(
        descriptor: ToolDescriptor,
        arguments: JsonObject,
    ): Int {
        if (descriptor.operationClass != ToolOperationClass.CODE_EXECUTION) return ApprovalCardUi.NO_EGRESS
        val canUseNetwork =
            when (descriptor.executionTarget) {
                ExecutionTargetType.LOCAL_PROOT -> true
                ExecutionTargetType.LOCAL_QUICKJS -> quickJsNetwork(arguments) != ConversationR.string.approval_no
                else -> false
            }
        return if (canUseNetwork) ConversationR.string.approval_egress_unspecified else ApprovalCardUi.NO_EGRESS
    }

    private fun quickJsNetwork(arguments: JsonObject): Int {
        val native = stringArg(arguments, "access") == "native"
        val bridge = arguments["toolBridge"] == JsonPrimitive(true)
        return when {
            native && bridge -> ConversationR.string.approval_network_native_bridge
            native -> ConversationR.string.approval_network_native
            bridge -> ConversationR.string.approval_network_isolated_bridge
            else -> ConversationR.string.approval_no
        }
    }

    private fun prootInputs(
        descriptor: ToolDescriptor,
        arguments: JsonObject,
    ): ApprovalLabel {
        val workspace = stringArg(arguments, "workspace")
        return if (descriptor.executionTarget == ExecutionTargetType.LOCAL_PROOT &&
            stringArg(arguments, "workspaceMode") != "snapshot" && workspace != null
        ) {
            ApprovalLabel(
                R.string.approval_input_proot_inplace,
                listOf(workspace, stringArg(arguments, "cwd").orEmpty().ifEmpty { "." }),
            )
        } else {
            filesSource(arguments["files"])
        }
    }

    /** The PRoot input-source line: the workspace REFERENCES copied in as the bounded
     * snapshot (no bodies) — a string-resource ID + arg (ADR-0008 first-version card).
     */
    private fun filesSource(files: JsonElement?): ApprovalLabel {
        val refs = (files as? JsonArray)?.map { (it as JsonPrimitive).content } ?: emptyList()
        return if (refs.isEmpty()) {
            ApprovalLabel(ApprovalCardUi.NO_INPUT)
        } else {
            ApprovalLabel(R.string.approval_input_proot_files, listOf(refs.size.toString()))
        }
    }

    /** The fixed PRoot limits line: the per-call deadline (default 60 s) + the output cap +
     * the structural offline boundary — a string-resource ID + arg.
     */
    private fun prootLimitsLabel(
        descriptor: ToolDescriptor,
        arguments: JsonObject,
    ): ApprovalLabel {
        val detached = descriptor.name.value == SessionToolEffectClassifier.LINUX_JOB_START
        val field = if (detached) "leaseSeconds" else "timeoutSeconds"
        val deadline =
            arguments[field]?.let { requireNotNull(ToolJsonNumbers.longOrNull(it)) }
                ?: if (detached) 300L else 60L
        return ApprovalLabel(R.string.approval_limits_proot, listOf(deadline.toString()))
    }

    /** The input-source line: an explicit "无输入" when absent, else the inline JSON size (not
     * body) — a string-resource ID + arg (HXA-069).
     */
    private fun inputSource(input: kotlinx.serialization.json.JsonElement?): ApprovalLabel =
        if (input == null) {
            ApprovalLabel(ApprovalCardUi.NO_INPUT)
        } else {
            ApprovalLabel(
                R.string.approval_input_inline_json,
                listOf(
                    CanonicalArgs
                        .canonicalize(input)
                        .toByteArray(StandardCharsets.UTF_8)
                        .size
                        .toString(),
                ),
            )
        }

    /** The fixed §4.1 limits the QuickJS backend applies (the model cannot change them) — a
     * string-resource ID + args (HXA-069).
     */
    fun limitsLabel(): ApprovalLabel {
        val l = JsExecutionLimits.DEFAULTS
        return ApprovalLabel(
            R.string.approval_limits_value,
            listOf(
                (l.timeoutMs / 1000L).toString(),
                (l.memoryBytes / (1024L * 1024L)).toString(),
                (l.maxOutputBytes / 1024L).toString(),
            ),
        )
    }

    private fun sha256Short(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun stringArg(
        arguments: JsonObject,
        key: String,
    ): String? = (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** 数据类别: the egress sensitivity when the call egresses, else the source-origin category
     * — a string-resource ID (HXA-069).
     */
    @Suppress("CyclomaticComplexMethod") // exhaustive labels for two closed policy enums
    fun categoryLabel(
        dataOrigin: DataOrigin,
        egressCategory: DataSensitivity?,
    ): Int =
        if (egressCategory != null) {
            when (egressCategory) {
                DataSensitivity.NORMAL -> R.string.approval_category_normal
                DataSensitivity.SENSITIVE -> R.string.approval_category_sensitive
                DataSensitivity.FORBIDDEN -> R.string.approval_category_forbidden
            }
        } else {
            when (dataOrigin) {
                DataOrigin.WORKSPACE -> R.string.approval_category_workspace
                DataOrigin.SAF -> R.string.approval_category_saf
                DataOrigin.ALL_FILES -> R.string.approval_category_all_files
                DataOrigin.BROWSER -> R.string.approval_category_browser
                DataOrigin.ACCESSIBILITY -> R.string.approval_category_accessibility
                DataOrigin.MCP -> R.string.approval_category_mcp
                DataOrigin.A2A -> R.string.approval_category_a2a
                DataOrigin.ROOT -> R.string.approval_category_root
                DataOrigin.LOCAL -> R.string.approval_category_local
                DataOrigin.NETWORK -> R.string.approval_category_network
            }
        }

    /**
     * 高敏出网规则的卡片行 (roadmap HXA-036: 高敏出网规则单独标为有界 Policy 规则): the
     * live rule that already satisfies the card's egress is shown as a BOUNDED rule — its
     * exact binding (target / origin / category / scope) and validity window — never as a
     * general approval credential (ADR-0012). Null when the call has no covered rule.
     * The display line is a string-resource ID + stable binding args (HXA-069).
     */
    fun boundedRuleUi(rule: HighSensitivityRule?): BoundedRuleUi? {
        if (rule == null) return null
        val target = rule.target
        val targetId =
            when (target) {
                is EgressTarget.Provider -> "provider:${target.id.value}"
                is EgressTarget.Mcp -> "mcp:${target.id.value}"
                is EgressTarget.A2a -> "a2a:${target.id.value}"
            }
        val windowEnd =
            rule.expiresAt
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        return BoundedRuleUi(
            targetId = targetId,
            origin = rule.origin.origin,
            categories = rule.dataCategory.name,
            scope = rule.scope.toScopeRef(),
            expiresAt = rule.expiresAt.toEpochMilli(),
            displayRes = R.string.approval_bounded_rule_display,
            displayArgs = listOf(rule.origin.origin, rule.dataCategory.name, rule.scope.toScopeRef(), windowEnd),
        )
    }

    /**
     * Builds the display card from the execution-path facts. The [arguments] are rendered
     * through [CanonicalArgs] — the SAME encoder the approval hash was computed over — so
     * what the user approves is byte-identical to what the binding hashes (doc 02
     * section 5.4: the full arguments, not truncated). Label fields are emitted as
     * string-resource IDs (+ args) for the UI to resolve (HXA-069); [scope] keeps the
     * STABLE scope ref (the UI localizes the "unscoped" ref).
     */
    @Suppress("LongParameterList") // one parameter per mandated display fact (roadmap HXA-036 field list)
    fun buildCard(
        approvalId: String,
        binding: ApprovalBinding,
        state: ApprovalCardState,
        descriptor: ToolDescriptor,
        arguments: JsonObject,
        profile: SafetyProfile,
        dataOrigin: DataOrigin,
        egressOrigin: String?,
        egressResidence: String?,
        egressCategory: DataSensitivity?,
        boundedRule: BoundedRuleUi?,
        confirmationDetail: String,
        terminalDetail: String?,
    ): ApprovalCardUi {
        val origin = descriptor.origin
        val source = sourceLabel(origin)
        val operationRes = operationLabel(descriptor.operationClass)
        return ApprovalCardUi(
            approvalId = approvalId,
            bindingHash = binding.hash,
            contractHash = descriptor.contractHash.hex,
            toolName = descriptor.name.value,
            sourceRef = origin.canonicalOf(),
            operationClass = descriptor.operationClass,
            state = state,
            sourceRes = source.res,
            sourceArgs = source.args,
            targetRes = targetLabel(descriptor.executionTarget, stringArg(arguments, "access") == "native"),
            scope = binding.scopeRef,
            arguments = CanonicalArgs.canonicalize(arguments),
            operationRes = operationRes,
            operationArgs = emptyList(),
            profile = profile,
            providerMcpId =
                providerMcpIdLabel(origin is ToolOrigin.McpOrigin, (origin as? ToolOrigin.McpOrigin)?.serverId),
            networkOrigin = egressOrigin,
            residence = egressResidence,
            dataCategoryRes = categoryLabel(dataOrigin, egressCategory),
            boundedRule = boundedRule,
            codeOrCommand = codeOrCommand(arguments),
            codeExecution = codeExecutionUi(descriptor, arguments),
            absentEgressRes = absentEgressLabel(descriptor, arguments),
            expectedImpact = expectedImpact(descriptor.description),
            verifierRes = VERIFIER_TEXT,
            confirmationDetail = confirmationDetail,
            terminalDetail = terminalDetail,
        )
    }
}
