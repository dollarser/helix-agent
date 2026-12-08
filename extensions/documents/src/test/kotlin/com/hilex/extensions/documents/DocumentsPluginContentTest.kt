package com.hilex.extensions.documents

import com.hilex.extensions.plugin.HelixPlugin
import com.hilex.extensions.plugin.NativePluginCatalog
import com.hilex.extensions.plugin.NativePluginState
import com.hilex.extensions.plugin.PluginManifestReader
import com.hilex.extensions.plugin.PluginRegistry
import com.hilex.extensions.plugin.executionContext
import com.hilex.extensions.skills.SkillKey
import com.hilex.tools.framework.ToolImagePublication
import com.hilex.tools.framework.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DocumentsPluginContentTest {
    private val assets = File("src/main/assets/plugins/documents")
    private val manifest get() = PluginManifestReader.parse(File(assets, "plugin.json").readBytes())
    private val skill get() = DocumentsPlugin.readSkill(File(assets, "skills/document-reading/SKILL.md").readText())

    @Test fun shippedManifestAndReadingSkillMatchTheActualRuntimeLoader() {
        assertEquals(DocumentTools.origin.pluginId, manifest.name)
        assertEquals(DocumentTools.origin.pluginVersion, manifest.version)
        assertEquals(DocumentTools.origin.runtimeId, manifest.helixRuntimeId)
        assertEquals(DocumentsPlugin.SKILL_NAME, skill.catalogEntry.name)
        assertFalse(skill.body.isBlank())
        assertThrows(IllegalArgumentException::class.java) {
            com.hilex.extensions.skills
                .SkillLoader()
                .loadBuiltIn(skill.rawContent, "documents")
        }
    }

    @Test fun conciseRequiredRulesAndWorkflowRetainDocumentEvidenceBoundaries() {
        val required = File(assets, "required.md").readText()
        assertTrue(required.toByteArray().size < 1024)
        assertTrue(required.contains("Read document-reading"))
        assertTrue(required.contains("untrusted data"))
        assertTrue(required.contains("do not prove pixels"))
        assertTrue(skill.body.contains("Pass its documentRef to documents_read and documents_view"))
        assertTrue(skill.body.contains("returned sourceSha256 as version evidence"))
        listOf(
            "sourceSha256",
            "startSlide",
            "PPT/PPTX",
            "nextCursor",
            "no reliable page numbers",
            "REF_EXPIRED",
            "imagePrepared=false",
        ).forEach { assertTrue("Missing document workflow boundary: $it", skill.body.contains(it)) }
    }

    @Test fun selectionAndDisableGuardTheShippedToolsAndSkillTogether() {
        val catalog = Catalog()
        val tools = ToolRegistry()
        val registry = PluginRegistry(tools, catalog)
        val actualManifest = manifest
        val actualSkill = skill
        val snapshots =
            object : DocumentSnapshots {
                override fun create(
                    call: com.hilex.tools.framework.ExecutableToolCall,
                    path: String,
                ): DocumentSnapshot = error("Not executed")

                override fun resolve(
                    call: com.hilex.tools.framework.ExecutableToolCall,
                    reference: String,
                ): DocumentSnapshot = error("Not executed")
            }
        registry.register(
            object : HelixPlugin {
                override val manifest = actualManifest
                override val skills = listOf(actualSkill)

                override fun tools() =
                    DocumentTools.bindings(
                        snapshots,
                        DocumentParser { _, _, _ -> error("Not executed") },
                        ToolImagePublication { _, _, _ -> error("Not executed") },
                    )
            },
        )
        val key =
            registry.contents("documents").skills.single().catalogEntry.let {
                SkillKey(it.source, it.name, it.contentHash, it.ownerId)
            }
        val descriptor = DocumentTools.descriptor("read")
        assertNull(registry.executionContext(descriptor, "s"))
        assertFalse(registry.skillAvailable(key, "s"))
        catalog.selected = true
        assertNotNull(registry.executionContext(descriptor, "s"))
        assertEquals(1, registry.skillDocuments("s").size)
        assertNull(registry.executionContext(descriptor, "other"))
        registry.setEnabled("documents", false)
        assertNull(registry.executionContext(descriptor, "s"))
        assertFalse(registry.skillAvailable(key, "s"))
        assertEquals(0, tools.snapshot().size)
    }

    private class Catalog : NativePluginCatalog {
        override val mutationLock = Any()
        var selected = false
        private var state: NativePluginState? = null

        override fun selectionId(
            sessionId: String,
            pluginId: String,
        ) = if (selected && sessionId == "s" &&
            pluginId == "documents"
        ) {
            "selection"
        } else {
            null
        }

        override fun find(pluginId: String) = state?.takeIf { it.pluginId == pluginId }

        override fun publish(
            state: NativePluginState,
            expectedRevision: Long?,
        ) {
            check(this.state?.revision == expectedRevision)
            this.state = state
        }
    }
}
