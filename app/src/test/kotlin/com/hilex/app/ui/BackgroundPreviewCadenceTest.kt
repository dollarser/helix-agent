package com.hilex.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundPreviewCadenceTest {
    @Test fun successfulReadUsesRemainingFrameTimeWithRestAfterASlowRead() {
        assertEquals(100L, previewFrameDelayMillis(available = true, elapsedMillis = 0))
        assertEquals(65L, previewFrameDelayMillis(available = true, elapsedMillis = 35))
        assertEquals(16L, previewFrameDelayMillis(available = true, elapsedMillis = 180))
    }

    @Test fun missingFrameBacksOffAfterReadCompletes() {
        assertEquals(250L, previewFrameDelayMillis(available = false, elapsedMillis = 0))
        assertEquals(250L, previewFrameDelayMillis(available = false, elapsedMillis = 180))
    }
}
