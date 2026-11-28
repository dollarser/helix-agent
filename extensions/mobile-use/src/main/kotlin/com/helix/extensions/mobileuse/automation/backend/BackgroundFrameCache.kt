package com.helix.extensions.mobileuse.automation.backend

import android.graphics.Bitmap
import java.nio.ByteBuffer

/** Access, including use of [pixels], is serialized by the display lock. */
internal class BackgroundFrameCache(
    private val width: Int,
    private val height: Int,
) {
    var pixels: Bitmap? = null
        private set

    private var packedRows: ByteBuffer? = null

    fun update(
        buffer: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
    ) {
        val rowBytes = width * Int.SIZE_BYTES
        require(pixelStride == Int.SIZE_BYTES && rowStride >= rowBytes)
        require(buffer.remaining().toLong() >= (height - 1L) * rowStride + rowBytes)
        val source = buffer.duplicate()
        val packed =
            if (rowStride == rowBytes) {
                source
            } else {
                val target = packedRows ?: ByteBuffer.allocateDirect(rowBytes * height).also { packedRows = it }
                target.clear()
                val start = source.position()
                repeat(height) { row ->
                    val offset = start + row * rowStride
                    source.limit(offset + rowBytes).position(offset)
                    target.put(source)
                }
                target.flip()
                target
            }
        val bitmap = pixels ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(packed)
        pixels = bitmap
    }

    fun clear() {
        pixels?.recycle()
        pixels = null
        packedRows = null
    }
}
