package com.hilex.app.tool

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDeadlineEffects
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/** Closed native navigation requests, never arbitrary routes, credentials or settings changes. */
internal object DevicePageTool {
    const val NAME = "hilex_open_page"
    val routes =
        mapOf(
            "home" to "sessions",
            "settings" to "settings",
            "permissions" to com.hilex.app.ui.SETTINGS_PERMISSIONS_ROUTE,
            "systemPermissions" to com.hilex.app.ui.SETTINGS_SYSTEM_PERMISSIONS_ROUTE,
            "session" to com.hilex.app.ui.CONVERSATION_SETTINGS_ROUTE,
            "account" to "settings",
            "models" to "models",
            "memoryLibrary" to "knowledge",
            "reminders" to "reminders",
            "tasks" to "tasks",
            "plugins" to "extensions",
        )

    class Request(
        val id: String,
        val route: String,
        val providerSetup: com.hilex.app.provider.ProviderSetup? = null,
        val sessionId: String? = null,
        private val canNavigate: () -> Boolean = { true },
    ) {
        private val claimed = AtomicBoolean()
        private val finished = CountDownLatch(1)

        @Volatile var lastRoute = "unknown"
            private set

        @Volatile var confirmed = false
            private set

        fun active() = pending.value === this && finished.count != 0L && canNavigate()

        fun claim() = active() && claimed.compareAndSet(false, true)

        fun observe(
            destination: String?,
            visibleSession: String?,
        ): Boolean {
            if (!active()) return false
            lastRoute = destination?.substringBefore('?') ?: "unknown"
            return lastRoute == route && (sessionId == null || visibleSession == sessionId)
        }

        fun finish(arrived: Boolean = false) {
            if (!active()) return
            confirmed = arrived
            finished.countDown()
        }

        fun await(millis: Long) = finished.await(millis, TimeUnit.MILLISECONDS)
    }

    val pending = MutableStateFlow<Request?>(null)

    @Suppress("LongMethod") // Explicit closed route and outcome schemas, without execution logic.
    fun descriptor() =
        ToolDescriptor(
            version = ToolVersion(1),
            timeout = 30.seconds,
            requiredCapabilities = emptySet(),
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "device"),
            idempotency = Idempotency.NON_IDEMPOTENT,
            operationClass = ToolOperationClass.EXTERNAL_ACTION,
            maxOutputBytes = 4096,
            name = ToolName(NAME),
            description =
                "Open a Helix page: ${routes.keys.joinToString()}. session opens settings for the calling session. " +
                    "account opens Settings. systemPermissions shows Android grants. opened confirms the active " +
                    "destination. navigation-requested means arrival is unconfirmed. lastRoute is the last known " +
                    "native destination. Navigation never changes settings, grants access or authorizes login.",
            inputSchema =
                Json.parseToJsonElement(
                    """
                    {
                      "type":"object",
                      "properties":{"route":{"type":"string","enum":${JsonArray(routes.keys.map(::JsonPrimitive))}}},
                      "required":["route"],"additionalProperties":false
                    }
                    """,
                ) as JsonObject,
            outputSchema =
                Json.parseToJsonElement(
                    """
                    {
                      "type":"object",
                      "properties":{
                        "status":{"type":"string","enum":["opened","navigation-requested"]},
                        "route":{"type":"string","maxLength":32},
                        "lastRoute":{"type":"string","maxLength":256}
                      },
                      "required":["status","route","lastRoute"],"additionalProperties":false
                    }
                    """,
                ) as JsonObject,
        ).withModelInputShape()

    fun executor() =
        object : ToolExecutor {
            override val supportsCooperativeCancellation = true
            override val deadlineEffects =
                ToolDeadlineEffects(
                    "Timed out before requesting navigation.",
                    "Navigation may have been requested. Arrival unconfirmed. Do not replay.",
                )

            @Suppress("ReturnCount") // Reject unbound targets before publication and preserve other callers' requests.
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                val route = (call.args["route"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val destination = routes[route] ?: return ToolExecutorResult.Failed("Unsupported Helix page")
                val session = call.sessionId.takeIf { route == "session" }
                if (route == "session" &&
                    session.isNullOrBlank()
                ) {
                    return ToolExecutorResult.Failed("Missing trusted session")
                }
                // Leave time for the dispatcher to validate and publish the last observation before its watchdog.
                val until = call.deadline.minusMillis(100)
                if (Instant.now() >= until) return ToolExecutorResult.TimedOut
                val request =
                    Request(UUID.randomUUID().toString(), destination, sessionId = session) {
                        !call.cancel.isCancelled() && Instant.now() < until
                    }
                call.beginDeadlineEffect?.invoke()?.let { return it }
                if (!pending.compareAndSet(null, request)) {
                    return ToolExecutorResult.Failed("Helix navigation busy", sideEffectFree = true)
                }
                return waitForNavigation(request, call, route, until)
            }

            private fun waitForNavigation(
                request: Request,
                call: ExecutableToolCall,
                route: String?,
                until: Instant,
            ): ToolExecutorResult =
                try {
                    while (request.active()) {
                        val remaining = Duration.between(Instant.now(), until).toMillis()
                        if (remaining <= 0 || request.await(minOf(remaining, 50L))) break
                    }
                    if (call.cancel.isCancelled()) interrupted(request) else receipt(request, route)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    interrupted(request)
                } finally {
                    pending.compareAndSet(request, null)
                }
        }

    private fun interrupted(request: Request) =
        ToolExecutorResult.CancelledWithEffectTruth(
            "Navigation requested, wait interrupted. Arrival confirmed: ${request.confirmed}. " +
                "Last route: ${request.lastRoute}",
            sideEffectFree = false,
            requiresReview = !request.confirmed,
        )

    private fun receipt(
        request: Request,
        route: String?,
    ): ToolExecutorResult {
        val output =
            buildJsonObject {
                put("status", JsonPrimitive(if (request.confirmed) "opened" else "navigation-requested"))
                put("route", JsonPrimitive(route))
                put("lastRoute", JsonPrimitive(request.lastRoute.take(256)))
            }
        return if (request.confirmed) {
            ToolExecutorResult.Completed(
                output,
            )
        } else {
            ToolExecutorResult.FailedWithOutput(output)
        }
    }

    fun register(registry: ToolRegistry) {
        registry.register(descriptor(), executor())
    }
}
