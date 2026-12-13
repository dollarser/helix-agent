package com.hilex.app.skills

import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.extensions.skills.SkillImportService
import com.hilex.extensions.skills.SkillRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SkillInstallationServiceTest {
    @Test
    fun ordinaryWorkspaceCreationNeedsNoAuthoringWizardAndIsImmediatelyDiscoverable() {
        val root = Files.createTempDirectory("agent-skill-test-")
        try {
            val store = WorkspaceArtifactStore(ScopeRootResolver { root.resolve(it) })
            store.ensureLayout("project")
            val directory = root.resolve("project/.agents/skills/direct-created")
            Files.createDirectories(directory.resolve("references"))
            Files.createDirectories(directory.resolve("scripts"))
            Files.writeString(
                directory.resolve("SKILL.md"),
                "---\nname: direct-created\ndescription: Fixture\n---\nInstructions",
            )
            Files.writeString(directory.resolve("references/guide.md"), "reference")
            Files.writeString(directory.resolve("scripts/run.sh"), "touch must-not-run")
            val importer = SkillImportService(root.resolve("staging"))
            val author = SkillAuthoringService(store, importer, root.resolve("temporary"))
            val repo = SkillRepository(root.resolve("snapshots"), root.resolve("state"), root.resolve("trash"))
            val installer = SkillInstallationService(author, importer, repo, root.resolve("snapshots"))
            val path = "scope:project:.agents/skills/direct-created"
            val key = installer.install(path, author.prepareInstall(path).previewId)
            assertTrue(repo.list().any { it.key == key })
            assertFalse(installer.isEnabled(key))
            installer.enable(key)
            assertTrue(repo.read(key).body.contains("Instructions"))
            assertEquals("reference", repo.readResource(key, "references/guide.md").content)
            assertFalse(Files.exists(directory.resolve("must-not-run")))
            assertThrows(IllegalArgumentException::class.java) { author.preview("scope:project:.helix/internal") }
        } finally {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    @Test
    fun pickedZipInstallsTheReviewedManifest() {
        val root = Files.createTempDirectory("install-zip-test-")
        try {
            val store = WorkspaceArtifactStore(ScopeRootResolver { root.resolve("workspace") })
            store.ensureLayout("app")
            val importer = SkillImportService(root.resolve("staging"))
            val author = SkillAuthoringService(store, importer, root.resolve("temporary"))
            val bytes = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("example/SKILL.md"))
                zip.write("---\nname: example\ndescription: Example\n---\nBody".toByteArray())
                zip.closeEntry()
            }
            val path = author.importArchive(bytes.toByteArray().inputStream())
            val repo = SkillRepository(root.resolve("snapshots"), root.resolve("state"), root.resolve("trash"))
            val installer = SkillInstallationService(author, importer, repo, root.resolve("snapshots"))
            val review = author.prepareInstall(path).previewId
            val key = installer.install(path, review)
            assertEquals("example", key.name)
            assertFalse(installer.isEnabled(key))
        } finally {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    @Test
    fun reviewBindingDefaultDisabledRetryAndRestart() {
        val root = Files.createTempDirectory("install-test-")
        try {
            val store = WorkspaceArtifactStore(ScopeRootResolver { root.resolve("workspace") })
            store.ensureLayout("app")
            val importer = SkillImportService(root.resolve("staging"))
            val author = SkillAuthoringService(store, importer, root.resolve("temporary"))

            fun repository() = SkillRepository(root.resolve("snapshots"), root.resolve("state"), root.resolve("trash"))
            val repo = repository()
            val installer = SkillInstallationService(author, importer, repo, root.resolve("snapshots"))
            val path = author.saveDraft("example", "Example", "Body")
            val review = author.prepareInstall(path).previewId
            assertThrows(IllegalStateException::class.java) { installer.install(path, review) { true } }
            assertFalse(repo.list().any { it.key.name == "example" })
            assertThrows(IllegalArgumentException::class.java) { installer.install(path, review, "other-session") }
            val key = installer.install(path, review)
            assertFalse(installer.isEnabled(key))
            assertEquals(key, installer.install(path, review))
            installer.enable(key)
            assertEquals(key, installer.install(path, review))
            assertTrue(installer.isEnabled(key))
            assertTrue(repository().list().single { it.key == key }.enabled)
            val draft = author.loadDraft(path)
            author.saveEditedDraft(path, draft.manifest.replace("Body", "Changed"), draft.manifest)
            val later = author.prepareInstall(path)
            assertTrue(later.previewId != review)
            assertThrows(IllegalArgumentException::class.java) { installer.install(path, review) }
            assertEquals(1, repo.list().count { it.key.name == "example" })
            assertTrue(repo.read(key).body.contains("Body"))
        } finally {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}
