package com.hilex.extensions.skills

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class BuiltInSkillsTest {
    @Test
    fun `generated workflows use current evidence and conditional follow-up reads`() {
        val skills = BuiltInSkills.documents().associate { it.catalogEntry.name to it.body }
        val recovery = skills.getValue("mcp-installer").substringAfter("After an uncertain outcome")
        for (fact in listOf("plugins_preview", "original path", "expectedHash", "nonempty installedId", "unresolved")) {
            assertTrue(fact, fact in recovery)
        }
        val creator = skills.getValue("skill-creator")
        for (fact in listOf("successful receipt", "ownerId", "snapshotHash", "skills_enable", "skills_read")) {
            assertTrue(fact, fact in creator)
        }
        assertTrue("skills_list for an uncertain result" in creator)
        val help = skills.getValue("hilex-docs")
        assertTrue("For ordinary help" in help && "When version or distribution affects the answer" in help)
        val research = skills.getValue("web-research")
        for (tool in listOf("web_search", "web_fetch", "http_fetch")) assertTrue(tool, tool in research)
    }

    @Test
    fun `help advertises exact resource arguments without caller prefix repair`() {
        val root = Files.createTempDirectory("help-paths")
        val repository = SkillRepository(root.resolve("snapshots"), root.resolve("state"), root.resolve("trash"))
        val key = repository.list().single { it.key.name == "hilex-docs" }.key
        val manifest =
            Json
                .parseToJsonElement(
                    repository.readResource(key, "references/manifest.json", "owned-session").content,
                ).jsonObject
        val advertised =
            manifest
                .getValue("sections")
                .jsonArray
                .flatMap { entry ->
                    val section = entry.jsonObject
                    listOf(section.getValue("path").jsonPrimitive.content) +
                        section
                            .getValue("translations")
                            .jsonObject.values
                            .map { it.jsonPrimitive.content }
                }.toSet()
        val indexed =
            listOf("references/index.md", "references/index.zh-CN.md")
                .flatMap { index ->
                    Regex("""\|\s*(references/[^|]+\.md)\s*\|""")
                        .findAll(repository.readResource(key, index, "owned-session").content)
                        .map { it.groupValues[1].trim() }
                        .toList()
                }.toSet()
        assertEquals(advertised, indexed)
        val mediaPath = "references/ffmpeg.md"
        assertTrue(mediaPath in advertised)
        for (index in listOf("references/index.md", "references/index.zh-CN.md")) {
            assertTrue(repository.readResource(key, index, "owned-session").content.contains(mediaPath))
        }
        val guide = repository.readResource(key, mediaPath, "owned-session").content
        assertTrue(guide.contains("/workspace"))
        assertTrue(guide.contains("ffprobe"))
        advertised.forEach { path ->
            assertTrue(path.startsWith("references/"))
            val resource = repository.readResource(key, path, "owned-session")
            assertEquals(path, resource.relativePath)
            assertTrue(resource.content.isNotBlank())
        }
    }

    @Test
    fun `help carries only supplied host facts and both language resources resolve`() {
        val identity = HilexHelpIdentity("preview-quote\"", 42, "developer", "com.hilex.validation.help", false)
        val help = BuiltInSkills.documents(helpIdentity = identity).single { it.catalogEntry.name == "hilex-docs" }
        val manifest = Json.parseToJsonElement(help.resources.getValue("references/manifest.json")).jsonObject
        assertEquals(identity.versionName, manifest.getValue("appVersion").jsonPrimitive.content)
        assertEquals("42", manifest.getValue("appVersionCode").jsonPrimitive.content)
        assertEquals("developer", manifest.getValue("distribution").jsonPrimitive.content)
        assertEquals(identity.applicationId, manifest.getValue("applicationId").jsonPrimitive.content)
        assertEquals("false", manifest.getValue("debuggable").jsonPrimitive.content)
        manifest.getValue("sections").jsonArray.forEach { item ->
            val section = item.jsonObject
            assertTrue(help.resources.containsKey(section.getValue("path").jsonPrimitive.content))
            val translations = section.getValue("translations").jsonObject
            val path =
                if (section.getValue("id").jsonPrimitive.content == "ffmpeg") {
                    assertTrue(translations.isEmpty())
                    "references/ffmpeg.md"
                } else {
                    translations.getValue("zh-CN").jsonPrimitive.content
                }
            val body = help.resources.getValue(path)
            assertTrue(body.startsWith("# "))
            assertTrue(help.resources.getValue("references/index.zh-CN.md").contains(path))
        }
        val unknown = Json.parseToJsonElement(HilexUserGuide.manifest(HilexHelpIdentity())).jsonObject
        assertEquals(JsonNull, unknown.getValue("appVersion"))
        assertEquals(JsonNull, unknown.getValue("distribution"))
        val other =
            BuiltInSkills
                .documents(helpIdentity = identity.copy(distribution = "consumer"))
                .single { it.catalogEntry.name == "hilex-docs" }
        assertFalse(help.catalogEntry.contentHash == other.catalogEntry.contentHash)
        assertEquals(HilexUserGuide.revision, helpRevision(manifest.toString()))
    }

    @Test
    fun `ships standalone skills without plugin-owned UI guidance`() {
        val documents = BuiltInSkills.documents()

        assertEquals(
            listOf(
                "data-transform",
                "hilex-docs",
                "mcp-installer",
                "notification-digest",
                "organize-files-preview",
                "repo-inspection",
                "skill-creator",
                "skill-installer",
                "web-research",
            ),
            documents.map { it.catalogEntry.name },
        )
        assertTrue(documents.all { it.catalogEntry.source == SkillSource.BUILT_IN })
        assertTrue(documents.all { it.body.isNotBlank() })
        assertTrue(documents.all { it.metadata["helix.built-in-version"] == "1" })
        assertTrue(documents.all { it.license == "Apache-2.0" })
        assertTrue(documents.all { it.allowedTools == null })
        assertFalse(documents.any { it.catalogEntry.name == "android-ui-task" })
        assertNull(documents.single { it.catalogEntry.name == "notification-digest" }.compatibility)
        val help = documents.single { it.catalogEntry.name == "hilex-docs" }
        assertTrue(help.resources.containsKey("references/manifest.json"))
        assertTrue(help.resources.containsKey("references/index.md"))
        assertTrue(help.resources.keys.any { it.startsWith("references/sections/") })
        assertTrue(help.resources.values.sumOf { it.toByteArray(Charsets.UTF_8).size } < 512 * 1024)
        val manifest = help.resources.getValue("references/manifest.json")
        assertEquals(HilexUserGuide.revision, helpRevision(manifest))
        assertTrue(!help.rawContent.contains("{{DOCS_REVISION}}"))
        assertTrue(help.rawContent.contains(HilexUserGuide.revision))
        assertEquals(
            help.resources.keys.count { it.startsWith("references/sections/") || it == "references/ffmpeg.md" },
            Regex("\"status\":\"implemented\"").findAll(manifest).count(),
        )
    }

    @Test
    fun `preview help requires explicit reset confirmation and distinguishes database from files`() {
        val channels = HilexUserGuide.resources.getValue("references/sections/channels.md")
        assertTrue(channels.contains("blocks opening the database until the user explicitly confirms a reset"))
        assertTrue(channels.contains("retaining files outside the database"))
        assertTrue(channels.contains("Diagnostic exports are not restorable app backups"))
        assertFalse(channels.contains("Incompatible database schemas are recreated"))
    }

    @Test
    fun `bundled help is readable only by enabled hash-pinned model skill`() {
        val root = Files.createTempDirectory("hilex-docs")
        val repository = SkillRepository(root.resolve("snapshots"), root.resolve("state"), root.resolve("trash"))
        val key = repository.list("session").single { it.key.name == "hilex-docs" }.key

        assertEquals(true, repository.listForModel("session", null).single { it.key == key }.enabled)
        val manifest = repository.readResource(key, "references/manifest.json", "session")
        assertEquals("utf-8", manifest.encoding)
        assertEquals(HilexUserGuide.revision, helpRevision(manifest.content))
        assertTrue(
            repository
                .readResource(key, "references/sections/channels.md", "session")
                .content
                .contains("development preview"),
        )
        assertThrows(IllegalArgumentException::class.java) {
            repository.readResource(key.copy(snapshotHash = "wrong"), "references/index.md", "session")
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.readResource(key, "../SKILL.md", "session")
        }

        repository.setEnabled(key, false, SkillEnablementScope.SESSION, "session")
        assertThrows(IllegalArgumentException::class.java) {
            repository.readResource(key, "references/index.md", "session")
        }
    }

    @Test
    fun `selected bundled library has matching inventory and cannot be read under a stale key`() {
        val root = Files.createTempDirectory("bundled-js")
        try {
            val repository = SkillRepository(root.resolve("snapshots"), root.resolve("state"), root.resolve("trash"))
            val key = repository.list().single { it.key.name == "data-transform" }.key
            val library = repository.scripts(key, "s", null).single()
            assertEquals("scripts/count-values.js", library.relativePath)
            val resource = repository.readResource(key, library.relativePath, "s")
            assertEquals("utf-8", resource.encoding)
            assertEquals(library.sha256, resource.sha256)
            assertEquals(library.sizeBytes, resource.sizeBytes)
            assertThrows(IllegalArgumentException::class.java) {
                repository.readResource(key.copy(snapshotHash = "stale"), library.relativePath, "s")
            }
            repository.setEnabled(key, false, SkillEnablementScope.SESSION, "s")
            assertThrows(IllegalArgumentException::class.java) { repository.scripts(key, "s", null) }
            assertThrows(
                IllegalArgumentException::class.java,
            ) { repository.readResource(key, library.relativePath, "s") }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun helpRevision(manifest: String): String =
        Regex(""""revision"\s*:\s*"([a-f0-9]{64})"""")
            .find(manifest)
            ?.groupValues
            ?.get(1)
            ?: error("Help manifest has no valid revision")
}
