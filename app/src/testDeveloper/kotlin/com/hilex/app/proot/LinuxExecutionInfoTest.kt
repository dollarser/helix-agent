package com.hilex.app.proot

import com.hilex.runtime.proot.ipc.ProotJobCommand
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxExecutionInfoTest {
    @Test fun inPlaceReportsOriginalReferencesWithoutSnapshotNamesOrOutputConvention() {
        val info =
            linuxExecutionInfo(
                call(listOf("scope:ws:project/src/main.kt")).copy(
                    workspaceReference = "scope:ws:project",
                ),
                "job",
            )
        assertEquals("in_place", info.getValue("mode").jsonPrimitive.content)
        assertEquals("true", info.getValue("writesAffectOriginalFiles").jsonPrimitive.content)
        assertEquals(
            "/workspace/src/main.kt",
            info
                .getValue("inputMapping")
                .jsonArray
                .single()
                .jsonObject
                .getValue("guestPath")
                .jsonPrimitive.content,
        )
        assertFalse(info.containsKey("outputArtifacts"))
    }

    private fun call(
        files: List<String>,
        cwd: String = "",
    ) = LinuxRunTool.ParsedLinuxCall(
        "call",
        "turn",
        "session",
        ProotJobCommand.Script("true"),
        cwd,
        emptyMap(),
        files,
        1000,
        workspaceReference = "scope:ws:",
    )

    @Test fun reportsDistinctOriginalPathsAndActualCwd() {
        val files = listOf("scope:ws:src/main.txt", "scope:ws:other/main.txt")
        val info = linuxExecutionInfo(call(files, "build"), "job")
        assertEquals("in_place", info["mode"]?.jsonPrimitive?.content)
        assertEquals("local-proot", info["environment"]?.jsonPrimitive?.content)
        assertEquals("/workspace/build", info["cwd"]?.jsonPrimitive?.content)
        val mappings = info.getValue("inputMapping").jsonArray
        assertEquals("/workspace/src/main.txt", mappings[0].jsonObject["guestPath"]?.jsonPrimitive?.content)
        assertEquals("/workspace/other/main.txt", mappings[1].jsonObject["guestPath"]?.jsonPrimitive?.content)
        assertEquals(files[1], mappings[1].jsonObject["source"]?.jsonPrimitive?.content)
        assertEquals("true", info["writesAffectOriginalFiles"]?.jsonPrimitive?.content)
        assertFalse(info.containsKey("outputImportTarget"))
        assertEquals("false", info["inputMappingTruncated"]?.jsonPrimitive?.content)
    }

    @Test fun absentImportDoesNotInventDestinationAndLargeMappingIsExplicitlyBounded() {
        val info = linuxExecutionInfo(call(List(64) { "scope:ws:${"中".repeat(100)}$it.txt" }), "job")
        assertFalse(info.containsKey("outputImportTarget"))
        assertEquals("64", info["inputCount"]?.jsonPrimitive?.content)
        assertEquals("true", info["inputMappingTruncated"]?.jsonPrimitive?.content)
        assertEquals("/workspace", info["cwd"]?.jsonPrimitive?.content)
        assertTrue(info.toString().toByteArray(Charsets.UTF_8).size < 4096)
    }
}
