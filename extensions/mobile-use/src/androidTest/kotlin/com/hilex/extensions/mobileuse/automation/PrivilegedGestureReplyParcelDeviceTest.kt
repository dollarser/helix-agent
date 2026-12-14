package com.hilex.extensions.mobileuse.automation

import android.os.Parcel
import com.hilex.extensions.mobileuse.automation.backend.PrivilegedDeviceParcel
import com.hilex.extensions.mobileuse.automation.backend.PrivilegedGestureReply
import org.junit.Assert.assertEquals
import org.junit.Test

class PrivilegedGestureReplyParcelDeviceTest {
    @Test fun dragHoldAndContactDurationSurviveTheGestureRequest() {
        val parcel = Parcel.obtain()
        try {
            val target =
                AutomationDisplayTarget("com.example.app", 1, 0, 100, 100, 0, AutomationNodeBounds(0, 0, 100, 100))
            val stroke = AutomationStroke(listOf(AutomationPoint(10f, 20f), AutomationPoint(40f, 50f)), 0, 575, 125)
            val request = AutomationDeviceRequest(AutomationDeviceOperation.GESTURE, target, listOf(stroke))
            PrivilegedDeviceParcel.writeRequest(parcel, request)
            parcel.setDataPosition(0)
            assertEquals(request, PrivilegedDeviceParcel.readRequest(parcel))
        } finally {
            parcel.recycle()
        }
    }

    @Test fun closedReasonSurvivesTheGestureReplyWithoutChangingEffectTruth() {
        val parcel = Parcel.obtain()
        try {
            for ((status, expected) in listOf(
                "TARGET_CHANGED" to AutomationActionStatus.TARGET_CHANGED,
                "GESTURE_OCCLUDED" to AutomationActionStatus.GESTURE_OCCLUDED,
                "OUTCOME_UNKNOWN" to AutomationActionStatus.ACTION_OUTCOME_UNKNOWN,
            )) {
                verifyReasons(parcel, status, expected)
            }
        } finally {
            parcel.recycle()
        }
    }

    private fun verifyReasons(
        parcel: Parcel,
        status: String,
        expected: AutomationActionStatus,
    ) {
        for (reason in PrivilegedGestureReason.entries + listOf(null)) {
            parcel.setDataPosition(0)
            PrivilegedGestureReply(status, reason).writeReason(parcel)
            parcel.writeInt(1234)
            parcel.setDataPosition(0)
            val occluded = reason == PrivilegedGestureReason.GESTURE_OCCLUDED
            val expectedReason =
                when (expected) {
                    AutomationActionStatus.GESTURE_OCCLUDED -> reason.takeIf { occluded }
                    AutomationActionStatus.TARGET_CHANGED -> reason.takeUnless { occluded }
                    else -> reason
                }
            assertEquals(
                AutomationActionResult(expected, privilegedGestureReason = expectedReason),
                PrivilegedGestureReply.readAction(parcel, status),
            )
            assertEquals(1234, parcel.readInt())
        }
    }

    @Test fun unexpectedWireValueNeverBecomesFreeFormAuditEvidence() {
        val parcel = Parcel.obtain()
        try {
            parcel.writeString("WINDOW_MISMATCH:example.private.app")
            parcel.setDataPosition(0)
            assertEquals(
                AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN),
                PrivilegedGestureReply.readAction(parcel, "OUTCOME_UNKNOWN"),
            )
        } finally {
            parcel.recycle()
        }
    }
}
