package com.helix.app.application.tools

import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ScopeNotAvailable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class AbsoluteFileToolPathTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun sharedFileUsesVolumeIdentityRegardlessOfWorkingDirectory() {
        val volume = temp.newFolder("volume").toPath().toRealPath()
        val outer = Files.createDirectory(volume.resolve("Invoices"))
        val inner = Files.createDirectory(outer.resolve("inner"))
        val resolver =
            AbsoluteFileToolPath({ mapOf("volume" to volume) }, { error("Not an alias") }) {
                error("Volume paths resolve independently of the working directory")
            }
        val current = FileScopePath("outer", "inner")
        val saf = FileScopePath("saf", "")
        val path = inner.resolve("space 文件.txt").toString()
        val original =
            buildJsonObject {
                put("path", path)
                put("oldText", path)
                put("newText", "../literal")
            }
        val bound = FileToolArguments.normalize(original, current, "edit", resolver)
        assertEquals(original["oldText"], bound["oldText"])
        assertEquals(original["newText"], bound["newText"])
        assertEquals(JsonPrimitive("scope:volume:Invoices/inner/space 文件.txt"), bound["path"])
        assertEquals(bound, FileToolArguments.normalize(bound, saf, "edit"))
        assertEquals(FileScopePath("volume", "Invoices/inner/space 文件.txt"), resolver.bind(path, saf))
    }

    @Test fun invalidTargetsRemainRejectedEvenIfSessionLaterChanges() {
        val root = temp.newFolder("project").toPath().toRealPath()
        val outside = temp.newFolder("project-sibling").toPath().toRealPath()
        Files.createSymbolicLink(root.resolve("jump"), outside)
        val resolver = AbsoluteFileToolPath({ emptyMap() }, { error("Not an alias") }) { root }
        val dir = FileScopePath("workspace", "")
        val paths =
            listOf(
                "$root/jump/file",
                "$root/x/../safe",
                "$root/.helix/file",
                "$outside/file",
                "/etc/passwd",
                "content://provider/document/x",
                "file://$root/note",
                "$root/${"a".repeat(256)}",
            )
        for (path in paths) {
            val raw = buildJsonObject { put("path", path) }.toString()
            assertEquals(raw, FileToolArguments.bindRequest(raw, dir, "read", resolver))
            assertThrows(IllegalArgumentException::class.java) {
                FileToolArguments.normalize(Json.parseToJsonElement(raw).jsonObject, FileScopePath("later", ""), "read")
            }
        }
        val stale =
            AbsoluteFileToolPath(
                { emptyMap() },
                { root },
                { throw ScopeNotAvailable("stale") },
            )
        assertThrows(ScopeNotAvailable::class.java) { stale.bind(root.toString(), dir) }
    }
}
