package com.hilex.extensions.documents

import org.xml.sax.Attributes

/** Recognize inert pagination fields, including instructions split across runs. Don't evaluate fields. */
internal class CachedFieldGuard {
    private var instruction: StringBuilder? = null
    private var inText = false
    private var inResult = false

    fun start(
        tag: String,
        attrs: Attributes,
    ) {
        when (tag) {
            "fldSimple" -> {
                safe(attrs.getValue(DocxNamespaces.WORD, "instr").orEmpty())
            }

            "fldChar" -> {
                when (attrs.getValue(DocxNamespaces.WORD, "fldCharType")) {
                    "begin" -> {
                        checkDocument(instruction == null && !inResult, UNSUPPORTED)
                        instruction = StringBuilder()
                    }

                    "separate" -> {
                        safe(instruction?.toString().orEmpty())
                        instruction = null
                        inResult = true
                    }

                    "end" -> {
                        if (!inResult) safe(instruction?.toString().orEmpty())
                        instruction = null
                        inResult = false
                    }

                    else -> {
                        throw DocumentException(UNSUPPORTED)
                    }
                }
            }

            "instrText" -> {
                checkDocument(instruction != null, UNSUPPORTED)
                inText = true
            }
        }
    }

    fun characters(
        chars: CharArray,
        start: Int,
        length: Int,
    ) {
        if (inText) {
            val value = checkNotNull(instruction)
            checkDocument(length <= 256 - value.length, UNSUPPORTED)
            value.append(chars, start, length)
        }
    }

    fun end(tag: String) {
        if (tag == "instrText") inText = false
        if (tag == "p") checkDocument(instruction == null && !inResult, UNSUPPORTED)
    }

    private fun safe(value: String) = checkDocument(PAGINATION.matches(value.trim()), UNSUPPORTED)

    private companion object {
        const val UNSUPPORTED = "UNSUPPORTED_EDIT"
        val PAGINATION =
            Regex(
                "(?:PAGE|NUMPAGES|SECTIONPAGES)(?:\\s+\\\\\\*\\s+(?:MERGEFORMAT|ARABIC|ROMAN))*",
                RegexOption.IGNORE_CASE,
            )
    }
}
