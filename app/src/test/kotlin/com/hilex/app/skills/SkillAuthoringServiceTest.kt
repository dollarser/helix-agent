package com.hilex.app.skills

import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.extensions.skills.SkillImportService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class SkillAuthoringServiceTest {
    @Test
    fun draftPreviewIsStableAndChangesWithReferenceBytes() =
        fixture { root, service ->
            val path = service.saveDraft("example", "Use for examples", "Read the input and report the result.")
            val first = service.preview(path)
            assertEquals("example", first.name)
            assertEquals(first.files, service.preview(path).files)
            val reference = root.resolve("workspace/work/skills/example/references/example.txt")
            Files.createDirectories(reference.parent)
            Files.write(reference, "changed".toByteArray())
            assertNotEquals(first.files, service.preview(path).files)
            assertFalse(Files.exists(root.resolve("snapshots")))
        }

    @Test
    fun duplicateDraftAndInvalidSourcesDoNotOverwrite() =
        fixture { _, service ->
            val path = service.saveDraft("example", "Example", "Body")
            val files = service.preview(path).files
            assertThrows(IllegalArgumentException::class.java) { service.saveDraft("example", "Other", "Changed") }
            assertEquals(files, service.preview(path).files)
            for (invalid in listOf("scope:app:.helix", "scope:other:work/skill", "scope:app:work/../.helix")) {
                assertThrows(IllegalArgumentException::class.java) { service.preview(invalid) }
            }
        }

    @Test
    fun preparedReviewBindsSessionPathAndExactResourceBytesAcrossRestart() =
        fixture { root, service ->
            val path = service.saveDraft("example", "Example", "Body")
            val reference = root.resolve("workspace/work/skills/example/references/guide.txt")
            Files.createDirectories(reference.parent)
            Files.writeString(reference, "before")
            val first = service.prepareInstall(path, "session-a")
            Files.writeString(reference, "after!")
            val second = service.prepareInstall(path, "session-a")
            assertNotEquals(first.previewId, second.previewId)
            val restarted =
                SkillAuthoringService(
                    WorkspaceArtifactStore(ScopeRootResolver { root.resolve("workspace") }),
                    SkillImportService(root.resolve("staging")),
                    root.resolve("temporary"),
                )

            fun review(
                source: String,
                id: String,
                session: String,
            ) = restarted.withReviewedSource(source, id, session, { false }) { it.preview }
            assertThrows(IllegalArgumentException::class.java) { review(path, first.previewId, "session-a") }
            assertThrows(IllegalArgumentException::class.java) { review(path, second.previewId, "session-b") }
            val other = service.saveDraft("other", "Other", "Body")
            assertThrows(IllegalArgumentException::class.java) { review(other, second.previewId, "session-a") }
            assertEquals(second.preview, review(path, second.previewId, "session-a"))
            Files.writeString(reference, "before")
            assertEquals(first.preview, review(path, first.previewId, "session-a"))
        }

    @Test
    fun previewToolReturnsActionableManifestValidationWithoutExposingIoDetails() =
        fixture { root, service ->
            val path = service.saveDraft("example", "Example", "Body")
            val registry =
                com.hilex.tools.framework
                    .ToolRegistry()
            SkillAuthoringTools.register(registry, service)

            fun preview(
                source: String,
                cancelled: Boolean = false,
            ): com.hilex.tools.framework.ToolExecutorResult =
                registry
                    .executor(
                        com.hilex.core.model
                            .ToolName("skills_preview"),
                        com.hilex.core.model
                            .ToolVersion(1),
                    ).execute(
                        com.hilex.tools.framework.ExecutableToolCall(
                            "preview",
                            "skills_preview",
                            "1",
                            kotlinx.serialization.json.buildJsonObject {
                                put("path", kotlinx.serialization.json.JsonPrimitive(source))
                            },
                            com.hilex.core.model.ExecutionTargetType.LOCAL_ANDROID,
                            java.time.Instant
                                .now()
                                .plusSeconds(30),
                            object : com.hilex.core.model.CancelSignal {
                                override fun isCancelled() = cancelled
                            },
                            sessionId = "preview-test",
                        ),
                    )
            Files.writeString(root.resolve("workspace/work/skills/example/SKILL.md"), "# Missing frontmatter")
            val invalid = preview(path) as com.hilex.tools.framework.ToolExecutorResult.Failed
            assertEquals("SKILL_PREVIEW_FAILED: SKILL.md must start with YAML frontmatter", invalid.detail)
            assertFalse(invalid.detail.contains(root.toString()))
            val missing = preview("scope:app:missing") as com.hilex.tools.framework.ToolExecutorResult.Failed
            assertFalse(missing.detail.contains(root.toString()))
            assertFalse(missing.detail.contains("NoSuchFileException"))
            assertEquals(com.hilex.tools.framework.ToolExecutorResult.Cancelled, preview(path, cancelled = true))
        }

    @Test
    fun cancellationAndInvalidManifestLeaveNoValidationCopies() =
        fixture { root, service ->
            val path = service.saveDraft("example", "Example", "Body")
            assertThrows(IllegalStateException::class.java) { service.preview(path) { true } }
            Files.write(root.resolve("workspace/work/skills/example/SKILL.md"), "not a skill".toByteArray())
            assertThrows(IllegalArgumentException::class.java) { service.preview(path) }
            Files.list(root.resolve("temporary")).use { assertEquals(0L, it.count()) }
        }

    @Test
    fun editingPreservesMetadataAndRejectsStaleContent() =
        fixture { root, service ->
            val path = service.saveDraft("example", "Example", "Body")
            val file = root.resolve("workspace/work/skills/example/SKILL.md")
            val original =
                String(
                    Files.readAllBytes(file),
                ).replace("description:", "license: MIT\nmetadata:\n  version: '1'\ndescription:")
            Files.write(file, original.toByteArray())
            val draft = service.loadDraft(path)
            service.saveEditedDraft(path, draft.manifest.replace("Body", "New body"), draft.manifest)
            assertEquals(original.replace("Body", "New body"), service.loadDraft(path).manifest)
            assertThrows(com.hilex.core.workspace.PreconditionHashMismatch::class.java) {
                service.saveEditedDraft(path, draft.manifest, draft.manifest)
            }
            assertEquals(original.replace("Body", "New body"), service.loadDraft(path).manifest)
        }

    @Test
    fun previewRejectsSymlinksAndOversizedInputs() =
        fixture { root, service ->
            val path = service.saveDraft("example", "Example", "Body")
            val link = root.resolve("workspace/work/skills/example/references.txt")
            Files.createSymbolicLink(link, root.resolve("workspace/work/skills/example/SKILL.md"))
            assertThrows(com.hilex.core.workspace.SymlinkInPath::class.java) { service.preview(path) }
            Files.delete(link)
            Files.write(link, ByteArray(16 * 1024 * 1024 + 1))
            assertThrows(IllegalArgumentException::class.java) { service.preview(path) }
            Files.list(root.resolve("temporary")).use { assertEquals(0L, it.count()) }
        }

    private fun fixture(test: (Path, SkillAuthoringService) -> Unit) {
        val root = Files.createTempDirectory("authoring-test-")
        try {
            val store = WorkspaceArtifactStore(ScopeRootResolver { root.resolve("workspace") })
            store.ensureLayout("app")
            test(
                root,
                SkillAuthoringService(store, SkillImportService(root.resolve("staging")), root.resolve("temporary")),
            )
        } finally {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}
