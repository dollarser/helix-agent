package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.AutomationTermination
import com.hilex.extensions.mobileuse.automation.AUTOMATION_MAX_SET_TEXT
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

internal object AutomationFieldActions {
    fun execute(
        name: String,
        port: AutomationToolPort,
        call: ExecutableToolCall,
    ): ToolExecutorResult {
        val dispatch = prepareDispatch(name, port, call)
        AutomationTermination
            .beforeDispatch(
                call,
                AutomationTermination.mutation,
                admitMutation = true,
            )?.let { return it }
        val result =
            try {
                dispatch()
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
            }
        return outcome(result, call)
    }

    private fun prepareDispatch(
        name: String,
        port: AutomationToolPort,
        call: ExecutableToolCall,
    ): () -> AutomationActionResult {
        val args = call.args
        return if (name == AutomationTools.TYPE) {
            require(args.keys == setOf("text")) { "INVALID_ARGUMENT" }
            val text = string(args, "text")
            val send: () -> AutomationActionResult = { port.typeText(text) }
            send
        } else {
            val hasValue = name != AutomationTools.IME_ACTION
            val allowed = if (hasValue) setOf("target", "after", "value") else setOf("target", "after")
            require(
                allowed.containsAll(args.keys) && ("after" !in args || args["after"] in afterValues),
            ) { "INVALID_ARGUMENT" }
            val token = resolve(port, call)
            val request =
                when (name) {
                    AutomationTools.IME_ACTION -> {
                        AutomationNodeActionRequest(AutomationNodeAction.IME_ENTER, token)
                    }

                    AutomationTools.SET_TEXT -> {
                        AutomationNodeActionRequest(
                            AutomationNodeAction.SET_TEXT,
                            token,
                            text = string(args, "value"),
                        )
                    }

                    else -> {
                        val number = (args["value"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
                        require(number != null && number.isFinite()) { "INVALID_ARGUMENT" }
                        AutomationNodeActionRequest(AutomationNodeAction.SET_PROGRESS, token, progress = number)
                    }
                }
            val send: () -> AutomationActionResult = { port.nodeAction(request) }
            send
        }
    }

    private fun outcome(
        result: AutomationActionResult,
        call: ExecutableToolCall,
    ): ToolExecutorResult {
        return when (result.status) {
            AutomationActionStatus.TOKEN_UNKNOWN, AutomationActionStatus.STALE_TOKEN -> {
                val fromSelector = (call.args["target"] as? JsonObject)?.containsKey("selector") == true
                val code = if (fromSelector) "TARGET_CHANGED" else "STALE_REF"
                ToolExecutorResult.Failed(
                    "$code: observe the target again; no input dispatched",
                    sideEffectFree = true,
                )
            }

            AutomationActionStatus.ACTION_OUTCOME_UNKNOWN -> {
                val outcome = result.toToolOutcome() as ToolExecutorResult.Failed
                outcome.copy(detail = "OUTCOME_UNKNOWN:" + outcome.detail.substringAfter(':'))
            }

            else -> {
                val output = result.toToolOutcome()
                if (output !is ToolExecutorResult.Completed) return output
                val fields = (output.output as JsonObject).toMutableMap()
                result.valueMatches?.let { fields["valueMatches"] = JsonPrimitive(it) }
                result.observedRange?.let {
                    fields["observedValue"] = JsonPrimitive(it.current)
                    fields["min"] = JsonPrimitive(it.min)
                    fields["max"] = JsonPrimitive(it.max)
                }
                output.withActionOutput(JsonObject(fields))
            }
        }
    }

    private fun resolve(
        port: AutomationToolPort,
        call: ExecutableToolCall,
    ): String {
        val target = call.args["target"] as? JsonObject
        require(target != null && target.size == 1) { "INVALID_TARGET" }
        if ("ref" in target) {
            val ref = (target["ref"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val binding = AutomationNodeRefs.resolve(call, requireNotNull(ref) { "INVALID_TARGET" })
            require(!binding.offscreen) { "TARGET_OFFSCREEN" }
            return binding.token
        }
        val query =
            AutomationSelectors.parse(
                requireNotNull(target["selector"] as? JsonObject) { "INVALID_TARGET" },
                call,
            )
        val read = port.snapshot()
        val snapshot = requireNotNull(read.snapshot) { read.status.name }
        require(
            read.status == com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus.SUCCESS,
        ) { read.status.name }
        require(read.pauseReason == null) { "SESSION_PAUSED" }
        val matches = query.matches(snapshot)
        require(matches.size <= 1) { "AMBIGUOUS_TARGET" }
        require(!snapshot.truncated) { "INCOMPLETE_OBSERVATION" }
        val match = requireNotNull(matches.singleOrNull()) { "NO_MATCH" }
        require(!automationNodeOffscreen(match)) { "TARGET_OFFSCREEN" }
        return match.token
    }

    private fun string(
        args: JsonObject,
        key: String,
    ): String =
        requireNotNull(
            (args[key] as? JsonPrimitive)
                ?.takeIf {
                    it.isString &&
                        it.content.length <= AUTOMATION_MAX_SET_TEXT
                }?.content,
        ) { "INVALID_ARGUMENT" }

    private val afterValues = setOf(JsonPrimitive("none"), JsonPrimitive("snapshot"))
}
