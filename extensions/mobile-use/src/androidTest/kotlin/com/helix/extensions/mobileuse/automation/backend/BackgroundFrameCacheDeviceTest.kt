package com.helix.extensions.mobileuse.automation.backend

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class BackgroundFrameCacheDeviceTest {
    private val cache = BackgroundFrameCache(2, 2)
    private val first = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.TRANSPARENT)
    private val second = intArrayOf(Color.YELLOW, Color.CYAN, Color.MAGENTA, Color.WHITE)

    @After fun tearDown() = cache.clear()

    @Test fun compactRowsDecodeRgbaFromBufferWindow() {
        val input = rgbaFrame(first, rowStride = 8)
        cache.update(input, rowStride = 8, pixelStride = 4)
        assertFrame(requireNotNull(cache.pixels), first)
        assertEquals(3, input.position())
        assertEquals(19, input.limit())
    }

    @Test fun paddedRowsDecodeWithoutTrailingPadding() {
        val input = rgbaFrame(first, rowStride = 12)
        cache.update(input, rowStride = 12, pixelStride = 4)
        assertFrame(requireNotNull(cache.pixels), first)
        assertEquals(3, input.position())
        assertEquals(23, input.limit())
    }

    @Test fun updatesReuseBitmapAndPreserveScreenshotCopy() {
        cache.update(rgbaFrame(first, 12), 12, 4)
        val bitmap = requireNotNull(cache.pixels)
        val screenshot = requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))
        try {
            cache.update(rgbaFrame(second, 12), 12, 4)
            assertSame(bitmap, cache.pixels)
            assertFrame(bitmap, second)
            assertFrame(screenshot, first)
        } finally {
            screenshot.recycle()
        }
    }

    @Test fun invalidStridesPreserveExistingFrame() {
        cache.update(rgbaFrame(first, 8), 8, 4)
        val bitmap = requireNotNull(cache.pixels)
        val input = rgbaFrame(second, 8)
        for ((rowStride, pixelStride) in listOf(7 to 4, 8 to 3)) {
            assertThrows(IllegalArgumentException::class.java) { cache.update(input, rowStride, pixelStride) }
            assertSame(bitmap, cache.pixels)
            assertFrame(bitmap, first)
        }
    }

    @Test fun shortFinalRowPreservesExistingFrame() {
        cache.update(rgbaFrame(first, 8), 8, 4)
        val bitmap = requireNotNull(cache.pixels)
        for (rowStride in listOf(8, 12)) {
            val input = rgbaFrame(second, rowStride)
            input.limit(input.limit() - 1)
            assertThrows(IllegalArgumentException::class.java) { cache.update(input, rowStride, 4) }
            assertSame(bitmap, cache.pixels)
            assertFrame(bitmap, first)
        }
    }

    @Test fun clearRecyclesFrameAndAllowsAnotherUpdate() {
        assertNull(cache.pixels)
        cache.update(rgbaFrame(first, 12), 12, 4)
        val old = requireNotNull(cache.pixels)
        cache.clear()
        assertTrue(old.isRecycled)
        assertNull(cache.pixels)
        cache.clear()
        cache.update(rgbaFrame(second, 12), 12, 4)
        val fresh = requireNotNull(cache.pixels)
        assertNotSame(old, fresh)
        assertFrame(fresh, second)
    }

    private fun rgbaFrame(
        colors: IntArray,
        rowStride: Int,
    ): ByteBuffer {
        val start = 3
        val end = start + rowStride + 8
        return ByteBuffer.allocateDirect(end + 5).apply {
            for ((index, color) in colors.withIndex()) {
                position(start + (index / 2) * rowStride + (index % 2) * 4)
                put(Color.red(color).toByte())
                put(Color.green(color).toByte())
                put(Color.blue(color).toByte())
                put(Color.alpha(color).toByte())
            }
            limit(end)
            position(start)
        }
    }

    private fun assertFrame(
        bitmap: Bitmap,
        expected: IntArray,
    ) {
        assertEquals(2, bitmap.width)
        assertEquals(2, bitmap.height)
        val actual = IntArray(4)
        bitmap.getPixels(actual, 0, 2, 0, 0, 2, 2)
        assertArrayEquals(expected, actual)
    }
}
