package com.hilex.core.storage.internal

internal fun escapeJsonString(value: String): String =
    buildString(value.length) {
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                else -> if (char < ' ') append("\\u${char.code.toString(16).padStart(4, '0')}") else append(char)
            }
        }
    }
