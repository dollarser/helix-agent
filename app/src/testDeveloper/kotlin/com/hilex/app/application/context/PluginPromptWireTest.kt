package com.hilex.app.application.context

import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.infrastructure.prompt.packagedPromptTemplates
import com.hilex.app.mcp.McpToolDiscovery
import com.hilex.core.agent.HeadlessLoopFixture
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ModelEvent
import com.hilex.core.workspace.FileScopePath
import com.hilex.extensions.mobileuse.automation.AutomationDevicePort
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.extensions.mobileuse.tools.AutomationTools
import com.hilex.extensions.plugin.HelixPlugin
import com.hilex.extensions.plugin.NativePluginCatalog
import com.hilex.extensions.plugin.NativePluginState
import com.hilex.extensions.plugin.PluginManifestReader
import com.hilex.extensions.plugin.PluginRegistry
import com.hilex.extensions.plugin.presentationContributions
import com.hilex.extensions.plugin.skillPresentation
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillLoader
import com.hilex.extensions.skills.SkillRepository
import com.hilex.provider.openai.chat.ChatCompletionsRequestEncoder
import com.hilex.tools.files.EditTool
import com.hilex.tools.files.ReadTool
import com.hilex.tools.files.WriteTool
import com.hilex.tools.framework.ToolBinding
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/** Production projection, loop request and provider encoder; no Android calls or model network. */
class PluginPromptWireTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun mobileSelectionAndReadinessControlGuidanceAndWireTools() =
        runBlocking {
            val catalog = Catalog()
            val tools = ToolRegistry()
            val plugins = PluginRegistry(tools, catalog)
            val mobile = MobileFixture()
            plugins.register(mobile)
            val root = temporary.root.toPath()
            val skills =
                SkillRepository(
                    root.resolve("snapshots"),
                    root.resolve("state"),
                    root.resolve("trash"),
                    builtIns = emptyList(),
                    sourceAvailable = plugins::skillAvailable,
                    contributedDocuments = plugins::skillDocuments,
                    metadataLock = catalog.mutationLock,
                )
            val discovery = McpToolDiscovery(tools, plugins::modelAvailability)
            val skillKey = skills.list("s").single().key
            for (state in listOf("selected", "unselected", "disabled", "not-ready", "restored")) {
                catalog.selected = state != "unselected"
                mobile.failure = null
                plugins.setEnabled(mobile.manifest.name, state != "disabled")
                mobile.failure = if (state == "not-ready") "FIXTURE_UNAVAILABLE" else null
                val native = plugins.nativeContentSnapshot("s")
                val content =
                    presentationContributions(
                        native,
                        skills.presentationSnapshot("s", emptyList(), native.skillPresentation()),
                    )
                val visible = discovery.visible("s", tools.all(), tools.all().map { it.name.value }.toSet())
                val names = visible.map { it.name.value }.toSet()
                // Retained matches must leave on the next unavailable request.
                discovery.search("s", "mobile_screen", 1)
                val request = SystemPromptRequest("s", "t", FileScopePath("app", "work/test"), AgentMode.ACT, names)
                val snapshot =
                    SystemPromptContext(packagedPromptTemplates).build(
                        request,
                        SystemPromptFacts(request),
                        PromptContentContributions.sections(content, null, null, names),
                    )
                val loop = HeadlessLoopFixture("t") { listOf(ModelEvent.TextDelta("ok"), ModelEvent.Completed("stop")) }
                loop.tools = visible.map(ToolModelSchemaProjection::project)
                loop.journal.history.addAll(0, snapshot.modelMessages())
                loop.loop().runToolLoop("s", loop.journal, "p", null, loop.control)
                val encoded = ChatCompletionsRequestEncoder { error("No images") }.encode(loop.requests.single())
                val wire = Json.parseToJsonElement(encoded).jsonObject
                val system = systemContent(wire)
                val enabled = state in setOf("selected", "restored")
                assertEquals(state, enabled, "[MOBILE_USE]" in system)
                assertEquals(state, enabled, "[SKILL CATALOG]" in system)
                assertFalse(system.contains("# Android UI task"))
                assertEquals(state, enabled, wire["tools"]?.jsonArray?.isNotEmpty() == true)
                assertFalse(encoded.contains("Observation chooses ready Root"))
                assertWorkflowExposure(state, enabled, system, names)
                assertSkillEligibility(skills, skillKey, enabled)
                if (enabled) assertMobileCallContract(wire, system)
                assertTrue(loop.dispatched.isEmpty())
            }
        }

    private fun assertWorkflowExposure(
        state: String,
        enabled: Boolean,
        system: String,
        names: Set<String>,
    ) {
        val cues =
            listOf(
                "Before the first app action, check the shared Skill catalog",
                "load a match with skills_read",
                "Read the original scope:mobile-use: note before editing steps or checks",
                "Preserve the rest",
                "Write distinct reusable routes separately",
            )
        for (cue in cues) {
            assertEquals("$state: $cue", enabled, cue in system)
        }
        assertFalse(names.any { it.startsWith("ui_workflow_") })
        assertFalse(system.contains("expectedRevision"))
        assertFalse(system.contains("memory_write"))
    }

    private fun systemContent(wire: JsonObject): String {
        val message =
            wire
                .getValue("messages")
                .jsonArray
                .first()
                .jsonObject
        return message.getValue("content").jsonPrimitive.content
    }

    private fun assertSkillEligibility(
        skills: SkillRepository,
        key: SkillKey,
        enabled: Boolean,
    ) {
        val reference = "references/android-ui-reference.md"
        if (enabled) {
            val document = skills.read(key, "s", "t")
            assertTrue(document.body.contains("Leave backend selection automatic"))
            assertTrue(document.body.contains("references/workflow-memory.md"))
            val details = requireNotNull(skills.readResource(key, reference, "s", "t").content)
            assertTrue(details.contains("Use a supported `mobile_screen` view"))
            val workflow = skills.readResource(key, "references/workflow-memory.md", "s", "t").content.orEmpty()
            for (name in listOf("read", "write", "edit", "files_delete")) {
                assertTrue(name, workflow.contains(name))
            }
            assertTrue(workflow.contains("markdown", ignoreCase = true))
            assertFalse(details.contains("host prefers ready Root"))
            assertTrue(skills.listForModel("s", "t").single().enabled)
        } else {
            assertTrue(skills.listForModel("s", "t").none { it.enabled })
            assertThrows(IllegalArgumentException::class.java) { skills.read(key, "s", "t") }
            assertThrows(IllegalArgumentException::class.java) { skills.readResource(key, reference, "s", "t") }
        }
    }

    private fun assertMobileCallContract(
        wire: JsonObject,
        system: String,
    ) {
        assertEquals(1, Regex("\\[MOBILE_USE]").findAll(system).count())
        val functions =
            wire
                .getValue("tools")
                .jsonArray
                .map { it.jsonObject.getValue("function").jsonObject }
                .associateBy { it.getValue("name").jsonPrimitive.content }

        fun description(name: String) =
            functions
                .getValue(name)
                .getValue("description")
                .jsonPrimitive.content

        fun parameters(name: String) =
            functions
                .getValue(name)
                .getValue("parameters")
                .jsonObject
                .getValue("properties")
                .jsonObject.keys

        assertEquals(setOf("text"), parameters("mobile_type"))
        assertEquals(setOf("target", "value", "after"), parameters("mobile_set_text"))
        assertEquals(setOf("target", "after"), parameters("mobile_ime_action"))
        assertEquals(setOf("condition", "selector", "package", "timeoutMs"), parameters("mobile_wait"))
        assertTrue(description("mobile_screen").contains("visual-only"))
        assertTrue(description("mobile_set_text").contains("Does not submit"))
        assertTrue(description("mobile_ime_action").contains("advertised keyboard action"))
        assertTrue(description("mobile_click").contains("Dispatch is not proof"))
        assertTrue(description("mobile_find").contains("captureComplete"))
        assertTrue(description("mobile_find").contains("hasMoreResults"))
        assertTrue(description("mobile_wait").contains("confirms only the visible window"))
        assertTrue(description("mobile_wait").contains("absent requires complete observation"))
        assertTrue(system.contains("a point identified in a single attached screenshot"))
        assertTrue(system.contains("Never automatically replay an uncertain action"))
    }

    @Test fun fileWireExplainsDirectAndScriptGuardsAndBoundsDigestVerification() =
        runBlocking {
            val descriptors = listOf(ReadTool.descriptor(), WriteTool.descriptor(), EditTool.descriptor())
            val names = descriptors.map { it.name.value }.toSet()
            val request = SystemPromptRequest("s", "t", FileScopePath("app", "work/test"), AgentMode.ACT, names)
            val snapshot = SystemPromptContext(packagedPromptTemplates).build(request, SystemPromptFacts(request))
            val loop = HeadlessLoopFixture("t") { listOf(ModelEvent.TextDelta("ok"), ModelEvent.Completed("stop")) }
            loop.tools = descriptors.map(ToolModelSchemaProjection::project)
            loop.journal.history.addAll(0, snapshot.modelMessages())
            loop.loop().runToolLoop("s", loop.journal, "p", null, loop.control)
            val outgoing = loop.requests.single()
            val system = outgoing.messages.first().text
            assertTrue(system.contains("latest read batch for the target"))
            assertTrue(system.contains("For a single edit, send path, oldText and newText"))
            assertTrue(system.contains("replaceAll=true or write with overwrite=true or append=true"))
            assertTrue(system.contains("On a hash conflict, reread and reconcile"))
            assertTrue(system.contains("Do not reconstruct a whole file from a partial read"))
            assertTrue(system.contains("up to 32 MiB with a known expected SHA-256"))
            assertTrue(
                outgoing.tools
                    .single { it.name.value == "read" }
                    .description
                    .contains("32 MiB"),
            )
            assertTrue(system.contains("includeSha256=true"))
            val edit = outgoing.tools.single { it.name.value == "edit" }
            for (name in listOf("read", "edit", "write")) {
                val description = outgoing.tools.single { it.name.value == name }.description
                assertTrue(description.contains("reuse a complete UTF-8 read up to 32 KiB"))
                assertTrue(description.contains("partial or larger read"))
                assertTrue(description.contains("includeSha256=true"))
            }
            assertTrue(edit.inputSchemaJson.contains("For replaceAll=true, read the target first"))
            val write = outgoing.tools.single { it.name.value == "write" }
            assertTrue(write.inputSchemaJson.contains("For overwrite=true or append=true, read the target first"))
            assertTrue(write.description.contains("For delegated writes, read and write in the same script invocation"))
            val wire = ChatCompletionsRequestEncoder { error("No images") }.encode(outgoing)
            assertFalse(wire.contains("expectedSha256"))
        }

    private class Catalog : NativePluginCatalog {
        override val mutationLock = Any()
        private var state: NativePluginState? = null
        var selected = true

        override fun selectionId(
            sessionId: String,
            pluginId: String,
        ) = if (selected) "selection" else null

        override fun find(pluginId: String) = state

        override fun publish(
            state: NativePluginState,
            expectedRevision: Long?,
        ) {
            check(this.state?.revision == expectedRevision)
            this.state = state
        }
    }

    private class MobileFixture : HelixPlugin {
        private val assets =
            generateSequence(Path.of("").toAbsolutePath()) { it.parent }
                .map { it.resolve("extensions/mobile-use/src/main/assets/plugins/mobile-use") }
                .first(Files::isDirectory)
        override val manifest = PluginManifestReader.parse(Files.readAllBytes(assets.resolve("plugin.json")))
        override val requiredInstructions = Files.readString(assets.resolve("required.md"))
        override val skills =
            listOf(
                SkillLoader().loadBuiltIn(
                    Files.readString(assets.resolve("skills/android-ui-task/SKILL.md")),
                    "android-ui-task",
                    listOf(
                        "android-ui-reference.md",
                        "vision-and-gestures.md",
                        "completion-and-display.md",
                        "workflow-memory.md",
                    ).associate { name ->
                        "references/$name" to
                            Files.readString(assets.resolve("skills/android-ui-task/references/$name"))
                    },
                ),
            )
        var failure: String? = null

        override fun registrationError() = failure

        private val port =
            object : AutomationToolPort {
                override fun snapshot() = error("No device execution")

                override fun nodeAction(request: AutomationNodeActionRequest) = error("No device execution")

                override fun globalAction(action: AutomationGlobalAction) = error("No device execution")
            }
        private val origin = ToolOrigin.PluginOrigin(manifest.name, manifest.version, manifest.helixRuntimeId!!)
        private val automation = AutomationTools(port, origin)

        private val device =
            com.hilex.extensions.mobileuse.tools.AutomationDeviceTools(
                java.lang.reflect.Proxy.newProxyInstance(
                    javaClass.classLoader,
                    arrayOf(AutomationDevicePort::class.java),
                ) { _, _, _ -> error("No device execution") } as AutomationDevicePort,
                port,
                com.hilex.tools.framework
                    .ToolImagePublication { _, _, _ -> error("No image publication") },
                origin,
            )

        override fun tools() =
            automation.descriptors().map { ToolBinding(it, automation.executor(it.name.value)) } +
                device.descriptors().map { ToolBinding(it, device.executor(it.name.value)) }
    }
}
