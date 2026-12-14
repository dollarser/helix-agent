package com.hilex.extensions.mobileuse

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class MobileUseToolContractsTest {
    private val descriptor =
        ToolDescriptor(
            ToolName("mobile_screen"),
            ToolVersion(1),
            "Observe UI",
            buildJsonObject {},
            buildJsonObject {},
            ToolOperationClass.READ_ONLY,
            10.seconds,
            1024,
            emptySet(),
            Idempotency.IDEMPOTENT,
            ExecutionTargetType.LOCAL_ANDROID,
            ToolOrigin.PluginOrigin("mobile-use", "1", "mobile-use"),
        )
    private val contracts = MobileUseToolContracts(listOf(descriptor))

    @Test fun packagedSkillExplainsObservationRecoveryAndPermissionBoundaries() {
        val root = java.io.File("src/main/assets/plugins/mobile-use/skills/android-ui-task")
        val entry = root.resolve("SKILL.md").readText()
        assertTrue(entry.toByteArray().size < 4096)
        assertTrue(entry.contains("do not read every reference before starting"))
        assertTrue(entry.contains("Observe the authorized target"))
        assertTrue(entry.contains("launch once unless already dispatched"))
        assertTrue(entry.contains("references/android-ui-reference.md"))
        assertTrue(entry.contains("latest observed `ref`"))
        assertTrue(entry.contains("exact `selector`"))
        assertTrue(entry.contains("after=\"snapshot\""))
        val text = entry + root.resolve("references/android-ui-reference.md").readText()
        assertTrue(text.contains("name: android-ui-task"))
        assertTrue(text.contains("mobile_wait"))
        assertTrue(text.contains("effect=\"unknown\""))
        assertTrue(text.contains("does not grant permission"))
    }

    @Test fun progressiveReferencesArePackagedHashBoundAndKeepSpecializedRules() {
        val root = java.io.File("src/main/assets/plugins/mobile-use/skills/android-ui-task")
        val entry = root.resolve("SKILL.md").readText()
        val resources = root.resolve("references").listFiles()!!.associate { "references/${it.name}" to it.readText() }
        val document =
            com.hilex.extensions.skills
                .SkillLoader()
                .loadBuiltIn(entry, "android-ui-task", resources)
        assertTrue(resources.keys.all { it in entry && it in document.resources })
        val semantic = resources.getValue("references/android-ui-reference.md")
        val vision = resources.getValue("references/vision-and-gestures.md")
        val display = resources.getValue("references/completion-and-display.md")
        listOf("saved name/path", "canImeEnter=true", "OUTPUT_LIMIT", "mobile_long_press", "not_installed").forEach {
            assertTrue("Missing semantic edge case: $it", semantic.contains(it))
        }
        listOf(
            "pixelsAttached",
            "mobile_gesture",
            "host binds the original single image",
            "contact sheet",
            "no audio",
        ).forEach {
            assertTrue("Missing vision detail: $it", (entry + vision + semantic).contains(it))
        }
        listOf("MAIN_DISPLAY_IN_USE", "original conversation", "main screen", "external effects").forEach {
            assertTrue("Missing display boundary: $it", (entry + display).contains(it))
        }
        for (surface in listOf(entry, semantic, display)) {
            assertTrue(surface.contains("leave the current screen in place", ignoreCase = true))
        }
        val changed = resources + ("references/vision-and-gestures.md" to vision + "\nExtra fact.")
        val updated =
            com.hilex.extensions.skills
                .SkillLoader()
                .loadBuiltIn(entry, "android-ui-task", changed)
        assertEquals(document.catalogEntry, updated.catalogEntry)
        assertEquals(changed, updated.resources)
    }

    @Test fun shippedSaveExampleIsAcceptedByTheCurrentWorkflowFormat() {
        val root = java.io.File("src/main/assets/plugins/mobile-use/skills/android-ui-task/references")
        val reference = root.resolve("workflow-memory.md").readText()
        val example =
            Regex("`(\\{[^`]*\\})`")
                .findAll(reference)
                .map { Json.parseToJsonElement(it.groupValues[1]).jsonObject }
                .first { "content" in it }
        val path = example.getValue("path").jsonPrimitive.content
        val name = path.substringAfterLast('/').removeSuffix(".md")
        val pkg = path.removePrefix(MobileWorkflowPaths.PREFIX).substringBefore('/')
        assertTrue(path == MobileWorkflowPaths.document(pkg, name))
        assertTrue(MobileWorkflowFormat.skill(name, example.getValue("content").jsonPrimitive.content) != null)
    }

    @Test fun displayReleaseGuidanceDoesNotPromiseActivityDestructionOrConfirmedRetention() {
        val text =
            java.io
                .File(
                    "src/main/assets/plugins/mobile-use/skills/android-ui-task/references/completion-and-display.md",
                ).readText()
        assertFalse(text.contains("ends its activities"))
        listOf("may move its existing tasks", "preserve task identity", "retention can remain", "unconfirmed").forEach {
            assertTrue("Missing release boundary: $it", text.contains(it))
        }
        assertTrue(text.contains("does not roll back external effects or delete app data"))
    }

    @Test fun requiredGuidanceKeepsImmediateBoundariesAndDelegatesWorkflowDetails() {
        val root = java.io.File("src/main/assets/plugins/mobile-use")
        val required = root.resolve("required.md").readText()
        val reference = root.resolve("skills/android-ui-task/references/android-ui-reference.md").readText()
        assertTrue(required.toByteArray().size < 2048)
        listOf(
            "android-ui-task",
            "current request",
            "scope:mobile-use:",
            "first app action",
            "skills_read",
            "unchanged",
            "Never automatically replay an uncertain action",
            "inspected pixels",
            "both main and background displays",
            "leave the current screen in place",
            "bounded mobile_wait",
        ).forEach { assertTrue("Missing immediate boundary: $it", required.contains(it)) }
        listOf(
            "mobile_ime_action",
            "canImeEnter=true",
            "scrollDirections",
            "text and editableValue as empty",
            "effect=\"unknown\"",
            "mobile_click",
            "mobile_wait",
        ).forEach { assertTrue("Missing workflow detail: $it", reference.contains(it)) }
        assertFalse(required.contains("expectedRevision"))
        assertFalse(required.contains("snapshotHash"))
        assertFalse(required.contains("submit=true"))
        assertFalse(required.contains("pollMillis"))
    }

    @Test fun onlyTheOwnedContractReceivesMobileUseRouting() {
        assertTrue(contracts.owns(descriptor.copy()))
        assertFalse(contracts.owns(null))
        assertFalse(contracts.owns(descriptor.copy(name = ToolName("mobile_unregistered"))))
        assertFalse(contracts.owns(descriptor.copy(origin = ToolOrigin.BuiltInOrigin)))
        assertFalse(contracts.owns(descriptor.copy(origin = ToolOrigin.PluginOrigin("other", "1", "mobile-use"))))
        assertFalse(contracts.owns(descriptor.copy(version = ToolVersion(2))))
        assertFalse(contracts.owns(descriptor.copy(timeout = 20.seconds)))
    }

    @Test fun readinessNamesMustBelongToThePublishedContractSet() {
        assertTrue(contracts.containsName("mobile_screen"))
        assertFalse(contracts.containsName("mobile_unregistered"))
        assertFalse(contracts.containsName(null))
    }
}
