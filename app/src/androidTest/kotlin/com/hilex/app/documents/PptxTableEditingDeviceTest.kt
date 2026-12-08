package com.hilex.app.documents

import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.extensions.documents.DocumentException
import com.hilex.extensions.documents.DocumentSnapshot
import com.hilex.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Files
import java.time.Instant

class PptxTableEditingDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun isolatedEditorRejectsDuplicateAndReopensUniqueCellInOriginalColumn() {
        val context = instrumentation.targetContext
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "slide-table-").toFile()
        try {
            val source = folder.resolve("source.pptx")
            val result = folder.resolve("edited.pptx")
            writePptxTableFixture(source)
            val before = source.readBytes()
            val reader = AndroidDocumentParser(context) { _, _ -> result }

            fun edit(old: String) {
                val args =
                    buildJsonObject {
                        put("location", 2)
                        put("oldText", old)
                        put("newText", "90")
                    }
                reader.editOffice(call("documents_edit", args), source, result, "pptx")
            }
            assertEquals("AMBIGUOUS_MATCH", assertThrows(DocumentException::class.java) { edit("Indigo slide 2") }.code)
            assertEquals(0L, result.length())
            edit("80")
            val snapshot = DocumentSnapshot("fixture", "scope:test:edited.pptx", "a".repeat(64), "pptx")
            val page = reader.parse(call("documents_read", JsonObject(emptyMap())), snapshot, "read")
            val slide =
                page.metadata
                    .getValue("slides")
                    .jsonArray
                    .get(1)
                    .jsonObject
            assertEquals("Indigo slide 2\nIndigo slide 2\t\t90", slide.getValue("text").jsonPrimitive.content)
            assertArrayEquals(before, source.readBytes())
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun call(
        name: String,
        args: JsonObject,
    ) = ExecutableToolCall(
        "slide-table",
        name,
        "1",
        args,
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.now().plusSeconds(30),
        NoCancellation,
    )
}
