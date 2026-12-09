package com.hilex.app.proot

import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolJsonNumbers
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.seconds

/** Contracts are defined here; register only with the complete launch/accounting/collection host. */
internal object DetachedJobTools {
    const val STATUS = "code_linux_job_status"
    const val CANCEL = "code_linux_job_cancel"
    const val COLLECT = "code_linux_job_collect"
    const val AWAIT = "jobs_await"
    const val MAX_STREAM_CHARACTERS = 4096
    const val COLLECTION_OUTPUT_BYTES = 512L * 1024L
    private val resultSchema = buildJsonObject { put("type", "object") }

    const val BACKGROUND = "run_in_background"
    val companions = setOf(STATUS, CANCEL, COLLECT, AWAIT).map(::ToolName).toSet()

    val launchProperties =
        buildMap {
            put(
                BACKGROUND,
                buildJsonObject {
                    put("type", "boolean")
                    put("description", "True launches a detached Job; omitted or false runs synchronously.")
                },
            )
            this["waitMode"] =
                buildJsonObject {
                    put("type", "string")
                    put(
                        "enum",
                        buildJsonArray {
                            add(JsonPrimitive("BACKGROUND"))
                            add(JsonPrimitive("AUTO"))
                        },
                    )
                    put(
                        "description",
                        "Background only. BACKGROUND returns acceptance. AUTO waits briefly for the same Job, " +
                            "then returns its result or original handle; never extends its lease.",
                    )
                }
            this["waitMillis"] =
                buildJsonObject {
                    put("type", "integer")
                    put("minimum", 250)
                    put("maximum", 15_000)
                    put(
                        "description",
                        "AUTO wait window only, default 10000ms; independent of the original execution lease.",
                    )
                }
            this["leaseSeconds"] =
                buildJsonObject {
                    put("type", "integer")
                    put("minimum", 1)
                    put("maximum", 1_800)
                    put(
                        "description",
                        "Background only. Non-renewable lease: default 300s, max 1800s; other budgets may shorten it.",
                    )
                }
        }

    fun control(stop: Boolean): ToolDescriptor =
        LinuxRunTool
            .foregroundDescriptor()
            .copy(
                name = ToolName(if (stop) CANCEL else STATUS),
                version = ToolVersion(1),
                description =
                    if (stop) {
                        "Cancel this session's original Job; its terminal result still needs settlement."
                    } else {
                        "Read this session's original Job state without replaying, renewing or importing results."
                    },
                inputSchema =
                    buildJsonObject {
                        put("type", "object")
                        put(
                            "properties",
                            buildJsonObject {
                                put(
                                    "originalCallId",
                                    buildJsonObject {
                                        put("type", "string")
                                        put("description", "Original call ID returned by the background launch.")
                                        put("minLength", 1)
                                        put("maxLength", 128)
                                    },
                                )
                            },
                        )
                        put("required", buildJsonArray { add(JsonPrimitive("originalCallId")) })
                        put("additionalProperties", false)
                    },
                outputSchema = resultSchema,
                operationClass = if (stop) ToolOperationClass.LOCAL_MUTATION else ToolOperationClass.READ_ONLY,
                timeout = 30.seconds,
                maxOutputBytes = 4_096,
                idempotency = Idempotency.IDEMPOTENT,
                discoveryCompanions = companions,
            ).withModelInputShape(fieldDescriptions = true)

    fun await(): ToolDescriptor =
        control(false)
            .copy(
                name = ToolName(AWAIT),
                discovery = ToolDiscoveryHints(category = "jobs"),
                discoveryCompanions = emptySet(),
                description =
                    "Wait up to 15 seconds for ANY or ALL original job handles in this session. " +
                        "Waiting does not restart, cancel, renew or collect jobs. Check reason and settlementPending.",
                inputSchema =
                    kotlinx.serialization.json.Json
                        .parseToJsonElement(
                            """{
              "type":"object","properties":{
                "handles":{"type":"array","minItems":1,"maxItems":8,
                  "items":{"type":"string","minLength":1,"maxLength":128}},
                "condition":{"type":"string","description":"Wait for ANY or ALL handles.","enum":["ANY","ALL"]}},
              "required":["handles"],"additionalProperties":false
            }""",
                        ).jsonObject,
                maxOutputBytes = 16_384,
            ).withModelInputShape(fieldDescriptions = true)

    fun collect(): ToolDescriptor =
        control(true).copy(
            name = ToolName(COLLECT),
            version = ToolVersion(1),
            description =
                "Collect and settle this session's original terminal Job. " +
                    "Returns verified stdout/stderr, each bounded to 4096 characters, with " +
                    "streamsAvailable/streamsTruncated. No output files means no artifactDirectory. " +
                    "Retry collection after a collection failure; never restart the command.",
            maxOutputBytes = COLLECTION_OUTPUT_BYTES,
            timeout = 120.seconds,
        )

    fun parsed(call: ExecutableToolCall): LinuxRunTool.ParsedResult {
        optionError(call.args)?.let { return LinuxRunTool.ParsedResult.ParseFailure(it) }
        val args = call.args.toMutableMap()
        args.remove(BACKGROUND)
        args.remove("waitMode")
        args.remove("waitMillis")
        args.remove("leaseSeconds")?.let { args["timeoutSeconds"] = it }
        return when (
            val parsed =
                LinuxRunTool.parsed(
                    call.copy(args = JsonObject(args)),
                    300,
                    1_800,
                    clampToCallDeadline = false,
                )
        ) {
            is LinuxRunTool.ParsedResult.Ok -> {
                parsed.copy(call = parsed.call.copy(runInBackground = true))
            }

            is LinuxRunTool.ParsedResult.ParseFailure -> {
                parsed.copy(
                    detail = parsed.detail.replace("timeoutSeconds", "leaseSeconds"),
                )
            }
        }
    }

    private fun optionError(args: JsonObject): String? {
        val mode = args["waitMode"]
        val waitMillis = ToolJsonNumbers.longOrNull(args["waitMillis"]) ?: 0L
        return when {
            args[BACKGROUND] != JsonPrimitive(true) -> {
                "Background bash requires run_in_background=true"
            }

            "timeoutSeconds" in args -> {
                "Background bash uses leaseSeconds, not timeoutSeconds"
            }

            mode != null && mode !in listOf(JsonPrimitive("AUTO"), JsonPrimitive("BACKGROUND")) -> {
                "invalid `waitMode`: expected BACKGROUND or AUTO"
            }

            "waitMillis" in args && (mode != JsonPrimitive("AUTO") || waitMillis !in 250L..15_000L) -> {
                "invalid `waitMillis`: only for AUTO, must be 250..15000ms"
            }

            else -> {
                null
            }
        }
    }
}
