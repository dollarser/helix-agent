package com.hilex.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewFrameSizeTest {
    @Test fun windowPixelDemandSelectsBoundedTiersWithHysteresis() {
        assertEquals(240, previewFrameWidth(240f, 240))
        assertEquals(480, previewFrameWidth(241f, 240))
        assertEquals(480, previewFrameWidth(240f, 480))
        assertEquals(240, previewFrameWidth(224f, 480))
        assertEquals(480, previewFrameWidth(294f, 240))
        assertEquals(480, previewFrameWidth(480f, 480))
        assertEquals(720, previewFrameWidth(481f, 240))
        assertEquals(720, previewFrameWidth(480f, 720))
        assertEquals(480, previewFrameWidth(464f, 720))
        assertEquals(240, previewFrameWidth(200f, 720))
        assertEquals(720, previewFrameWidth(1038f, 480))
    }
}
