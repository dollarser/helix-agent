package com.hilex.extensions.documents

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

object OfficeTextTool {
    const val NAME = "documents_edit"
    private const val LEAF = "^[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} _().-]{0,95}\\.(docx|pptx)$"
    private const val EDIT_INSTRUCTIONS =
        "Use the path and sourceSha256 from documents_inspect. location is a 1-based documents_read DOCX block " +
            "(paragraph or table row) or PPTX slide. Replace unique inline oldText with matching formatting " +
            "using single-line newText (empty to delete)."
    private val leaf = Regex(LEAF)

    fun outputLeaf(filename: String) = filename.also { require(leaf.matches(it)) }

    fun descriptor() =
        documentExportDescriptor(
            NAME,
            "Edit DOCX or PPTX text. Omit filename or use the source leaf name to edit path in place. " +
                "A different unused filename creates a matching-format copy in scope:app:output/. $EDIT_INSTRUCTIONS",
            buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                putJsonObject("properties") {
                    putJsonObject("path") {
                        put("description", "Authorized source path from inspect.")
                        put("type", "string")
                        put("minLength", 1)
                        put("maxLength", 4096)
                    }
                    putJsonObject("sourceSha256") {
                        put("description", "Source digest returned by inspect.")
                        put("type", "string")
                        put("pattern", "^[a-f0-9]{64}$")
                    }
                    putJsonObject("filename") {
                        put("description", "An unused name for a copy, or the source name to edit in place.")
                        put("type", "string")
                        put("minLength", 1)
                        put("maxLength", 4096)
                        put("pattern", "^[^/\\\\]+$")
                    }
                    putJsonObject("location") {
                        put("description", "1-based DOCX body block or PPTX slide from read.")
                        put("type", "integer")
                        put("minimum", 1)
                        put("maximum", Int.MAX_VALUE)
                    }
                    for (key in listOf("oldText", "newText")) {
                        putJsonObject(key) {
                            val usage =
                                if (key ==
                                    "oldText"
                                ) {
                                    "Unique inline text to replace."
                                } else {
                                    "Replacement, empty to delete."
                                }
                            put("description", usage)
                            put("type", "string")
                            put("minLength", if (key == "oldText") 1 else 0)
                            put("maxLength", 4096)
                        }
                    }
                }
                putJsonArray("required") {
                    listOf("path", "sourceSha256", "location", "oldText", "newText").forEach(::add)
                }
            },
            setOf("edit Word text", "edit PowerPoint slide", "modify original in place", "edit copy"),
            requiresArtifact = false,
        )
}
