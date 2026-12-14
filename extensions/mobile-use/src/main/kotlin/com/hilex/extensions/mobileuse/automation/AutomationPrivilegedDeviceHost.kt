package com.hilex.extensions.mobileuse.automation

import com.hilex.tools.framework.ExecutableToolCall

/** Coordinate frames stay bound to original scope and backend; failure never triggers replay. */
internal interface AutomationDeviceAuthority {
    fun liveDeviceGrant(call: ExecutableToolCall): com.hilex.extensions.mobileuse.config.MobileUseGrant?

    fun windowCaptureAvailable(): Boolean

    fun captureAuthorizedWindow(
        call: ExecutableToolCall,
        expected: AutomationDisplayTarget,
    ): AutomationScreenshot

    fun rootState(): AutomationBackendState

    fun shizukuState(): AutomationBackendState

    fun preferredClickBackend(): AutomationClickBackend
}

internal class AutomationPrivilegedDeviceHost(
    private val center: AutomationDeviceAuthority,
) {
    constructor(center: AutomationPermissionCenter) : this(
        object : AutomationDeviceAuthority {
            override fun liveDeviceGrant(call: ExecutableToolCall) = center.liveDeviceGrant(call)

            override fun windowCaptureAvailable() = center.windowCaptureAvailable()

            override fun captureAuthorizedWindow(
                call: ExecutableToolCall,
                expected: AutomationDisplayTarget,
            ) = center.captureAuthorizedWindow(call, expected)

            override fun rootState() = center.rootState()

            override fun shizukuState() = center.shizukuState()

            override fun preferredClickBackend() = center.preferredClickBackend()
        },
    )

    private data class BoundFrame(
        val frame: AutomationFrame,
        val sessionId: String?,
        val turnId: String?,
        val scopeRef: String?,
        val backend: AutomationPrivilegedBackend,
    )

    private var bound: BoundFrame? = null

    fun observe(
        call: ExecutableToolCall,
        backend: AutomationPrivilegedBackend,
    ): AutomationDeviceObservation =
        AutomationServiceController.withPhysicalOperation {
            bound = null
            val ticket =
                AutomationServiceController.physicalInput.acquire()
                    ?: return@withPhysicalOperation center.liveDeviceGrant(call)?.let {
                        observation("PHYSICAL_OPERATION_BUSY", it, backend)
                    } ?: AutomationDeviceObservation("NO_ACTIVE_SESSION")
            try {
                AutomationServiceController.invalidateObservations()
                observeGranted(call, backend)
            } finally {
                AutomationServiceController.physicalInput.release(ticket)
            }
        }

    fun invalidate() = AutomationServiceController.withPhysicalOperation { bound = null }

    @Suppress("ReturnCount") // Refuse absent grants, missing targets and out-of-scope observations separately.
    private fun observeGranted(
        call: ExecutableToolCall,
        backend: AutomationPrivilegedBackend,
    ): AutomationDeviceObservation {
        val grant =
            center.liveDeviceGrant(call)
                ?: return AutomationDeviceObservation("NO_ACTIVE_SESSION")
        val reply =
            backend.device(
                AutomationDeviceRequest(AutomationDeviceOperation.OBSERVE, wholeDisplay = wholeDisplay(grant.scope)),
            ) {
                center.liveDeviceGrant(call) == grant
            }
        if (center.liveDeviceGrant(call) != grant) return AutomationDeviceObservation("NO_ACTIVE_SESSION")
        val target = reply.target ?: return observation(reply.status, grant, backend)
        if (!grant.scope.permitsPackage(target.packageName)) {
            return observation("TARGET_NOT_ALLOWLISTED", grant, backend)
        }
        if (!target.semanticAvailable && !wholeDisplay(grant.scope)) {
            return observation("TARGET_UNAVAILABLE", grant, backend)
        }
        val frame =
            AutomationFrame(
                java.util.UUID
                    .randomUUID()
                    .toString(),
                grant.scope.grantId,
                target,
            )
        bound = BoundFrame(frame, call.sessionId, call.turnId, call.authorizationScopeRef, backend)
        return observation("READY", grant, backend, frame)
    }

    private fun observation(
        status: String,
        grant: com.hilex.extensions.mobileuse.config.MobileUseGrant,
        backend: AutomationPrivilegedBackend,
        frame: AutomationFrame? = null,
    ) = AutomationDeviceObservation(
        if (backgroundTargetEvidence(status) != null) "TARGET_UNAVAILABLE" else status,
        frame,
        targetEvidence = backgroundTargetEvidence(status),
        systemActions =
            if (AutomationDeviceOperation.GLOBAL_ACTION in backend.deviceOperations) {
                AutomationGlobalAction.entries
                    .filter {
                        backend.supportsGlobalAction(it) && it.platformId <= 8 &&
                            (
                                wholeDisplay(grant.scope) || it in
                                    setOf(
                                        AutomationGlobalAction.BACK,
                                        AutomationGlobalAction.HOME,
                                    )
                            )
                    }.toSet()
            } else {
                emptySet()
            },
        backgroundDisplay = grant.backgroundDisplay,
        systemScopeAllowed = wholeDisplay(grant.scope),
        allApplications = grant.scope.allApplications,
        screenshotSupported =
            grant.shareScreens && (
                backend.supportsScopedCapture ||
                    (wholeDisplay(grant.scope) && AutomationDeviceOperation.SCREENSHOT in backend.deviceOperations) ||
                    center.windowCaptureAvailable()
            ),
        gestureSupported = AutomationDeviceOperation.GESTURE in backend.deviceOperations,
        backendReady = backend.state() == AutomationBackendState.READY,
        semanticSupported = AutomationDeviceOperation.SNAPSHOT in backend.deviceOperations,
        rootState = center.rootState(),
        shizukuState = center.shizukuState(),
        clickMatchBackend = center.preferredClickBackend(),
    )

    fun press(
        call: ExecutableToolCall,
        backend: AutomationPrivilegedBackend,
        stroke: AutomationStroke,
    ): Pair<AutomationActionResult, String?> =
        AutomationServiceController.withPhysicalOperation {
            val grant =
                center.liveDeviceGrant(call)
                    ?: return@withPhysicalOperation pressRefusal(AutomationActionStatus.NO_ACTIVE_SESSION)
            if (stroke.points.size != 1 || stroke.startMillis != 0L || stroke.durationMillis !in 1..10_000) {
                return@withPhysicalOperation pressRefusal(AutomationActionStatus.INVALID_ARGUMENT)
            }
            val request =
                AutomationDeviceRequest(
                    AutomationDeviceOperation.GESTURE,
                    strokes = listOf(stroke),
                    wholeDisplay = wholeDisplay(grant.scope),
                    pressScope = grant.scope,
                )
            if (AutomationDeviceOperation.GESTURE !in backend.deviceOperations) {
                return@withPhysicalOperation pressRefusal(AutomationActionStatus.ACTION_NOT_SUPPORTED)
            }
            val ticket =
                AutomationServiceController.physicalInput.acquire()
                    ?: return@withPhysicalOperation pressRefusal(AutomationActionStatus.ACTION_NOT_DISPATCHED)
            try {
                bound = null
                AutomationServiceController.invalidateObservations()
                val reply = backend.device(request) { center.liveDeviceGrant(call) == grant }
                val status = AutomationActionStatus.entries.firstOrNull { it.name == reply.status }
                val result =
                    reply.action ?: AutomationActionResult(status ?: AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
                result to reply.target?.packageName?.takeIf(grant.scope::permitsPackage)
            } finally {
                AutomationServiceController.physicalInput.release(ticket)
            }
        }

    fun owns(token: String): Boolean =
        AutomationServiceController.withPhysicalOperation { bound?.frame?.token == token }

    @Suppress("ReturnCount") // Scope-limited capture must leave the physical monitor before acquiring a service lease.
    fun execute(
        call: ExecutableToolCall,
        token: String,
        operation: AutomationDeviceOperation,
        strokes: List<AutomationStroke> = emptyList(),
    ): AutomationDeviceReply {
        if (operation == AutomationDeviceOperation.SCREENSHOT) {
            val saved =
                AutomationServiceController.withPhysicalOperation {
                    boundFrame(call, token)
                }
            val grant = center.liveDeviceGrant(call)
            if (grant?.shareScreens == false) return AutomationDeviceReply("SCREEN_SHARING_NOT_AUTHORIZED")
            val scopedCapture = grant != null && !wholeDisplay(grant.scope)
            if (saved != null && scopedCapture && !saved.backend.supportsScopedCapture) {
                val capture = center.captureAuthorizedWindow(call, saved.frame.target)
                return AutomationServiceController.withPhysicalOperation {
                    if (bound != saved || center.liveDeviceGrant(call) != grant) {
                        AutomationDeviceReply("FRAME_STALE")
                    } else {
                        publishCapture(call, saved, AutomationDeviceReply(capture.status, saved.frame.target, capture))
                    }
                }
            }
        }
        return executePrivileged(call, token, operation, strokes)
    }

    private fun boundFrame(
        call: ExecutableToolCall,
        token: String,
    ): BoundFrame? =
        bound?.takeIf {
            it.frame.token == token && it.sessionId == call.sessionId && it.turnId == call.turnId &&
                it.scopeRef == call.authorizationScopeRef
        }

    private fun executePrivileged(
        call: ExecutableToolCall,
        token: String,
        operation: AutomationDeviceOperation,
        strokes: List<AutomationStroke>,
    ): AutomationDeviceReply =
        AutomationServiceController.withPhysicalOperation {
            val saved =
                boundFrame(call, token) ?: return@withPhysicalOperation AutomationDeviceReply("FRAME_STALE")
            val grant =
                center.liveDeviceGrant(call)?.takeIf { it.scope.permitsPackage(saved.frame.target.packageName) }
                    ?: return@withPhysicalOperation AutomationDeviceReply("NO_ACTIVE_SESSION")
            if (operation == AutomationDeviceOperation.SCREENSHOT && !grant.shareScreens) {
                return@withPhysicalOperation AutomationDeviceReply("SCREEN_SHARING_NOT_AUTHORIZED")
            }
            if (operation !in saved.backend.deviceOperations) {
                return@withPhysicalOperation AutomationDeviceReply("BACKEND_UNSUPPORTED")
            }
            if (saved.backend.state() != AutomationBackendState.READY) {
                return@withPhysicalOperation AutomationDeviceReply("BACKEND_UNAVAILABLE")
            }
            if (operation == AutomationDeviceOperation.GESTURE) {
                validateAutomationGesture(strokes, saved.frame.target, wholeDisplay(grant.scope), 10, 10_000)
                bound = null
                AutomationServiceController.invalidateObservations()
            }
            val ticket =
                AutomationServiceController.physicalInput.acquire()
                    ?: return@withPhysicalOperation AutomationDeviceReply("PHYSICAL_OPERATION_BUSY")
            try {
                val reply =
                    saved.backend.device(
                        AutomationDeviceRequest(operation, saved.frame.target, strokes, wholeDisplay(grant.scope)),
                    ) { center.liveDeviceGrant(call) == grant }
                if (operation == AutomationDeviceOperation.GESTURE && reply.action == null) {
                    reply.copy(action = AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN))
                } else if (center.liveDeviceGrant(call) != grant && operation == AutomationDeviceOperation.SCREENSHOT) {
                    AutomationDeviceReply("AUTHORIZATION_CHANGED")
                } else {
                    publishCapture(call, saved, reply)
                }
            } finally {
                if (operation == AutomationDeviceOperation.GESTURE) {
                    AutomationServiceController.invalidateObservations()
                }
                AutomationServiceController.physicalInput.release(ticket)
            }
        }

    @Suppress("ReturnCount") // A missing/foreign capture must not replace any coordinate credential.
    private fun publishCapture(
        call: ExecutableToolCall,
        saved: BoundFrame,
        reply: AutomationDeviceReply,
    ): AutomationDeviceReply {
        if (reply.screenshot?.png != null && !saved.frame.target.sameWindow(reply.target)) {
            return AutomationDeviceReply("TARGET_CHANGED")
        }
        val capture = reply.screenshot ?: return reply
        if (capture.png == null) return reply
        // A screenshot replaces the observation token and binds its coordinate environment.
        // Pixels are observation output, never a precondition for the subsequent action.
        val next =
            saved.copy(
                frame =
                    saved.frame.copy(
                        token = newScreenshotToken(),
                        target = requireNotNull(reply.target),
                    ),
            )
        bound = next
        return reply.copy(
            screenshot = capture.copy(acquisitionScopeRef = call.authorizationScopeRef, frame = next.frame.token),
        )
    }
}

private fun wholeDisplay(scope: com.hilex.core.policy.AutomationSessionScope) =
    scope.allApplications && scope.deniedPackages.isEmpty()

private fun pressRefusal(status: AutomationActionStatus) = AutomationActionResult(status) to null
