package com.hilex.extensions.mobileuse.automation

import android.os.Parcel
import com.hilex.extensions.mobileuse.automation.backend.PrivilegedDeviceParcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PrivilegedClickFieldsParcelDeviceTest {
    private val click =
        AutomationDeviceRequest(
            AutomationDeviceOperation.NODE_ACTION,
            AutomationDisplayTarget("fixture.app", 1, 0, 100, 100, 0, AutomationNodeBounds(0, 0, 100, 100)),
            nodeAction = AutomationNodeActionRequest(AutomationNodeAction.CLICK, "a".repeat(32)),
            nodeFingerprint = "b".repeat(32),
        )

    @Test fun clickEvidenceIsOptionalAndFixedWidth() {
        val evidence = privilegedClickFieldNames.indices.map { Long.MIN_VALUE + it }
        val parcel = Parcel.obtain()
        try {
            for (request in listOf(click, click.copy(clickFieldDigests = evidence))) {
                parcel.setDataPosition(0)
                PrivilegedDeviceParcel.writeRequest(parcel, request)
                parcel.writeInt(1234) // The execution guard follows the request on Binder.
                parcel.setDataPosition(0)
                assertEquals(request, PrivilegedDeviceParcel.readRequest(parcel))
                assertEquals(1234, parcel.readInt())
            }
        } finally {
            parcel.recycle()
        }
    }

    @Test fun invalidCountAndTruncatedClickEvidenceAreRejectedBeforeAllocation() {
        val parcel = Parcel.obtain()
        try {
            PrivilegedDeviceParcel.writeRequest(parcel, click)
            val countPosition = parcel.dataPosition() - Int.SIZE_BYTES
            for (count in listOf(-1, 1, Int.MAX_VALUE, privilegedClickFieldNames.size)) {
                parcel.setDataPosition(countPosition)
                parcel.writeInt(count)
                parcel.setDataPosition(0)
                assertThrows(IllegalArgumentException::class.java) { PrivilegedDeviceParcel.readRequest(parcel) }
            }
        } finally {
            parcel.recycle()
        }
    }
}
