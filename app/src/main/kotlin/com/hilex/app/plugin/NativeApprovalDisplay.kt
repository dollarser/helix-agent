package com.hilex.app.plugin

import android.content.Context
import com.hilex.extensions.plugin.PluginTaskApproval
import com.hilex.feature.conversation.presentation.ApprovalCardUi
import com.hilex.feature.conversation.presentation.ToolPurpose
import com.hilex.feature.conversation.presentation.approvalProfileLabel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.hilex.feature.conversation.R as ConversationR

/** The same immutable request-time card facts as chat, localized for trusted native surfaces. */
internal object NativeApprovalDisplay {
    @Suppress("SpreadOperator") // Android's localized format resources require the complete argument array.
    fun map(
        context: Context,
        card: ApprovalCardUi,
    ): PluginTaskApproval {
        fun label(
            res: Int,
            args: List<String> = emptyList(),
        ) = context.getString(res, *args.toTypedArray())

        val target = concreteTarget(card)
        val details = details(context, card, target)
        return PluginTaskApproval(
            card.approvalId,
            label(ToolPurpose.actionRes(card.toolName, card.arguments)),
            listOfNotNull(
                label(card.operationRes, card.operationArgs.map { label(it) }),
                card.imageRecipientLabel?.let {
                    context.getString(
                        ConversationR.string.approval_send_image_snapshot,
                        it,
                    )
                },
                card.expectedImpact.takeIf { it.isNotBlank() }?.let {
                    context.getString(
                        ConversationR.string.approval_field_line,
                        label(ConversationR.string.approval_expected_impact),
                        it,
                    )
                },
            ).joinToString("\n"),
            details,
            card.networkOrigin ?: target ?: label(card.targetRes),
        )
    }

    /** Only known identity fields, never commands, entered text, URL queries or a generic JSON fallback. */
    internal fun concreteTarget(card: ApprovalCardUi): String? {
        val args = Json.parseToJsonElement(card.arguments) as? JsonObject
        if (card.toolName == "documents_html_to_pdf" && args != null && "filename" !in args) return "scope:app:output/"
        return concreteTargetField(card.toolName, args)
    }

    private fun concreteTargetField(
        toolName: String,
        args: JsonObject?,
    ): String? {
        val field =
            when (toolName) {
                "mobile_launch", "mobile_apps" -> "package"
                "read", "write", "edit", "view_image" -> "path"
                "documents_edit" -> ToolPurpose.officeEditTargetField(args)
                "documents_html_to_pdf" -> "filename"
                else -> null
            } ?: return null
        val target = (args?.get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content
        return target?.takeIf { safeTarget(it, field) }?.let {
            if (toolName == "documents_edit" && field == "filename") "scope:app:output/$it" else it
        }
    }

    private fun safeTarget(
        target: String,
        field: String,
    ): Boolean =
        target.isNotBlank() &&
            target.none { ch -> Character.isISOControl(ch) || Character.getType(ch) == Character.FORMAT.toInt() } &&
            if (field ==
                "packageName"
            ) {
                PACKAGE_NAME.matches(target)
            } else {
                "://" !in target && '?' !in target && '#' !in target
            }

    private val PACKAGE_NAME = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+")

    @Suppress("SpreadOperator")
    private fun details(
        context: Context,
        card: ApprovalCardUi,
        target: String?,
    ): String {
        fun label(
            res: Int,
            args: List<String> = emptyList(),
        ) = context.getString(res, *args.toTypedArray())

        fun line(
            res: Int,
            value: String,
        ) = context.getString(ConversationR.string.approval_field_line, label(res), value)
        return listOfNotNull(
            line(ConversationR.string.approval_source, label(card.sourceRes, card.sourceArgs)),
            line(ConversationR.string.approval_target, listOfNotNull(label(card.targetRes), target).joinToString("\n")),
            line(
                ConversationR.string.approval_scope,
                if (card.scope ==
                    "unscoped"
                ) {
                    label(ConversationR.string.approval_scope_unscoped)
                } else {
                    card.scope
                },
            ),
            line(
                ConversationR.string.approval_operation,
                label(card.operationRes, card.operationArgs.map { label(it) }),
            ),
            line(ConversationR.string.approval_profile_label, label(approvalProfileLabel(card.profile))),
            line(
                ConversationR.string.approval_provider_label,
                card.providerMcpId ?: label(ConversationR.string.approval_builtin_no_provider_mcp),
            ),
            line(ConversationR.string.approval_network_origin, card.networkOrigin ?: label(card.absentEgressRes)),
            line(ConversationR.string.approval_data_residence, card.residence ?: label(card.absentEgressRes)),
            line(ConversationR.string.approval_data_category, label(card.dataCategoryRes)),
            card.boundedRule?.let {
                label(
                    ConversationR.string.approval_bounded_rule,
                    listOf(label(it.displayRes, it.displayArgs)),
                )
            },
            line(ConversationR.string.approval_arguments, card.arguments),
            card.codeExecution?.let {
                listOf(
                    line(ConversationR.string.approval_code_sha256, it.codeSha256Short),
                    line(ConversationR.string.approval_input_source, label(it.inputSourceRes, it.inputSourceArgs)),
                    line(ConversationR.string.approval_execution_limits, label(it.limitsRes, it.limitsArgs)),
                    line(
                        ConversationR.string.approval_online,
                        label(it.networkRes),
                    ),
                    line(ConversationR.string.approval_code_command, it.code),
                ).joinToString("\n")
            },
            line(ConversationR.string.approval_verifier, label(card.verifierRes)),
            label(ConversationR.string.approval_no_permanent_allow),
            card.confirmationDetail,
            card.expectedImpact,
        ).joinToString("\n")
    }
}
