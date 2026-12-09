package com.hilex.app.proot

import com.hilex.app.application.tools.FileToolArguments
import com.hilex.app.application.tools.SkillReadArguments
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolVersion
import com.hilex.core.workspace.FileScopePath
import com.hilex.extensions.skills.SkillEnablementScope
import com.hilex.extensions.skills.SkillImportService
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillRepository
import com.hilex.extensions.skills.SkillSource
import com.hilex.runtime.proot.core.ScriptBundleTree
import com.hilex.runtime.proot.ipc.ProotJobCommand
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.Instant

class SkillScriptRunToolTest {
    @Test fun modelChoosesScriptAndArgumentsWhileHostPinsSnapshotAndDirectory() {
        val registry = ToolRegistry()
        val root = Files.createTempDirectory("skill-run-contract")
        val repository = SkillRepository(root.resolve("snapshots"), root.resolve("state/config"), root.resolve("trash"))
        SkillScriptRunTool.register(registry, repository, { _, _ -> error("unexpected execution") }, { it })
        val key = SkillKey(SkillSource.USER_IMPORTED, "demo", "a".repeat(64), "owner")
        val descriptor = registry.resolve(ToolName("skills_run"), ToolVersion(1))
        val request = ToolModelSchemaProjection.project(descriptor, mapOf("demo" to key))
        val schema = Json.parseToJsonElement(request.inputSchemaJson).jsonObject
        assertEquals(listOf("skill", "path").map(::JsonPrimitive), schema["required"])
        val fields = schema.getValue("properties").jsonObject
        assertFalse("enum" in fields.getValue("skill").jsonObject)
        assertFalse("maxItems" in fields.getValue("args").jsonObject)
        val model = """{"skill":"demo","path":"scripts/run.py","args":["two words"]}"""
        val directory = FileScopePath("fixture", "project")
        val bound = FileToolArguments.bindRequest(SkillReadArguments.bind(request, model), directory, "skills_run")
        val args = Json.parseToJsonElement(bound).jsonObject
        assertEquals(key.snapshotHash, args.getValue("snapshotHash").jsonPrimitive.content)
        assertEquals(key.ownerId, args.getValue("ownerId").jsonPrimitive.content)
        assertEquals(directory.toModelReference(), args.getValue("workspace").jsonPrimitive.content)
        assertEquals("scripts/run.py", args.getValue("path").jsonPrimitive.content)
        assertEquals(listOf(JsonPrimitive("two words")), args["args"])
    }

    @Suppress("LongMethod") // One pinned import/enable/run/tamper lifecycle shares the same immutable identity.
    @Test
    fun pinnedResourcesAndArgumentArraysUseTheExistingRunnerWithoutSourceWriteback() {
        val root = Files.createTempDirectory("skill-run-fixture")
        val source = root.resolve("demo")
        Files.createDirectories(source.resolve("scripts"))
        Files.writeString(source.resolve("SKILL.md"), "---\nname: demo\ndescription: synthetic\n---\nFixture")
        Files.writeString(source.resolve("scripts/run.py"), "print('synthetic')")
        val imports = SkillImportService(root.resolve("staging"))
        val snapshot = imports.commit(imports.stageDirectory(source), root.resolve("snapshots"))
        val repository = SkillRepository(root.resolve("snapshots"), root.resolve("state/config"), root.resolve("trash"))
        val key = repository.registerSnapshot(snapshot)
        val registry = ToolRegistry()
        val captured = mutableListOf<LinuxRunTool.ParsedLinuxCall>()
        SkillScriptRunTool.register(registry, repository, { call, _ ->
            captured.add(call)
            ToolExecutorResult.Completed(buildJsonObject { put("fixture", true) })
        }, { it })
        val args =
            buildJsonObject {
                put("source", key.source.name)
                put("name", key.name)
                put("snapshotHash", key.snapshotHash)
                put("path", "scripts/run.py")
                put("args", JsonArray(listOf("", "a; echo no", "中文").map(::JsonPrimitive)))
            }
        val call =
            ExecutableToolCall(
                "fixture",
                "skills_run",
                "1",
                args,
                ExecutionTargetType.LOCAL_PROOT,
                Instant.now().plusSeconds(30),
                NoCancellation,
                "session",
                "turn",
            )
        val executor = registry.executor(ToolName("skills_run"), ToolVersion(1))
        assertTrue(executor.execute(call) is ToolExecutorResult.Failed)
        assertTrue(captured.isEmpty())
        repository.setEnabled(key, true, SkillEnablementScope.SESSION, "session")
        assertTrue(executor.execute(call) is ToolExecutorResult.Completed)
        val parsed = captured.single()
        val argv = (parsed.command as ProotJobCommand.Argv).arguments
        assertEquals(listOf("", "a; echo no", "中文"), argv.takeLast(3))
        assertEquals("skills_run", parsed.originalToolName)
        val copied = root.resolve("runtime-copy").toFile()
        ScriptBundleTree.copyVerified(snapshot.directory.toFile(), copied, key.snapshotHash)
        copied.resolve("scripts/run.py").writeText("modified only execution resources")
        assertEquals("print('synthetic')", Files.readString(snapshot.directory.resolve("scripts/run.py")))
        Files.writeString(snapshot.directory.resolve("scripts/run.py"), "changed snapshot")
        assertTrue(executor.execute(call) is ToolExecutorResult.Failed)
        assertEquals(1, captured.size)
        assertThrows(IllegalStateException::class.java) {
            ScriptBundleTree.copyVerified(
                snapshot.directory.toFile(),
                root.resolve("changed-copy").toFile(),
                key.snapshotHash,
            )
        }
        repository.setEnabled(key, false, SkillEnablementScope.SESSION, "session")
        assertFalse(repository.list("session").single { it.key == key }.enabled)
    }
}
