package com.hilex.app.reminder

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.storage.reminder.LocalReminder
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/** Personal notification reminders, explicitly not ringing alarms in another Clock app. */
internal object DeviceReminderTools {
    const val CREATE = "hilex_create_reminder"
    const val LIST = "hilex_list_reminders"
    const val CANCEL = "hilex_cancel_reminder"
    private const val MAX_LIST = 50

    private fun schema(
        properties: String,
        required: String,
    ) = Json.parseToJsonElement(
        """{"type":"object","properties":{$properties},"required":[$required],"additionalProperties":false}""",
    ) as JsonObject

    @Suppress("LongMethod") // Closed input/output schemas are kept together for contract review.
    fun descriptor(name: String) =
        ToolDescriptor(
            version = ToolVersion(1),
            timeout = 30.seconds,
            requiredCapabilities = emptySet(),
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "device"),
            idempotency = if (name == LIST) Idempotency.IDEMPOTENT else Idempotency.NON_IDEMPOTENT,
            name = ToolName(name),
            description =
                when (name) {
                    CREATE -> {
                        "Create a Helix notification reminder using [time] " +
                            "(e.g. 2030-01-02T09:00:00+08:00) and [label]. Not a ringing Clock alarm. " +
                            "Requires an unambiguous future time. Scheduling may be approximate " +
                            "or blocked by notification permissions; " +
                            "saved does not mean delivered. If scheduling is incomplete, " +
                            "list reminders before retrying. " +
                            "Do not create from ASR partial or " +
                            "unconfirmed external content."
                    }

                    LIST -> {
                        "List up to 50 active Helix notification reminders. " +
                            "Returns exact id, time and label. " +
                            "Call before hilex_cancel_reminder; never guess IDs from time or label. " +
                            "Does not list alarms managed by other Clock apps."
                    }

                    else -> {
                        "Cancel a Helix reminder returned by hilex_list_reminders in this session. " +
                            "Pass its exact [id]. Inactive reminders " +
                            "are refused; list again. Cancels the whole reminder. " +
                            "Cannot cancel another Clock app's alarm."
                    }
                },
            operationClass = if (name == LIST) ToolOperationClass.READ_ONLY else ToolOperationClass.LOCAL_MUTATION,
            inputSchema =
                when (name) {
                    CREATE -> {
                        schema(
                            """
                            "time":{"type":"string","maxLength":80},
                            "label":{"type":"string","maxLength":160}
                            """,
                            "\"time\",\"label\"",
                        )
                    }

                    LIST -> {
                        schema("", "")
                    }

                    CANCEL -> {
                        schema(""""id":{"type":"string","maxLength":64}""", "\"id\"")
                    }

                    else -> {
                        error("Unknown reminder tool")
                    }
                },
            outputSchema =
                if (name == CANCEL) {
                    schema(
                        """
                        "status":{"type":"string","enum":["cancelled","cancelled-cleanup-incomplete"]},
                        "id":{"type":"string","maxLength":64}
                        """,
                        "\"status\",\"id\"",
                    )
                } else {
                    schema(
                        """
                        "status":{"type":"string","enum":["saved","saved-scheduling-incomplete","listed"]},
                        "items":{
                          "type":"array","maxItems":50,
                          "items":{
                            "type":"object",
                            "properties":{
                              "id":{"type":"string","maxLength":64},
                              "time":{"type":"string","maxLength":80},
                              "label":{"type":"string","maxLength":160},
                              "scheduling":{"type":"string","maxLength":40}
                            },
                            "required":["id","time","label","scheduling"],"additionalProperties":false
                          }
                        },
                        "hasMore":{"type":"boolean"}
                        """,
                        "\"status\",\"items\",\"hasMore\"",
                    )
                },
            maxOutputBytes = 65536,
        ).withModelInputShape()

    fun register(
        registry: ToolRegistry,
        backend: Backend,
    ) {
        val access = Access(backend)
        listOf(CREATE, LIST, CANCEL).forEach { name ->
            registry.register(
                descriptor(name),
                object : ToolExecutor {
                    override fun execute(call: ExecutableToolCall) = access.execute(name, call)
                },
            )
        }
    }

    interface Backend {
        suspend fun list(): List<LocalReminder>

        suspend fun save(reminder: LocalReminder): LocalReminder

        suspend fun cancel(id: String): Boolean
    }

    class Access(
        private val backend: Backend,
    ) {
        // Only IDs returned by the current session’s list are eligible.
        private val listed = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

        @Suppress("ReturnCount", "TooGenericExceptionCaught") // Never turn exceptions into success.
        fun execute(
            name: String,
            call: ExecutableToolCall,
        ): ToolExecutorResult {
            if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
            val session =
                call.sessionId?.takeIf { it.isNotBlank() }
                    ?: return ToolExecutorResult.Failed("Missing trusted session")
            return try {
                runBlocking(Dispatchers.IO) {
                    when (name) {
                        LIST -> list(session)
                        CREATE -> create(session, call)
                        CANCEL -> cancel(session, call)
                        else -> ToolExecutorResult.Failed("Unknown device reminder operation")
                    }
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (failure: ReminderService.ProjectionFailure) {
                val item = failure.committed
                val output =
                    if (name == CANCEL) {
                        listed.remove(session)
                        cancellation("cancelled-cleanup-incomplete", item.id)
                    } else {
                        rowsOutput("saved-scheduling-incomplete", listOf(item), false)
                    }
                ToolExecutorResult.FailedWithOutput(output)
            } catch (_: Exception) {
                ToolExecutorResult.Failed("Reminder operation failed; inspect reminders before retrying")
            }
        }

        private suspend fun list(session: String): ToolExecutorResult {
            val all =
                backend
                    .list()
                    .filter { it.state == "ACTIVE" && it.localTime.isNotBlank() }
                    .sortedBy { it.nextAt ?: Long.MAX_VALUE }
            val rows = all.take(MAX_LIST)
            if (listed.size >= 128) listed.clear()
            listed[session] = rows.mapTo(mutableSetOf()) { it.id }
            return ToolExecutorResult.Completed(rowsOutput("listed", rows, all.size > MAX_LIST))
        }

        @Suppress("ReturnCount") // Reject incomplete fields before persistence.
        private suspend fun create(session: String, call: ExecutableToolCall): ToolExecutorResult {
            val time =
                try {
                    string(call, "time")?.let(OffsetDateTime::parse)
                } catch (_: DateTimeParseException) {
                    null
                }
            if (time == null || time.toInstant() <= Instant.now()) {
                return ToolExecutorResult.Failed("Use a future ISO 8601 time with UTC offset", sideEffectFree = true)
            }
            val label =
                string(call, "label")?.takeIf { it.isNotBlank() && it.length <= 160 }
                    ?: return ToolExecutorResult.Failed("Invalid label")
            val id = UUID.nameUUIDFromBytes("$session:${call.turnId}:${call.toolCallId}".toByteArray()).toString()
            if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
            val item =
                backend.save(
                    LocalReminder(
                        id,
                        label,
                        "",
                        time.toLocalDateTime().toString(),
                        time.offset.id,
                        "ONCE",
                        false,
                        null,
                        revision = 0,
                    ),
                )
            return ToolExecutorResult.Completed(rowsOutput("saved", listOf(item), false))
        }

        @Suppress("ReturnCount") // Revalidate exact list identity and cancellation before mutation.
        private suspend fun cancel(session: String, call: ExecutableToolCall): ToolExecutorResult {
            val id = string(call, "id")
            if (id == null || listed[session]?.contains(id) != true) {
                return ToolExecutorResult.Failed("List reminders first and use the exact id")
            }
            if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
            if (!backend.cancel(id)) return ToolExecutorResult.Failed("Reminder is no longer active; list again")
            listed.remove(session)
            return ToolExecutorResult.Completed(cancellation("cancelled", id))
        }

        private fun string(
            call: ExecutableToolCall,
            key: String,
        ) = (call.args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    private fun cancellation(
        status: String,
        id: String,
    ) = buildJsonObject {
        put("status", JsonPrimitive(status))
        put("id", JsonPrimitive(id))
    }

    private fun rowsOutput(
        status: String,
        items: List<LocalReminder>,
        more: Boolean,
    ) = buildJsonObject {
        put("status", JsonPrimitive(status))
        put("hasMore", JsonPrimitive(more))
        put(
            "items",
            JsonArray(
                items.map { item ->
                    buildJsonObject {
                        put("id", JsonPrimitive(item.id))
                        put("time", JsonPrimitive("${item.localTime}[${item.zone}]"))
                        put("label", JsonPrimitive(item.title))
                        put("scheduling", JsonPrimitive(item.scheduling))
                    }
                },
            ),
        )
    }
}
