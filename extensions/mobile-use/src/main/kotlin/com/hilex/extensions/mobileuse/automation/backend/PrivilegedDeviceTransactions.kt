package com.hilex.extensions.mobileuse.automation.backend

import android.os.IBinder
import android.os.Parcel
import android.os.SharedMemory
import com.hilex.core.model.VisionLimits
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationDeviceOperation
import com.hilex.extensions.mobileuse.automation.AutomationDeviceReply
import com.hilex.extensions.mobileuse.automation.AutomationDeviceRequest
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationScreenshot
import com.hilex.extensions.mobileuse.automation.ExternalNavigationReceipt
import com.hilex.extensions.mobileuse.automation.PrivilegedClickReason
import com.hilex.extensions.mobileuse.automation.hasEffect
import java.util.concurrent.atomic.AtomicBoolean

internal object PrivilegedDeviceTransactions {
    // Binder effects can be unknown; images are bounded before reading.
    @Suppress("DEPRECATION", "TooGenericExceptionCaught")
    fun execute(
        binder: IBinder,
        request: AutomationDeviceRequest,
        allowed: () -> Boolean,
    ): AutomationDeviceReply {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val active = AtomicBoolean(true)
        return try {
            check(allowed())
            data.writeInterfaceToken(ShizukuUiProtocol.DESCRIPTOR)
            PrivilegedDeviceParcel.writeRequest(data, request)
            data.writeStrongBinder(
                ShizukuExecutionGuard(
                    { _, _, _ -> active.get() && allowed() },
                    { active.get() && allowed() },
                ),
            )
            check(binder.transact(ShizukuUiProtocol.DEVICE, data, reply, 0))
            reply.readException()
            val status = requireNotNull(reply.readString())
            val target = PrivilegedDeviceParcel.readTarget(reply)
            val fd = reply.readParcelable<SharedMemory>(SharedMemory::class.java.classLoader)
            val screenshot = fd?.let { readCapture(it, target, allowed) }
            val snapshot = PrivilegedSemanticParcel.read(reply)
            AutomationDeviceReply(
                status,
                target,
                screenshot,
                readAction(reply, request, status),
                snapshot,
                if (request.operation == AutomationDeviceOperation.LAUNCH && request.background != null &&
                    status == AutomationActionStatus.SUCCEEDED.name
                ) {
                    readNavigationReceipt(reply)
                } else {
                    null
                },
            )
        } catch (error: Exception) {
            android.util.Log.w("HelixPrivileged", "Device ${request.operation} failed", error)
            AutomationDeviceReply(
                "PRIVILEGED_DEVICE_FAILED",
                action =
                    if (request.operation.hasEffect()) {
                        AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
                    } else {
                        null
                    },
            )
        } finally {
            active.set(false)
            data.recycle()
            reply.recycle()
        }
    }

    private fun readNavigationReceipt(reply: Parcel): ExternalNavigationReceipt {
        require(reply.dataAvail() == 2 * Int.SIZE_BYTES)
        val requested = reply.readInt()
        val observed = reply.readInt()
        require(requested > 0 && observed in setOf(-1, 0, requested))
        return ExternalNavigationReceipt(requested, observed.takeIf { it >= 0 })
    }

    private fun readAction(
        reply: Parcel,
        request: AutomationDeviceRequest,
        status: String,
    ): AutomationActionResult? =
        when {
            !request.operation.hasEffect() -> {
                null
            }

            request.operation == AutomationDeviceOperation.GESTURE -> {
                PrivilegedGestureReply.readAction(reply, status)
            }

            else -> {
                val click = request.nodeAction?.action == AutomationNodeAction.CLICK
                val reason = if (click) PrivilegedClickReason.parse(reply.readString()) else null
                val matches =
                    if (status == AutomationActionStatus.SUCCEEDED.name &&
                        request.nodeAction?.action == AutomationNodeAction.SET_TEXT
                    ) {
                        reply.readValueMatches()
                    } else {
                        null
                    }
                val range =
                    if (status == AutomationActionStatus.SUCCEEDED.name &&
                        request.nodeAction?.action == AutomationNodeAction.SET_PROGRESS &&
                        reply.readInt() == 1
                    ) {
                        com.hilex.extensions.mobileuse.automation
                            .AutomationNodeRange(
                                reply.readFloat(),
                                reply.readFloat(),
                                reply.readFloat(),
                            ).also {
                                require(it.accepts(it.current.toDouble()))
                            }
                    } else {
                        null
                    }
                AutomationActionResult(
                    AutomationActionStatus.valueOf(status),
                    reason,
                    valueMatches = matches,
                    observedRange = range,
                )
            }
        }

    private fun readCapture(
        memory: SharedMemory,
        observed: com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget?,
        allowed: () -> Boolean,
    ): AutomationScreenshot =
        memory.use {
            val target = checkNotNull(observed)
            check(it.size.toLong() in 1..VisionLimits.MAX_INPUT_BYTES && allowed())
            val mapping = it.mapReadOnly()
            val bytes =
                try {
                    ByteArray(it.size).also(mapping::get)
                } finally {
                    SharedMemory.unmap(mapping)
                }
            check(allowed())
            AutomationScreenshot(
                "SAVED",
                bytes,
                target.width,
                target.height,
                AutomationNodeBounds(0, 0, target.width, target.height),
            )
        }
}

private fun Parcel.readValueMatches(): Boolean? =
    when (readInt()) {
        0 -> false
        1 -> true
        -1 -> null
        else -> error("Invalid field receipt")
    }
