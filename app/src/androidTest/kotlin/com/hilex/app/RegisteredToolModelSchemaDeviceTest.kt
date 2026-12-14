package com.hilex.app

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.application.tools.SkillReadArguments
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.mcp.ToolDiscoveryMetadata
import com.hilex.app.mcp.ToolDiscoveryWorkset
import com.hilex.core.agent.ModelInputEstimate
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource
import com.hilex.feature.conversation.presentation.ToolPurpose
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import com.hilex.feature.conversation.R as ConversationR

class RegisteredToolModelSchemaDeviceTest {
    @Test fun fixedRegistrationsMatchTheReviewedModelContractsForThisEdition() {
        val container = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
        val developer = DistributionModuleRegistry.EDITION == "developer"
        val plugins = container.pluginService
        val bundled = plugins.list().filter { it.native?.pluginId in setOf("browser", "documents", "mobile-use") }
        val disabled = bundled.filterNot { it.enabled }
        val session = UUID.randomUUID().toString()
        container.storage.sessions.create(session, "Tool registration fixture", null, null, 0)
        try {
            disabled.forEach { plugins.setEnabled(it.id, true) }
            val pipeline = container.toolPipeline
            val fixed =
                pipeline.registry.all().filter {
                    it.origin == ToolOrigin.BuiltInOrigin || it.origin is ToolOrigin.PluginOrigin
                }
            val expected = if (developer) common + developerOnly else common
            assertEquals(expected, fixed.map { it.name.value }.toSet())
            assertEquals(expected.size, fixed.size)
            assertDiscoveryAndPresentation(fixed)
            assertPublicSchemas(fixed)
            val documents = bundled.single { it.native?.pluginId == "documents" }
            val discover = pipeline.mcpDiscovery
            val tool = "documents_read"

            fun visible() = discover.visible(session, fixed).map { it.name.value }
            assertFalse(tool in visible())
            assertEquals(emptyList<String>(), discover.search(session, tool, 1).map { it.name.value })
            plugins.catalog.select(session, documents.id, true)
            visible()
            assertEquals(listOf(tool), discover.search(session, tool, 1).map { it.name.value })
            assertTrue(tool in visible())
            plugins.catalog.select(session, documents.id, false)
            assertFalse(tool in visible())
        } finally {
            container.storage.deleteSessionPermanently(session)
            disabled.forEach { plugins.setEnabled(it.id, false) }
        }
    }

    private fun assertDiscoveryAndPresentation(fixed: List<ToolDescriptor>) {
        val stream = requireNotNull(javaClass.getResourceAsStream("/tool-discovery-aliases.json"))
        val resource = stream.bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val aliases = resource.getValue("operations").jsonObject
        assertEquals(common + developerOnly, aliases.keys)
        for (descriptor in fixed) {
            val name = descriptor.name.value
            assertTrue("$name purpose", ToolPurpose.actionRes(name) != ConversationR.string.tool_purpose_execute)
            val terms = aliases.getValue(name).jsonPrimitive.content
            assertTrue(
                "$name operation",
                terms.isNotBlank() && terms.lowercase() in ToolDiscoveryMetadata.of(descriptor).searchText,
            )
        }
    }

    private fun assertPublicSchemas(fixed: List<ToolDescriptor>) {
        val skill = SkillKey(SkillSource.USER_IMPORTED, "guide", "fixture")
        val selectors = SkillReadArguments.selectors(listOf(skill, skill.copy(ownerId = "other")))
        for (descriptor in fixed) {
            val name = descriptor.name.value
            val projected = ToolModelSchemaProjection.project(descriptor, selectors)
            val root = Json.parseToJsonElement(projected.inputSchemaJson).jsonObject
            assertEquals("$name description", descriptor.description, projected.description)
            val fields = root["properties"]?.jsonObject?.keys.orEmpty()
            if (fields.isEmpty()) {
                assertTrue("$name missing arguments", descriptor.inputSchema["properties"]?.jsonObject.isNullOrEmpty())
            }
            val required = root["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
            assertTrue("$name required", fields.containsAll(required))
            assertEquals("$name root", JsonPrimitive("object"), root["type"])
            if (name in setOf("skills_read", "skills_scripts", "skills_run")) {
                val input =
                    root
                        .getValue("properties")
                        .jsonObject
                        .getValue("skill")
                        .jsonObject
                assertEquals("$name skill type", JsonPrimitive("string"), input["type"])
                val names = listOf("USER_IMPORTED:fixture:guide", "USER_IMPORTED:other:guide").map(::JsonPrimitive)
                assertEquals("$name skill enum", names.takeIf { name == "skills_read" }, input["enum"])
                if (name == "skills_read") {
                    assertTrue("path" in root.getValue("properties").jsonObject)
                    assertFalse(JsonPrimitive("path") in root.getValue("required").jsonArray)
                }
            }
            assertEquals(
                "$name.additionalProperties",
                JsonPrimitive(false).takeIf { name in closed },
                root["additionalProperties"],
            )
            assertEquals(
                "$name workset cost",
                ModelInputEstimate.toolBytes(projected),
                ToolDiscoveryWorkset.bytes(descriptor, selectors),
            )
        }
    }

    // Independent expected names from the five tool-schema comparison tables.
    private fun names(value: String) = value.trim().split(Regex("\\s+")).toSet()

    private val common =
        names(
            """
            read write edit glob grep view_image files_stat files_mkdir files_copy files_move files_delete
            files_archive files_extract code_javascript_run time_now session_list session_status session_history
            session_search session_read session_rename session_archive session_restore session_create
            session_queue session_steer goal_get goal_create goal_update ask_user plan_submit
            todo_write memory_list memory_search memory_read memory_write memory_edit memory_delete
            knowledge_search knowledge_read skills_list skills_read skills_scripts
            skills_preview skills_install skills_enable skills_disable skills_remove plugins_preview
            plugins_install settings_inspect settings_apply provider_setup tools_search tools_read_result
            browser_tabs browser_open browser_search browser_navigate browser_history browser_reload
            browser_snapshot browser_find browser_wait browser_click browser_type browser_select browser_press
            browser_submit browser_scroll browser_screenshot browser_upload browser_download web_search
            web_fetch http_fetch device_info device_open_url device_open_settings hilex_open_page
            hilex_permission_status hilex_request_permission device_clipboard_read device_clipboard_write
            device_share device_open_file device_notifications_query
            device_prepare_calendar_event device_create_calendar_event hilex_create_reminder
            hilex_list_reminders hilex_cancel_reminder documents_inspect documents_read documents_view
            documents_html_to_pdf documents_edit
            """,
        )

    private val developerOnly =
        names(
            """
            bash code_linux_job_status code_linux_job_cancel code_linux_job_collect code_linux_job_read_log
            jobs_await skills_run mobile_apps mobile_launch mobile_screen mobile_find mobile_click
            mobile_long_press mobile_set_text mobile_ime_action mobile_set_value mobile_scroll mobile_swipe mobile_type mobile_wait mobile_system
            mobile_gesture mobile_capture_series root_status root_file_read root_package_info root_process_list
            root_log_read
            """,
        )

    private val closed =
        names(
            """
            view_image goal_get goal_create ask_user todo_write tools_search browser_tabs browser_open
            browser_navigate browser_history browser_reload browser_snapshot browser_find browser_wait
            browser_click browser_type browser_select browser_press browser_scroll browser_screenshot
            browser_upload
            """,
        )
}
