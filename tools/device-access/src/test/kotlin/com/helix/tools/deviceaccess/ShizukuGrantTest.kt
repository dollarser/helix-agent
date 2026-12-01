package com.helix.tools.deviceaccess

import android.os.DeadObjectException
import org.junit.Assert.assertEquals
import org.junit.Test

class ShizukuGrantTest {
    private val binder = Any()

    @Test fun readsCurrentGrantOnEveryCall() {
        val answers = listOf(true, false).iterator()

        fun read() = readShizukuGrant({ binder }, { 13 }) { answers.next() }

        assertEquals(ShizukuGrant.GRANTED, read())
        assertEquals(ShizukuGrant.DENIED, read())
    }

    @Test fun absentAndOldServicesCannotReportDenial() {
        assertEquals(
            ShizukuGrant.NO_BINDER,
            readShizukuGrant<Any>({ null }, { unexpectedRead() }) { unexpectedRead() },
        )
        assertEquals(ShizukuGrant.OLD_SERVICE, readShizukuGrant({ binder }, { 12 }) { unexpectedRead() })
        assertEquals(ShizukuGrant.UNREADABLE, readShizukuGrant({ binder }, { -1 }) { unexpectedRead() })
    }

    @Test fun deadBinderDuringVersionReadIsUnavailable() {
        assertEquals(
            ShizukuGrant.UNREADABLE,
            readShizukuGrant({ binder }, { throw DeadObjectException() }) { unexpectedRead() },
        )
    }

    @Test fun inaccessiblePermissionReadIsUnavailable() {
        assertEquals(ShizukuGrant.UNREADABLE, readShizukuGrant({ binder }, { 13 }) { throw SecurityException() })
    }

    private fun unexpectedRead(): Nothing = throw AssertionError("Unexpected Shizuku service read")

    @Test fun discardsBothAnswersIfServiceDisconnectsOrIsReplacedDuringRead() {
        for (replacement in listOf(null, Any())) {
            for (answer in listOf(false, true)) {
                var current: Any? = binder
                val result =
                    readShizukuGrant({ current }, { 13 }) {
                        current = replacement
                        answer
                    }
                assertEquals(ShizukuGrant.BINDER_CHANGED, result)
            }
        }
    }
}
