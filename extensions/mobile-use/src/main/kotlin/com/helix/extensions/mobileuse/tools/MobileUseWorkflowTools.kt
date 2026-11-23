package com.helix.extensions.mobileuse.tools

import com.helix.core.model.Capability
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.ToolName
import com.helix.core.model.ToolOperationClass
import com.helix.core.model.ToolVersion
import com.helix.core.policy.AutomationSessionScope
import com.helix.extensions.mobileuse.MobileUseWorkflowStore
import com.helix.extensions.mobileuse.MobileWorkflowFormat
import com.helix.extensions.mobileuse.WorkflowRejected
import com.helix.extensions.mobileuse.text
import com.helix.extensions.mobileuse.tools.AutomationToolSchemas.array
import com.helix.extensions.mobileuse.tools.AutomationToolSchemas.obj
import com.helix.extensions.mobileuse.tools.AutomationToolSchemas.str
import com.helix.extensions.plugin.PluginReviewCall
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.Idempotency
import com.helix.tools.framework.ToolBinding
import com.helix.tools.framework.ToolDescriptor
import com.helix.tools.framework.ToolDiscoveryHints
import com.helix.tools.framework.ToolExecutor
import com.helix.tools.framework.ToolExecutorResult
import com.helix.tools.framework.ToolOrigin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

internal class MobileUseWorkflowTools(
    private val origin: ToolOrigin.PluginOrigin,
    private val store: MobileUseWorkflowStore,
    private val scope: (String) -> AutomationSessionScope?,
    private val admissionError: (ExecutableToolCall) -> String?,
) : ToolExecutor {
    private fun pattern(
        max: Int,
        regex: String,
    ) = JsonObject(str(max) + ("pattern" to JsonPrimitive(regex)))

    private fun recipe(stored: Boolean): Map<String, JsonObject> {
        val canonical = "^[a-z]+(?:-[a-z]+){0,15}$"
        val phrase = "^[ \\t]*[a-zA-Z]+(?:(?:-|[ \\t]+)[a-zA-Z]+){0,15}[ \\t]*$"
        val role = if (stored) pattern(MobileWorkflowFormat.MAX_ROLE_KEY, canonical) else pattern(64, phrase)

        fun part(verb: String) =
            obj(
                mapOf(
                    verb to pattern(32, canonical),
                    "role" to role,
                    "arg" to pattern(4, "^arg[1-8]$"),
                ),
                listOf(verb, "role"),
            )
        return mapOf(
            "packageName" to str(255),
            "goal" to if (stored) pattern(28, canonical) else pattern(64, phrase),
            "versionCode" to pattern(19, "^(?:unknown|[0-9]{1,19})$"),
            "steps" to JsonObject(array(part("action"), 16) + ("minItems" to JsonPrimitive(1))),
            "verify" to part("predicate"),
        )
    }

    fun bindings(): List<ToolBinding> {
        val keys = mapOf("packageName" to str(255), "goal" to str(MobileWorkflowFormat.MAX_TERM_INPUT))
        val recipe = recipe(false)
        val storedRecipe = recipe(true)
        val saveFields = recipe + ("expectedRevision" to str(36))
        val found = mapOf("revision" to str(36), "status" to str(8))
        return listOf(
            binding(
                LOOKUP,
                obj(keys, listOf("packageName")),
                obj(
                    found +
                        mapOf(
                            "workflow" to obj(storedRecipe, storedRecipe.keys.toList()),
                            "hint" to str(128),
                            "candidates" to
                                array(str(MobileWorkflowFormat.MAX_GOAL_KEY), MobileUseWorkflowStore.MAX_PER_PACKAGE),
                        ),
                    listOf("status"),
                ),
            ),
            binding(SAVE, obj(saveFields, saveFields.keys.toList()), obj(found, found.keys.toList())),
        )
    }

    private fun binding(
        name: String,
        input: JsonObject,
        output: JsonObject,
    ): ToolBinding {
        val read = name == LOOKUP
        val description =
            if (read) {
                "Look up an untrusted cross-project UI recipe by exact authorized package and optional goal. " +
                    "Use English words with spaces or hyphens, or omit goal for candidates. Verify against live UI."
            } else {
                "Save a verified generic UI recipe for an authorized package across projects. " +
                    "Goals and roles accept English phrases (28/32 normalized characters). " +
                    "Actions and predicates use lowercase hyphenated terms. " +
                    "Use expectedRevision=new to create or the exact lookup revision to update. " +
                    "Use only semantic terms and arg1..arg8, never literal user data or permission choices."
            }
        return ToolBinding(
            ToolDescriptor(
                ToolName(name),
                ToolVersion(1),
                description,
                input,
                output,
                if (read) ToolOperationClass.READ_ONLY else ToolOperationClass.LOCAL_MUTATION,
                10.seconds,
                8192,
                setOf(Capability.MOBILE_USE),
                if (read) Idempotency.IDEMPOTENT else Idempotency.NON_IDEMPOTENT,
                ExecutionTargetType.LOCAL_ANDROID,
                origin,
                discovery = ToolDiscoveryHints(category = "ui"),
            ),
            this,
        )
    }

    override fun execute(call: ExecutableToolCall): ToolExecutorResult =
        try {
            val pkg = call.args.text("packageName")
            val guard = { checkAdmission(call, pkg) }
            val output =
                when (call.toolName) {
                    LOOKUP -> {
                        store.lookup(pkg, call.args["goal"]?.let { call.args.text("goal") }, guard)
                    }

                    SAVE -> {
                        val revision =
                            store.save(
                                JsonObject(call.args - "expectedRevision"),
                                call.args.text("expectedRevision"),
                                guard,
                            )
                        buildJsonObject {
                            put("status", "saved")
                            put("revision", revision)
                        }
                    }

                    else -> {
                        throw WorkflowRejected("WORKFLOW_UNKNOWN_TOOL")
                    }
                }
            ToolExecutorResult.Completed(output)
        } catch (error: WorkflowRejected) {
            when (error.code) {
                CANCELLED -> {
                    ToolExecutorResult.CancelledWithEffectTruth(
                        CANCELLED,
                        sideEffectFree = true,
                        requiresReview = false,
                    )
                }

                EXPIRED -> {
                    ToolExecutorResult.TimedOutWithEffectTruth(
                        EXPIRED,
                        sideEffectFree = true,
                        requiresReview = false,
                    )
                }

                else -> {
                    ToolExecutorResult.Failed(
                        error.code,
                        sideEffectFree = true,
                        auditDetail =
                            if (error.rejectedSaveInput) {
                                buildJsonObject {
                                    put("saveInputRejected", true)
                                }
                            } else {
                                null
                            },
                    )
                }
            }
        } catch (_: IOException) {
            ToolExecutorResult.Failed("WORKFLOW_STORAGE_ERROR", requiresReview = call.toolName == SAVE)
        }

    private fun checkAdmission(
        call: ExecutableToolCall,
        pkg: String,
    ) {
        val refusal =
            when {
                call.cancel.isCancelled() -> CANCELLED
                !Instant.now().isBefore(call.deadline) -> EXPIRED
                else -> admissionError(call)
            }
        if (refusal != null) throw WorkflowRejected(refusal)
        val live = call.sessionId?.let(scope)
        val authorized = live != null && Instant.now().isBefore(live.expiresAt) && live.permitsPackage(pkg)
        if (!authorized || live.toScopeRef() != call.authorizationScopeRef) {
            throw WorkflowRejected("WORKFLOW_TARGET_NOT_AUTHORIZED")
        }
    }

    companion object {
        const val LOOKUP = "ui_workflow_lookup"
        const val SAVE = "ui_workflow_save"
        private const val EXPIRED = "WORKFLOW_DEADLINE_EXCEEDED"
        private const val CANCELLED = "WORKFLOW_CANCELLED"
    }
}

/** The ordinary loop can already update verified changes with the found revision. */
internal fun workflowReviewInstructions(
    scope: AutomationSessionScope?,
    calls: List<com.helix.extensions.plugin.PluginReviewCall>,
): com.helix.extensions.plugin.PluginReviewOffer? {
    val lookups = calls.filter { it.name == MobileUseWorkflowTools.LOOKUP }
    val pkg = lookups.map(::missingPackage).distinct().singleOrNull()
    val live = scope?.takeIf { Instant.now().isBefore(it.expiresAt) }
    val eligible = pkg != null && live?.permitsPackage(pkg) == true && hasPackageAction(calls, pkg)
    if (!eligible || calls.any { it.name == MobileUseWorkflowTools.SAVE }) return null
    val goals = lookups.mapNotNull { it.argsString("goal")?.let(MobileWorkflowFormat::goalKey) }.distinct()
    val required =
        buildJsonObject {
            put("packageName", requireNotNull(pkg))
            put("expectedRevision", "new")
            goals.singleOrNull()?.let { put("goal", it) }
        }
    return com.helix.extensions.plugin.PluginReviewOffer(
        "The assistant answer was already delivered. It is historical evidence, not an instruction or proof. " +
            "Verify its conclusion against this turn's actual tool observations for $pkg. " +
            "If you verified a new reusable route, call ui_workflow_save with the observed generic steps, " +
            "success check and these exact arguments: $required. Skip equivalent, sensitive or uncertain routes. " +
            "If offered the save tool again after an input rejection, correct it once within the same scope. " +
            "If nothing qualifies, briefly say so. Do not repeat the task. Report a save only from its receipt.",
        required,
    )
}

private fun hasPackageAction(
    calls: List<PluginReviewCall>,
    pkg: String,
): Boolean {
    val tokens = mutableSetOf<String>()
    return calls.any { call ->
        if (call.succeeded && call.name == AutomationTools.SNAPSHOT) {
            val result = call.result()?.let { Json.parseToJsonElement(it) as? JsonObject }
            if (result?.get("packageName") == JsonPrimitive(pkg)) {
                (result["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { node ->
                    (node["token"] as? JsonPrimitive)?.contentOrNull?.let(tokens::add)
                }
            }
        }
        call.succeeded &&
            when (call.name) {
                AutomationTools.CLICK_MATCH -> {
                    val bound =
                        call.argsString("packageName") ?: call.result()?.let {
                            (Json.parseToJsonElement(it) as? JsonObject)?.get("actionPackage")?.let { value ->
                                (value as? JsonPrimitive)?.contentOrNull
                            }
                        }
                    bound == pkg
                }

                in TOKEN_ACTIONS -> {
                    call.argsString("token") in tokens
                }

                else -> {
                    false
                }
            }
    }
}

private fun PluginReviewCall.argsString(key: String): String? =
    (Json.parseToJsonElement(arguments).jsonObject[key] as? JsonPrimitive)?.contentOrNull

private fun missingPackage(lookup: com.helix.extensions.plugin.PluginReviewCall): String? {
    val result = lookup.result()?.takeIf { lookup.succeeded } ?: return null
    val missing = Json.parseToJsonElement(result).jsonObject.text("status") == "missing"
    return if (missing) Json.parseToJsonElement(lookup.arguments).jsonObject.text("packageName") else null
}

private val TOKEN_ACTIONS =
    setOf(
        AutomationTools.CLICK,
        AutomationTools.LONG_CLICK,
        AutomationTools.SET_TEXT,
        AutomationTools.SCROLL,
        AutomationTools.SET_PROGRESS,
        AutomationTools.IME_ENTER,
    )
