package com.helix.provider.api.wire

/** Incrementally frames UTF-8 SSE body chunks. Each provider interprets the resulting events. */
public class SseReader {
    private val events = ArrayList<SseEvent>()
    private val framer =
        SseFramer { event ->
            if (event.data.isNotEmpty()) events.add(event)
            true
        }

    public val failure: String? get() = framer.failure
    public val isFailed: Boolean get() = failure != null

    public fun feed(chunk: ByteArray): List<SseEvent> {
        framer.feed(chunk)
        return drain()
    }

    public fun finish(): List<SseEvent> {
        framer.finish()
        return drain()
    }

    private fun drain(): List<SseEvent> {
        val result = if (isFailed) emptyList() else events.toList()
        events.clear()
        return result
    }
}

/** Frames one stream in wire order. Returning false from [onEvent] stops consumption immediately. */
public class SseFramer(
    private val limits: Limits = Limits(),
    private val acceptBareDataField: Boolean = true,
    private val onEvent: (SseEvent) -> Boolean,
) {
    public class Limits(
        public val maxLineLength: Int = 1_048_576,
        public val lineUnit: LineUnit = LineUnit.UTF16,
        public val maxDataLength: Int = 8_388_608,
        public val dataCharge: DataCharge = DataCharge.VALUE_AND_LF,
    )

    public enum class LineUnit { UTF16, WIRE_BYTES }

    /** Units charged against previously buffered data for each incoming field. */
    public enum class DataCharge { VALUE_AND_LF, RAW_FIELD }

    private var stopped = false
    private val utf8 =
        IncrementalUtf8Decoder(::fail) { cp, byteCount ->
            appendCodePoint(cp, byteCount)
            !stopped
        }
    private var atStart = true
    private var afterCr = false
    private var lineBytes = 0
    private val line = StringBuilder()
    private val data = StringBuilder()
    private var eventType: String? = null

    public var failure: String? = null
        private set

    public fun feed(chunk: ByteArray) {
        if (stopped) return
        utf8.feed(chunk)
        if (exceedsLineByteLimit(utf8.pendingBytes)) fail("sse line too long")
    }

    public fun finish(consumeFinalLine: Boolean = false) {
        if (stopped) return
        if (utf8.pendingBytes != 0) {
            fail("incomplete utf8 sequence at eof")
            return
        }
        if (consumeFinalLine && line.isNotEmpty()) processLine(line.toString())
        if (!stopped && data.isNotEmpty()) dispatch()
        stopped = true
    }

    private fun appendCodePoint(
        cp: Int,
        byteCount: Int,
    ) {
        // Wire-byte accounting includes a leading BOM and CR, and excludes LF.
        if (cp != '\n'.code && exceedsLineByteLimit(byteCount)) {
            fail("sse line too long")
            return
        }
        val leadingBom = atStart && cp == 0xFEFF
        atStart = false
        // CRLF is one boundary even when its bytes arrive in different chunks.
        if (afterCr) {
            afterCr = false
            if (cp == '\n'.code) return
        }
        if (cp == '\r'.code || cp == '\n'.code) {
            lineBytes = 0
            val text = line.toString()
            line.setLength(0)
            processLine(text)
            afterCr = cp == '\r'.code
        } else {
            lineBytes += byteCount
            if (!leadingBom) appendLineCharacter(cp)
        }
    }

    private fun appendLineCharacter(cp: Int) {
        if (limits.lineUnit == LineUnit.UTF16 && line.length + Character.charCount(cp) > limits.maxLineLength) {
            // Trip immediately: an unterminated line must not grow unbounded.
            fail("sse line too long")
        } else {
            line.appendCodePoint(cp)
        }
    }

    private fun exceedsLineByteLimit(extraBytes: Int): Boolean =
        limits.lineUnit == LineUnit.WIRE_BYTES && extraBytes > limits.maxLineLength - lineBytes

    private fun processLine(raw: String) {
        if (raw.isEmpty()) {
            if (data.isNotEmpty()) dispatch()
            return
        }
        val field = raw.substringBefore(':')
        when (field) {
            "event" -> {
                eventType = raw.substringAfter(':', "").removePrefix(" ")
            }

            "data" -> {
                appendData(raw)
            }
        }
    }

    private fun appendData(raw: String) {
        if (!acceptBareDataField && raw == "data") return
        val value = raw.substringAfter(':', "").removePrefix(" ")
        val charge =
            when (limits.dataCharge) {
                DataCharge.RAW_FIELD -> raw.length
                DataCharge.VALUE_AND_LF -> value.length + 1
            }
        if (charge > limits.maxDataLength - data.length) {
            fail("sse event data too large")
        } else {
            data.append(value).append('\n')
        }
    }

    private fun dispatch() {
        // An empty event type (e.g. a bare `event` field) maps to "message" per spec.
        val type = eventType?.takeIf { it.isNotEmpty() } ?: "message"
        val payload = data.substring(0, data.length - 1) // drop the trailing LF
        eventType = null
        data.setLength(0)
        stopped = !onEvent(SseEvent(type, payload))
    }

    private fun fail(reason: String) {
        stopped = true
        failure = reason
    }
}

private class IncrementalUtf8Decoder(
    private val fail: (String) -> Unit,
    private val onCodePoint: (Int, Int) -> Boolean,
) {
    private val utf8Tail = ArrayList<Byte>(3)
    val pendingBytes: Int get() = utf8Tail.size

    fun feed(chunk: ByteArray) {
        if (utf8Tail.isEmpty()) {
            decodeInto(chunk)
        } else {
            val merged = ByteArray(utf8Tail.size + chunk.size)
            for (i in utf8Tail.indices) merged[i] = utf8Tail[i]
            chunk.copyInto(merged, utf8Tail.size)
            utf8Tail.clear()
            decodeInto(merged)
        }
    }

    private fun decodeInto(bytes: ByteArray) {
        var i = 0
        while (i < bytes.size) {
            val step = decodeStep(bytes, i)
            if (step == null || !onCodePoint(step.cp, step.consumed)) break
            i += step.consumed
        }
    }

    /**
     * Decode exactly one UTF-8 sequence at [i]. Returns null when the parse
     * cannot proceed (incomplete sequence buffered in [utf8Tail], or failure).
     */
    private fun decodeStep(
        bytes: ByteArray,
        i: Int,
    ): Utf8Step? {
        val first = bytes[i].toInt() and 0xFF
        val length = sequenceLength(first)
        val complete = length in 1..4 && i + length <= bytes.size
        if (!complete) {
            if (length == 0) {
                fail("malformed utf8 leading byte")
            } else {
                for (b in i until bytes.size) utf8Tail += bytes[b]
            }
            return null
        }
        val cp = assembleCodePoint(bytes, i, length)
        return if (cp >= minCodePoint(length) && cp <= MAX_CODE_POINT && cp !in 0xD800..0xDFFF) {
            Utf8Step(cp, length)
        } else {
            fail("malformed utf8 sequence")
            null
        }
    }

    /** Assembled code point of the sequence at [i], or -1 for a bad continuation byte. */
    private fun assembleCodePoint(
        bytes: ByteArray,
        i: Int,
        length: Int,
    ): Int {
        val first = bytes[i].toInt() and 0xFF
        var cp =
            when (length) {
                2 -> first and 0x1F
                3 -> first and 0x0F
                4 -> first and 0x07
                else -> first
            }
        for (j in 1 until length) {
            val b = bytes[i + j].toInt() and 0xFF
            if (b and 0xC0 != 0x80) return -1
            cp = (cp shl 6) or (b and 0x3F)
        }
        return cp
    }

    private companion object {
        const val MAX_CODE_POINT = 0x10FFFF

        fun sequenceLength(leading: Int): Int =
            when {
                leading and 0x80 == 0 -> 1
                leading and 0xE0 == 0xC0 -> 2
                leading and 0xF0 == 0xE0 -> 3
                leading and 0xF8 == 0xF0 -> 4
                else -> 0
            }

        fun minCodePoint(length: Int): Int =
            when (length) {
                2 -> 0x80
                3 -> 0x800
                4 -> 0x1_0000
                else -> 0
            }
    }

    private class Utf8Step(
        val cp: Int,
        val consumed: Int,
    )
}

/** One complete SSE event: [type] (the `event:` field or `message`) and [data] (joined `data:` fields). */
public data class SseEvent(
    public val type: String,
    public val data: String,
)
