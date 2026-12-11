package com.hilex.extensions.skills

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.DigestOutputStream
import java.security.MessageDigest

class BuiltInSkillsTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val expectedIds =
        listOf(
            "getting-started",
            "channels",
            "permissions",
            "mobile-use",
            "skills-connectors",
            "files-memory",
            "documents",
            "ffmpeg",
            "troubleshooting",
        )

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
        val help = helpDocument()
        val repository = repository()
        val key = repository.list().single { it.key.name == "hilex-docs" }.key
        val manifest = manifest(help)
        val sections = manifest.getValue("sections").jsonArray.map { it.jsonObject }
        val ids = sections.map { it.getValue("id").jsonPrimitive.content }
        assertEquals(expectedIds.sorted(), ids.sorted())
        val indexes = mapOf("en-US" to "references/en-US/index.md", "zh-CN" to "references/zh-CN/index.md")
        assertEquals(indexes, manifest.getValue("indexes").jsonObject.mapValues { it.value.jsonPrimitive.content })
        assertEquals("en-US", manifest.getValue("locale").jsonPrimitive.content)
        assertEquals(
            indexes.keys.sorted(),
            manifest
                .getValue("locales")
                .jsonArray
                .map { it.jsonPrimitive.content }
                .sorted(),
        )
        val english = mutableMapOf<String, String>()
        val chinese = mutableMapOf<String, String>()
        for (section in sections) {
            val id = section.getValue("id").jsonPrimitive.content
            val canonical = section.getValue("path").jsonPrimitive.content
            val localized = "references/zh-CN/$id.md"
            assertEquals("references/en-US/$id.md", canonical)
            assertEquals(mapOf("zh-CN" to JsonPrimitive(localized)), section.getValue("translations").jsonObject)
            assertEquals("implemented", section.getValue("status").jsonPrimitive.content)
            val title = section.getValue("title").jsonPrimitive.content
            assertEquals(
                canonical,
                "# $title",
                help.resources
                    .getValue(canonical)
                    .lineSequence()
                    .first(),
            )
            english[id] = canonical
            chinese[id] = localized
        }
        val languages = mapOf("en-US" to english, "zh-CN" to chinese)
        for ((locale, index) in indexes) {
            assertTrue(index in help.body)
            val rows = indexRows(repository.readResource(key, index, "session").content)
            assertEquals(index, languages.getValue(locale).toList().sortedBy { it.first }, rows.sortedBy { it.first })
            for ((_, path) in rows) {
                val page = repository.readResource(key, path, "session")
                assertEquals(path, page.relativePath)
                assertTrue(path, page.content.startsWith("# "))
            }
        }
        val advertised = indexes.values + english.values + chinese.values + "references/manifest.json"
        assertEquals(advertised.toSet(), help.resources.keys)
    }

    @Test
    fun `both media help pages explain the user journey and point to the terminal manual`() {
        val resources = helpDocument().resources
        for (path in listOf("en-US/ffmpeg.md", "zh-CN/ffmpeg.md")) {
            val page = resources.getValue("references/$path")
            val facts = listOf("Pro", "Standard", "00:10", "cover.png", "intro.mp4", "/data/hilex-media/bin/README.md")
            for (fact in facts) {
                assertTrue("$path lacks $fact", fact in page)
            }
            assertFalse("ffprobe -v error" in page)
        }
    }

    @Test
    fun `help carries only supplied host facts and guide revision is independent of identity`() {
        val identity = HilexHelpIdentity("preview-quote\"", 42, "developer", "com.hilex.validation.help", false)
        val help = helpDocument(identity)
        val manifest = manifest(help)
        assertEquals(identity.versionName, manifest.getValue("appVersion").jsonPrimitive.content)
        assertEquals(JsonPrimitive(42), manifest.getValue("appVersionCode"))
        assertEquals("developer", manifest.getValue("distribution").jsonPrimitive.content)
        assertEquals(identity.applicationId, manifest.getValue("applicationId").jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), manifest.getValue("debuggable"))
        val unknown = manifest(helpDocument())
        for (field in listOf("appVersion", "appVersionCode", "distribution", "applicationId", "debuggable")) {
            assertEquals(field, JsonNull, unknown.getValue(field))
        }
        val other = helpDocument(identity.copy(distribution = "consumer"))
        assertFalse(help.catalogEntry.contentHash == other.catalogEntry.contentHash)
        assertEquals(manifest.getValue("revision"), manifest(other).getValue("revision"))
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
        assertEquals(listOf("hilex-docs"), documents.filter { it.hostCatalogued }.map { it.catalogEntry.name })
        assertTrue(help.resources.containsKey("references/manifest.json"))
        assertTrue(help.resources.containsKey("references/en-US/index.md"))
        assertTrue(help.resources.keys.any { it.startsWith("references/en-US/") })
        assertTrue(help.resources.values.sumOf { it.toByteArray(Charsets.UTF_8).size } < 512 * 1024)
        val revision = expectedRevision(help)
        assertEquals(revision, manifest(help).getValue("revision").jsonPrimitive.content)
        assertTrue(revision in help.body)
        assertFalse("{{DOCS_REVISION}}" in help.rawContent)
    }

    @Test
    fun `preview help requires explicit reset confirmation and distinguishes database from files`() {
        val channels = helpDocument().resources.getValue("references/en-US/channels.md")
        assertTrue("incompatible" in channels)
        assertTrue("database stays closed until you explicitly confirm the reset" in channels)
        assertTrue("A reset clears" in channels && "files are outside the database" in channels)
        assertTrue("Diagnostic exports cannot restore all app data" in channels)
    }

    @Test
    fun `permission guides distinguish requesting a grant from checking its status`() {
        val help = helpDocument()
        assertTrue("cannot grant permission" in help.body)
        val actions =
            listOf(
                "device_request_permission",
                "permission=accessibility",
                "device_permission_status",
                "systemPermissions",
            )
        for (path in listOf("references/en-US/permissions.md", "references/zh-CN/permissions.md")) {
            val page = help.resources.getValue(path)
            for (action in actions) {
                assertTrue("$path lacks $action", action in page)
            }
        }
    }

    @Test
    fun `bundled help is readable only by enabled hash-pinned model skill`() {
        val repository = repository()
        val key = repository.list("session").single { it.key.name == "hilex-docs" }.key

        assertEquals(true, repository.listForModel("session", null).single { it.key == key }.enabled)
        val manifest = repository.readResource(key, "references/manifest.json", "session")
        assertEquals("utf-8", manifest.encoding)
        assertEquals(helpDocument().resources.getValue("references/manifest.json"), manifest.content)
        assertEquals(key.snapshotHash, repository.read(key, "session").catalogEntry.contentHash)
        assertTrue("references/manifest.json" in repository.read(key, "session").body)
        assertThrows(IllegalArgumentException::class.java) {
            repository.readResource(key.copy(snapshotHash = "wrong"), "references/en-US/index.md", "session")
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.readResource(key, "../SKILL.md", "session")
        }

        repository.setEnabled(key, false, SkillEnablementScope.SESSION, "session")
        assertFalse(repository.listForModel("session", null).any { it.key == key && it.enabled })
        assertTrue(repository.listForModel("other-session", null).single { it.key == key }.enabled)
        assertThrows(IllegalArgumentException::class.java) {
            repository.readResource(key, "references/en-US/index.md", "session")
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

    private fun repository(): SkillRepository {
        val root = temp.root.toPath()
        return SkillRepository(root.resolve("snapshots"), root.resolve("state"), root.resolve("trash"))
    }

    private fun indexRows(index: String): List<Pair<String, String>> =
        index
            .lineSequence()
            .filter { it.startsWith("|") }
            .drop(2)
            .map { row ->
                val cells =
                    row
                        .trim()
                        .removeSurrounding("|")
                        .split('|')
                        .map(String::trim)
                assertEquals(row, 3, cells.size)
                assertTrue(row, cells[1].isNotBlank())
                cells.first() to cells.last()
            }.toList()

    private fun helpDocument(identity: HilexHelpIdentity = HilexHelpIdentity()): SkillDocument =
        BuiltInSkills.documents(helpIdentity = identity).single { it.catalogEntry.name == "hilex-docs" }

    private fun manifest(help: SkillDocument) =
        Json.parseToJsonElement(help.resources.getValue("references/manifest.json")).jsonObject

    private fun expectedRevision(help: SkillDocument): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DataOutputStream(DigestOutputStream(OutputStream.nullOutputStream(), digest)).use { output ->
            for ((path, content) in (help.resources - "references/manifest.json").toSortedMap()) {
                val name = path.toByteArray(Charsets.UTF_8)
                val bytes = content.toByteArray(Charsets.UTF_8)
                output.writeInt(name.size)
                output.write(name)
                output.writeLong(bytes.size.toLong())
                output.write(bytes)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
