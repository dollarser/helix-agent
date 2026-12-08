package com.hilex.app.terminal

import com.hilex.app.internal.LineStore

/** Four reusable display slots. Execution UUIDs, process identity and retained audit stay separate. */
internal class TerminalWindowSlots(
    private val store: LineStore,
) {
    fun present(states: List<ManualTerminal.State>): List<ManualTerminal.State> =
        synchronized(lock) {
            val available = states.filter { it.canConnect }.distinctBy { it.sessionId }
            require(available.size <= CAPACITY) { "CAPACITY_FULL" }
            val saved = savedLines()
            val slots = decode(saved).filterKeys { id -> available.any { it.sessionId == id } }.toMutableMap()
            available.forEach { state ->
                if (state.sessionId !in slots) {
                    slots[state.sessionId] = (1L..CAPACITY.toLong()).first { it !in slots.values }
                }
            }
            val replacement =
                listOf("1") + slots.entries.sortedBy { it.value }.flatMap { listOf(it.key, it.value.toString()) }
            if (saved != replacement) {
                store.setLines(KEY, replacement)
                check(store.lines(KEY) == replacement) { "Terminal windows could not be persisted" }
            }
            available.map { it.copy(displayNumber = slots.getValue(it.sessionId)) }
        }

    fun number(sessionId: String): Long? = synchronized(lock) { decode(savedLines())[sessionId] }

    private fun savedLines(): List<String> =
        try {
            store.lines(KEY)
        } catch (_: ClassCastException) {
            // SharedPreferences contains a non-string value for this display-only key.
            emptyList()
        }

    private fun decode(lines: List<String>): Map<String, Long> {
        val slots = mutableMapOf<String, Long>()
        if (lines.firstOrNull() == "1" && lines.size % 2 == 1) {
            for ((id, rawNumber) in lines.drop(1).chunked(2)) {
                val number = rawNumber.toLongOrNull() ?: 0L
                val validId = id.isNotBlank() && '\n' !in id && id !in slots
                val validNumber = number in 1L..CAPACITY.toLong() && number !in slots.values
                if (!validId || !validNumber) return emptyMap()
                slots[id] = number
            }
        }
        return slots
    }

    private companion object {
        const val KEY = "windows"
        const val CAPACITY = 4
        val lock = Any()
    }
}
