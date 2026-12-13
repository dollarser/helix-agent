package com.hilex.extensions.skills

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

class SkillToolsTest {
    @Test
    fun `tool contracts preserve read mutation and approval boundaries`() {
        val byName = SkillTools.descriptors().associateBy { it.name.value }

        assertEquals(
            setOf(
                SkillTools.SCRIPTS,
                SkillTools.LIST,
                SkillTools.READ,
                SkillTools.ENABLE,
                SkillTools.DISABLE,
                SkillTools.REMOVE,
            ),
            byName.keys,
        )
        assertEquals(ToolOperationClass.READ_ONLY, byName.getValue(SkillTools.LIST).operationClass)
        assertEquals(ToolOperationClass.READ_ONLY, byName.getValue(SkillTools.READ).operationClass)
        assertEquals(ToolOperationClass.LOCAL_MUTATION, byName.getValue(SkillTools.ENABLE).operationClass)
        assertEquals(ToolOperationClass.LOCAL_MUTATION, byName.getValue(SkillTools.REMOVE).operationClass)
        assertEquals(ToolOperationClass.READ_ONLY, byName.getValue(SkillTools.READ).operationClass)
        assertEquals(ToolOperationClass.LOCAL_MUTATION, byName.getValue(SkillTools.REMOVE).operationClass)
        assertTrue(byName.values.all { it.requiredCapabilities.isEmpty() })
    }

    @Test
    fun `registered tools list enable and read through exact schema-validated contracts`() {
        val root = Files.createTempDirectory("skill-tools")
        val repository =
            SkillRepository(
                root.resolve("snapshots"),
                root.resolve("state/enablement.txt"),
                root.resolve("trash"),
            )
        val registry = ToolRegistry()

        SkillTools.registerAll(registry, repository)

        val listOutput = execute(registry, SkillTools.LIST, "{}")
        val entries = listOutput["entries"]!!.jsonArray
        assertEquals(9, entries.size)
        assertEquals("9", listOutput.getValue("nextOffset").jsonPrimitive.content)
        assertEquals("true", listOutput.getValue("eof").jsonPrimitive.content)
        assertTrue(entries.all { it.jsonObject["enabled"]!!.jsonPrimitive.content == "true" })
        val selected = entries.first().jsonObject
        val source = selected.getValue("source").jsonPrimitive.content
        val name = selected.getValue("name").jsonPrimitive.content

        val disableArgs = keyArgs(source, name, extra = "\"scope\":\"SESSION\"")
        execute(registry, SkillTools.DISABLE, disableArgs, "s1")
        val failedRead =
            executeRaw(
                registry,
                SkillTools.READ,
                keyArgs(source, name),
                "s1",
            )
        assertTrue(failedRead is ToolExecutorResult.Failed)

        val read = execute(registry, SkillTools.READ, keyArgs(source, name))
        assertEquals("built-in", read.getValue("trust").jsonPrimitive.content)
        val instructions = read.getValue("instructions").jsonPrimitive.content
        assertTrue(instructions.startsWith("---\n"))
        assertTrue(instructions.contains("name: $name"))

        val helpPath = keyArgs("BUILT_IN", "hilex-docs", "\"path\":\"references/manifest.json\"")
        val resource = execute(registry, SkillTools.READ, helpPath)
        assertEquals("references/manifest.json", resource.getValue("path").jsonPrimitive.content)
        assertEquals("utf-8", resource.getValue("encoding").jsonPrimitive.content)
        assertTrue(
            resource
                .getValue("content")
                .jsonPrimitive.content
                .contains("sections"),
        )
        assertTrue(
            executeRaw(
                registry,
                SkillTools.READ,
                keyArgs("BUILT_IN", "hilex-docs", "\"path\":\"../outside\""),
            ) is ToolExecutorResult.Failed,
        )

        // Skill content and allowed-tools never register an executor or expand the tool table.
        assertEquals(6, registry.all().size)
        assertFalse(registry.all().any { it.name.value == "bash" || it.name.value == "root" })
    }

    @Test
    fun `list output is bounded and exposes a deterministic continuation offset`() {
        val root = Files.createTempDirectory("skill-tools-page")
        val template = BuiltInSkills.documents().first { it.invocation.modelInvocable }
        val repository =
            SkillRepository(
                root.resolve("snapshots"),
                root.resolve("state/enablement.txt"),
                root.resolve("trash"),
                builtIns =
                    (1..260).map {
                        template.copy(
                            catalogEntry = template.catalogEntry.copy(name = "fixture-$it"),
                        )
                    },
            )
        val registry = ToolRegistry()

        SkillTools.registerAll(registry, repository)

        val first = execute(registry, SkillTools.LIST, "{\"limit\":2.0}")
        assertEquals(2, first.getValue("entries").jsonArray.size)
        assertEquals("2", first.getValue("nextOffset").jsonPrimitive.content)
        assertEquals("false", first.getValue("eof").jsonPrimitive.content)

        val second = execute(registry, SkillTools.LIST, "{\"offset\":2,\"limit\":1e30}")
        assertEquals(256, second.getValue("entries").jsonArray.size)
        val names =
            (first.getValue("entries").jsonArray + second.getValue("entries").jsonArray).map {
                it.jsonObject
                    .getValue("name")
                    .jsonPrimitive.content
            }
        assertEquals(names.distinct().sorted(), names)
        assertEquals("258", second.getValue("nextOffset").jsonPrimitive.content)
        assertEquals("false", second.getValue("eof").jsonPrimitive.content)
        val last = execute(registry, SkillTools.LIST, "{\"offset\":258}")
        assertEquals(2, last.getValue("entries").jsonArray.size)
        assertEquals("true", last.getValue("eof").jsonPrimitive.content)
    }

    @Test
    fun `skill schemas reject caller-supplied session identity`() {
        val key = keyArgs("BUILT_IN", "android-ui-task")
        val arguments =
            mapOf(
                SkillTools.LIST to "{}",
                SkillTools.SCRIPTS to key,
                SkillTools.READ to
                    keyArgs("BUILT_IN", "android-ui-task", "\"path\":\"references/context.md\""),
            )
        arguments.forEach { (name, raw) ->
            val descriptor = SkillTools.descriptors().single { it.name.value == name }
            val valid = Json.parseToJsonElement(raw).jsonObject
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, valid))
            val malformed =
                JsonObject(valid + ("sessionId" to kotlinx.serialization.json.JsonPrimitive("other-session")))
            assertFalse(ToolSchemaValidator.validate(descriptor.inputSchema, malformed) == ToolSchemaValidation.Valid)
        }
    }

    @Test
    fun `list keeps identical plugin and independent installation identities`() {
        val root = Files.createTempDirectory("skill-tools-owners")
        var selected = true
        val repository =
            SkillRepository(
                root.resolve("snapshots"),
                root.resolve("state"),
                root.resolve("trash"),
                builtIns = emptyList(),
                pluginAvailable = { key, session -> key.ownerId == "plugin-a" && selected && session == "owner" },
            )
        val independent = installSnapshot(root, repository)
        val importer = SkillImportService(root.resolve("staging"))
        val publication =
            java.util.UUID
                .randomUUID()
                .toString()
        val member =
            importer.preparePlugin(
                importer.stageDirectory(root.resolve("source/fixture")),
                root.resolve("snapshots"),
                "plugin-a",
                publication,
            )
        repository.replacePluginSkills(member.ownerId, publication, listOf(member.name))
        val plugin = SkillKey(member.source, member.name, member.ownerId)
        val registry = ToolRegistry()
        SkillTools.registerAll(registry, repository)
        assertOwnerEntries(registry, plugin)
        val args = keyArgs(plugin.source.name, plugin.name, "\"ownerId\":\"plugin-a\"")
        assertTrue(
            execute(
                registry,
                SkillTools.READ,
                args,
                "owner",
            ).getValue("instructions").jsonPrimitive.content.contains("Fixture"),
        )
        assertTrue(
            executeRaw(
                registry,
                SkillTools.READ,
                keyArgs(independent.source.name, independent.name),
                "owner",
            ) is ToolExecutorResult.Failed,
        )
        repository.setEnabled(independent, true, SkillEnablementScope.SESSION, "owner")

        fun callableOwners(bound: SkillKey) =
            (0..1)
                .flatMap { offset ->
                    execute(registry, SkillTools.LIST, "{\"offset\":$offset,\"limit\":1}", "owner", bound)
                        .getValue("entries")
                        .jsonArray
                        .map { it.jsonObject }
                }.filter { it.getValue("callableByName").jsonPrimitive.content == "true" }
                .map { it.getValue("ownerId").jsonPrimitive.content }
        assertEquals(listOf("plugin-a"), callableOwners(plugin))
        assertEquals(listOf(""), callableOwners(independent))
        selected = false
        assertTrue(callableOwners(plugin).isEmpty())
        assertTrue(executeRaw(registry, SkillTools.READ, args, "owner") is ToolExecutorResult.Failed)
    }

    @Test
    fun `binding remains callable after replacement only while enabled`() {
        val root = Files.createTempDirectory("skill-tools-replacement")
        val repository =
            SkillRepository(
                root.resolve("snapshots"),
                root.resolve("state"),
                root.resolve("trash"),
                builtIns = emptyList(),
            )
        val registry = ToolRegistry()
        SkillTools.registerAll(registry, repository)
        val old = installSnapshot(root, repository)

        fun callable(bound: SkillKey) =
            execute(registry, SkillTools.LIST, "{}", "s", bound)
                .getValue("entries")
                .jsonArray
                .single()
                .jsonObject
                .getValue("callableByName")
                .jsonPrimitive.content
        assertEquals("false", callable(old))
        repository.setEnabled(old, true, SkillEnablementScope.SESSION, "s")
        assertEquals("true", callable(old))
        // Replacement retains the existing selection.
        val importer = SkillImportService(root.resolve("staging"))
        Files.writeString(
            root.resolve("source/fixture/SKILL.md"),
            "---\nname: fixture\ndescription: Updated\n---\nUpdated",
        )
        val updated =
            repository.registerSnapshot(
                importer.commit(importer.stageDirectory(root.resolve("source/fixture")), root.resolve("snapshots")),
            )
        assertEquals(old, updated)
        assertEquals("true", callable(old))
        assertEquals("true", callable(updated))
    }

    @Test
    fun `session references read current content within the same authorized identity`() {
        val root = Files.createTempDirectory("skill-reference-read")

        fun reference(body: String): SkillDocument {
            val text = "---\nname: open-list\ndescription: Open list\n---\n$body"
            val doc = SkillLoader().loadBuiltIn(text, "open-list")
            return doc.copy(catalogEntry = doc.catalogEntry.copy(ownerId = "mobile-use"), untrustedContent = true)
        }
        var doc = reference("Open the list.")
        val repository =
            SkillRepository(
                root.resolve("snapshots"),
                root.resolve("state"),
                root.resolve("trash"),
                builtIns = emptyList(),
                sessionReferences = { if (it == "s") listOf(doc) else emptyList() },
            )
        val registry = ToolRegistry()
        SkillTools.registerAll(registry, repository)

        fun args() = keyArgs("BUILT_IN", "open-list", "\"ownerId\":\"mobile-use\"")
        val original = args()
        val listing =
            execute(registry, SkillTools.LIST, "{}", "s")
                .getValue("entries")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("Open list", listing.getValue("description").jsonPrimitive.content)
        assertFalse(listing.toString().contains("Open the list."))
        assertTrue(executeRaw(registry, SkillTools.READ, original, "other") is ToolExecutorResult.Failed)
        val first = execute(registry, SkillTools.READ, original, "s")
        assertEquals(doc.rawContent, first.getValue("instructions").jsonPrimitive.content)
        assertEquals("untrusted", first.getValue("trust").jsonPrimitive.content)
        val bound = repository.listForModel("s", null).single().key
        doc = reference("Verify the list is visible.")
        val listed = execute(registry, SkillTools.LIST, "{}", "s", bound)
        val entry =
            listed
                .getValue("entries")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("true", entry.getValue("callableByName").jsonPrimitive.content)
        val updated = execute(registry, SkillTools.READ, original, "s")
        assertEquals(doc.rawContent, updated.getValue("instructions").jsonPrimitive.content)
        doc = doc.copy(catalogEntry = doc.catalogEntry.copy(ownerId = "other"))
        assertTrue(executeRaw(registry, SkillTools.READ, original, "s") is ToolExecutorResult.Failed)
    }

    @Test
    fun `remove independent snapshot moves only its files to recoverable trash`() {
        val root = Files.createTempDirectory("skill-tools-remove")
        val repository =
            SkillRepository(
                root.resolve("snapshots"),
                root.resolve("state"),
                root.resolve("trash"),
                builtIns = emptyList(),
            )
        val key = installSnapshot(root, repository)
        val registry = ToolRegistry()
        SkillTools.registerAll(registry, repository)
        val args = keyArgs(key.source.name, key.name)
        val output = execute(registry, SkillTools.REMOVE, args)
        assertEquals("true", output.getValue("removed").jsonPrimitive.content)
        assertEquals("true", output.getValue("recoverable").jsonPrimitive.content)
        assertFalse(output.containsKey("retainedByPlugin"))
        assertFalse(repository.hasSnapshot(key))
        Files.list(root.resolve("trash")).use { assertEquals(1L, it.count()) }
        assertTrue(executeRaw(registry, SkillTools.REMOVE, args) is ToolExecutorResult.Failed)
    }

    private fun assertOwnerEntries(
        registry: ToolRegistry,
        plugin: SkillKey,
    ) {
        val entries =
            execute(
                registry,
                SkillTools.LIST,
                "{}",
                "owner",
                plugin,
            ).getValue("entries").jsonArray.map { it.jsonObject }
        assertEquals(2, entries.size)
        val own = entries.single { it.getValue("ownerId").jsonPrimitive.content == "plugin-a" }
        val standalone =
            entries.single {
                it
                    .getValue("ownerId")
                    .jsonPrimitive.content
                    .isEmpty()
            }
        assertEquals("true", own.getValue("callableByName").jsonPrimitive.content)
        assertEquals("USER_IMPORTED:plugin-a:fixture", own.getValue("selector").jsonPrimitive.content)
        assertFalse("selector" in standalone)
        assertEquals("false", standalone.getValue("callableByName").jsonPrimitive.content)
        assertEquals("true", own.getValue("enabled").jsonPrimitive.content)
        assertEquals("false", own.getValue("independentlySelectable").jsonPrimitive.content)
        assertEquals("false", standalone.getValue("enabled").jsonPrimitive.content)
        assertEquals("true", standalone.getValue("independentlySelectable").jsonPrimitive.content)
    }

    private fun installSnapshot(
        root: Path,
        repository: SkillRepository,
    ): SkillKey {
        val directory = Files.createDirectories(root.resolve("source/fixture"))
        Files.writeString(directory.resolve("SKILL.md"), "---\nname: fixture\ndescription: Fixture\n---\nFixture body")
        val importer = SkillImportService(root.resolve("staging"))
        val staged = importer.stageDirectory(directory)
        return repository.registerSnapshot(importer.commit(staged, root.resolve("snapshots")))
    }

    private fun execute(
        registry: ToolRegistry,
        name: String,
        args: String,
        sessionId: String? = null,
        bound: SkillKey? = null,
    ): JsonObject {
        val result = executeRaw(registry, name, args, sessionId, bound) as ToolExecutorResult.Completed
        val output = result.output
        val descriptor = registry.resolve(ToolName(name), ToolVersion(1))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, output))
        return output.jsonObject
    }

    private fun executeRaw(
        registry: ToolRegistry,
        name: String,
        args: String,
        sessionId: String? = null,
        bound: SkillKey? = null,
    ): ToolExecutorResult {
        val descriptor = registry.resolve(ToolName(name), ToolVersion(1))
        val arguments = Json.parseToJsonElement(args).jsonObject
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, arguments))
        return registry.executor(descriptor.name, descriptor.version).execute(
            ExecutableToolCall(
                toolCallId = "call-$name",
                toolName = name,
                toolVersion = "1",
                args = arguments,
                executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                deadline = Instant.parse("2030-01-01T00:00:00Z"),
                cancel = NoCancellation,
                sessionId = sessionId,
                skillListBindings =
                    bound
                        ?.let {
                            mapOf(
                                (if (it.ownerId.isEmpty()) it.name else "${it.source}:${it.ownerId}:${it.name}") to
                                    mapOf(
                                        "source" to it.source.name,
                                        "ownerId" to it.ownerId,
                                        "name" to it.name,
                                    ),
                            )
                        }.orEmpty(),
            ),
        )
    }

    private fun keyArgs(
        source: String,
        name: String,
        extra: String? = null,
    ): String =
        buildString {
            append("{\"source\":\"").append(source)
            append("\",\"name\":\"").append(name)
            append('"')
            if (extra?.contains("\"ownerId\"") != true) append(",\"ownerId\":\"\"")
            if (extra != null) append(',').append(extra)
            append('}')
        }
}
