package com.hilex.extensions.mobileuse.automation.backend

import android.graphics.Bitmap
import android.os.IBinder
import android.os.Parcel
import android.os.SharedMemory
import com.hilex.core.model.VisionLimits
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationDeviceOperation
import com.hilex.extensions.mobileuse.automation.AutomationDeviceRequest
import com.hilex.extensions.mobileuse.automation.AutomationDisplayIssue
import com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.ExternalNavigationReceipt
import com.hilex.extensions.mobileuse.automation.PrivilegedClickStage
import com.hilex.extensions.mobileuse.automation.changedPrivilegedClickFields
import com.hilex.extensions.mobileuse.automation.hasEffect
import com.hilex.extensions.mobileuse.automation.privilegedSemanticNodeMatches
import com.hilex.extensions.mobileuse.automation.sameWindow
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

internal class PrivilegedDeviceService(
    private val guard: IBinder,
    private val screen: ShizukuHierarchy,
    private val permissionControllerPackage: String?,
    private val packageManager: android.content.pm.PackageManager,
) {
    private val launcher = PrivilegedDeviceLaunch(screen, packageManager, ::allowed)

    @Suppress("CyclomaticComplexMethod") // Closed protocol dispatch keeps payload ownership and publication together.
    fun execute(
        request: AutomationDeviceRequest,
        reply: Parcel,
    ) {
        check(allowed())
        var missingTarget: AutomationDisplayIssue? = null
        val target =
            mobileUseStageTiming("target_${request.operation.name.lowercase()}") {
                targetFor(request) { missingTarget = it }
            }
        var navigation: ExternalNavigationReceipt? = null
        var responseTarget = target
        var image: SharedMemory? = null
        var gestureReply: PrivilegedGestureReply? = null
        var semanticReply: SemanticReply? = null
        val status =
            when (request.operation) {
                AutomationDeviceOperation.LAUNCH -> {
                    launcher.launch(request) { navigation = it }
                }

                AutomationDeviceOperation.GLOBAL_ACTION -> {
                    globalAction(request, target)
                }

                AutomationDeviceOperation.OBSERVE -> {
                    if (target == null) missingTarget?.name ?: "TARGET_UNAVAILABLE" else "READY"
                }

                AutomationDeviceOperation.SCREENSHOT -> {
                    val captured = screenshot(request, target)
                    image = captured.second?.memory
                    responseTarget = captured.second?.target
                    captured.first
                }

                AutomationDeviceOperation.GESTURE -> {
                    gestureReply =
                        mobileUseStageTiming("gesture_dispatch") {
                            PrivilegedGestureExecution(screen, ::allowed).execute(request)
                        }
                    if (request.pressScope != null) responseTarget = gestureReply.dispatchedTarget
                    gestureReply.status
                }

                AutomationDeviceOperation.SNAPSHOT, AutomationDeviceOperation.NODE_ACTION -> {
                    semanticReply = semantic(screen, request, target)
                    semanticReply.status
                }
            }
        image.use {
            // Post-action cancellation cannot turn an uncertain input prefix into a clean refusal.
            val published = publicationStatus(request, status)
            reply.writeNoException()
            reply.writeString(published)
            PrivilegedDeviceParcel.writeTarget(reply, if (published == status) responseTarget else null)
            reply.writeParcelable(if (published == "SAVED") it else null, 0)
            PrivilegedSemanticParcel.write(reply, if (published == status) semanticReply?.snapshot else null)
            navigation?.let { reply.writeNavigationReceipt(it) }
            gestureReply?.writeReason(reply)
            if (request.nodeAction?.action == AutomationNodeAction.CLICK) reply.writeString(semanticReply?.diagnostic)
            if (published == AutomationActionStatus.SUCCEEDED.name) {
                reply.writeFieldReceipt(request.nodeAction?.action, semanticReply?.receipt)
            }
        }
    }

    private fun publicationStatus(
        request: AutomationDeviceRequest,
        status: String,
    ): String = if (!request.operation.hasEffect() && !allowed()) "AUTHORIZATION_CHANGED" else status

    private fun globalAction(
        request: AutomationDeviceRequest,
        target: AutomationDisplayTarget?,
    ): String =
        if (request.background != null && request.globalAction !=
            com.hilex.extensions.mobileuse.automation.AutomationGlobalAction.BACK
        ) {
            "ACTION_NOT_SUPPORTED"
        } else if (target == null || request.target?.sameWindow(target) != true) {
            "TARGET_CHANGED"
        } else {
            com.hilex.extensions.mobileuse.automation
                .performPlatformAutomationAction {
                    if (!allowed()) false else screen.globalAction(requireNotNull(request.globalAction))
                }.status.name
        }

    private fun screenshot(
        request: AutomationDeviceRequest,
        target: AutomationDisplayTarget?,
    ): Pair<String, CapturedImage?> =
        when {
            target == null -> {
                "TARGET_UNAVAILABLE" to null
            }

            request.target?.sameWindow(target) != true -> {
                "TARGET_CHANGED" to null
            }

            else -> {
                check((request.wholeDisplay || screen.scopedCapturePermitted(target)) && allowed())
                val image = capture(screen, target, request.wholeDisplay)
                (if (image == null) "TARGET_CHANGED" else "SAVED") to image
            }
        }

    private data class SemanticReply(
        val status: String,
        val snapshot: AutomationSnapshotResult? = null,
        val diagnostic: String? = null,
        val receipt: AutomationActionResult? = null,
    )

    private fun changed(stage: PrivilegedClickStage): SemanticReply =
        SemanticReply(AutomationActionStatus.TARGET_CHANGED.name, diagnostic = stage.name)

    @Suppress("ReturnCount", "CyclomaticComplexMethod") // Each refusal records the check that actually failed.
    private fun semantic(
        screen: ShizukuHierarchy,
        request: AutomationDeviceRequest,
        target: AutomationDisplayTarget?,
    ): SemanticReply {
        if (target == null) return changed(PrivilegedClickStage.TARGET_UNAVAILABLE)
        if (!allowed()) return changed(PrivilegedClickStage.GUARD_BEFORE_CAPTURE)
        if (request.target?.sameWindow(target) != true) return changed(PrivilegedClickStage.WINDOW_BEFORE_CAPTURE)
        val engine =
            com.hilex.extensions.mobileuse.automation
                .PrivilegedSemanticEngine(
                    target.packageName,
                    request.wholeDisplay,
                    permissionControllerPackage,
                    systemPackageInstaller(packageManager),
                )
        val snapshot = engine.capture(screen.freshRoot())
        val after = screen.deviceTarget(allowVisualFallback = request.wholeDisplay)
        if (!allowed()) return changed(PrivilegedClickStage.GUARD_AFTER_CAPTURE)
        if (!target.sameWindow(after)) return changed(PrivilegedClickStage.WINDOW_AFTER_CAPTURE)
        if (request.operation == AutomationDeviceOperation.SNAPSHOT) {
            return SemanticReply(snapshot.status.name, snapshot)
        }
        val action = requireNotNull(request.nodeAction)
        val nodes =
            snapshot.snapshot?.nodes
                ?: return SemanticReply("STALE_TOKEN", diagnostic = PrivilegedClickStage.SNAPSHOT_REFUSED.name)
        val node =
            nodes.singleOrNull { it.token == action.token }
                ?: return SemanticReply("STALE_TOKEN", diagnostic = PrivilegedClickStage.SNAPSHOT_TOKEN_MISSING.name)
        if (!privilegedSemanticNodeMatches(request, after, node)) {
            val fields = changedPrivilegedClickFields(request, node)
            val stage = PrivilegedClickStage.NODE_FINGERPRINT.name
            val reason = if (fields.isEmpty()) stage else "$stage:${fields.joinToString(",")}"
            return SemanticReply("TARGET_CHANGED", diagnostic = reason)
        }
        val permitted =
            com.hilex.extensions.mobileuse.automation.privilegedSemanticAnchorPermitted(
                action.action,
                node.bounds,
                target,
            ) { x, y ->
                screen.permitsPoint(
                    ShizukuUiSelector(target.packageName, "android:id/unused", "guard"),
                    x,
                    y,
                    target.rotation,
                )
            }
        if (!permitted) return changed(PrivilegedClickStage.CLICK_ANCHOR)
        val receipt = engine.action(screen.freshRoot(), action, ::allowed)
        val status = receipt.status
        val reason =
            when (status) {
                AutomationActionStatus.TARGET_CHANGED -> PrivilegedClickStage.DISPATCH_WINDOW
                AutomationActionStatus.STALE_TOKEN -> PrivilegedClickStage.DISPATCH_STALE_TOKEN
                else -> null
            }
        return SemanticReply(status.name, diagnostic = reason?.name, receipt = receipt)
    }

    private fun allowed(): Boolean = ShizukuExecutionGuard.check(guard)

    private fun targetFor(
        request: AutomationDeviceRequest,
        evidence: (AutomationDisplayIssue?) -> Unit,
    ): AutomationDisplayTarget? {
        val operation = request.operation
        if (operation == AutomationDeviceOperation.OBSERVE || operation == AutomationDeviceOperation.SCREENSHOT) {
            // Observe and capture must use the same settled window mapping, not opposite sides of a transition.
            screen.synchronizeWindowTransactions()
            check(allowed())
        }
        return if (operation == AutomationDeviceOperation.LAUNCH || request.pressScope != null) {
            null
        } else if (operation == AutomationDeviceOperation.OBSERVE) {
            // WindowManager synchronization may finish before Accessibility's final bounds update arrives.
            stableCoordinateTarget(
                read = {
                    evidence(null)
                    screen.deviceTarget(allowVisualFallback = request.wholeDisplay, evidence = evidence)
                },
                allowed = ::allowed,
                now = android.os.SystemClock::uptimeMillis,
                sleep = android.os.SystemClock::sleep,
            )
        } else {
            screen.deviceTarget(
                allowVisualFallback = request.wholeDisplay,
            )
        }
    }

    @Suppress("ReturnCount") // Each read-only instability exits without publishing pixels; finally owns the bitmap.
    private fun capture(
        screen: ShizukuHierarchy,
        target: AutomationDisplayTarget,
        wholeDisplay: Boolean,
    ): CapturedImage? {
        check(target.width.toLong() * target.height <= VisionLimits.MAX_TOTAL_PIXELS)
        val windows = screen.windows()
        val bitmap =
            mobileUseStageTiming("screen_capture") { checkNotNull(screen.screenshot()) { "SCREENSHOT_UNAVAILABLE" } }
        return try {
            if (bitmap.width != target.width || bitmap.height != target.height) return null
            if (!target.sameWindow(screen.deviceTarget(allowVisualFallback = wholeDisplay)) ||
                screen.windows() != windows ||
                !allowed()
            ) {
                return null
            }
            val output = java.io.ByteArrayOutputStream()
            mobileUseStageTiming("png_encode") {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, BoundedCaptureOutput(output)))
            }
            if (!allowed() ||
                !target.sameWindow(screen.deviceTarget(allowVisualFallback = wholeDisplay)) ||
                screen.windows() != windows
            ) {
                return null
            }
            CapturedImage(readOnlyImage(output.toByteArray()), target)
        } finally {
            bitmap.recycle()
        }
    }

    private data class CapturedImage(
        val memory: SharedMemory,
        val target: AutomationDisplayTarget,
    )

    private fun readOnlyImage(bytes: ByteArray): SharedMemory {
        val memory = SharedMemory.create("helix-screen", bytes.size)
        var completed = false
        return try {
            val mapping = memory.mapReadWrite()
            try {
                mapping.put(bytes)
            } finally {
                SharedMemory.unmap(mapping)
            }
            check(memory.setProtect(android.system.OsConstants.PROT_READ))
            completed = true
            memory
        } finally {
            if (!completed) memory.close()
        }
    }
}

private class BoundedCaptureOutput(
    output: OutputStream,
) : FilterOutputStream(output) {
    private var count = 0L

    override fun write(value: Int) {
        reserve(1)
        out.write(value)
    }

    override fun write(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) {
        reserve(length)
        out.write(bytes, offset, length)
    }

    private fun reserve(length: Int) {
        count += length
        if (count > VisionLimits.MAX_INPUT_BYTES) throw IOException("SCREENSHOT_TOO_LARGE")
    }
}

private fun Parcel.writeNavigationReceipt(receipt: ExternalNavigationReceipt) {
    writeInt(receipt.requestedDisplayId)
    writeInt(receipt.observedDisplayId ?: -1)
}

private fun Parcel.writeFieldReceipt(
    action: AutomationNodeAction?,
    receipt: AutomationActionResult?,
) {
    when (action) {
        AutomationNodeAction.SET_TEXT -> {
            writeInt(
                when (receipt?.valueMatches) {
                    true -> 1
                    false -> 0
                    null -> -1
                },
            )
        }

        AutomationNodeAction.SET_PROGRESS -> {
            val range = receipt?.observedRange
            writeInt(if (range == null) 0 else 1)
            range?.let {
                writeFloat(it.min)
                writeFloat(it.max)
                writeFloat(it.current)
            }
        }

        else -> {
            Unit
        }
    }
}
