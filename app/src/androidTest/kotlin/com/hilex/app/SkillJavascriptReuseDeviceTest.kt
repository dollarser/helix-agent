package com.hilex.app

import androidx.test.core.app.ApplicationProvider
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.skills.SkillEnablementScope
import com.hilex.extensions.skills.SkillSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SkillJavascriptReuseDeviceTest {
    @Test
    fun selectedLibraryRunsAsStaticCodeWithSeparateJsonInput() {
        val container = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
        val id = "js-library-${UUID.randomUUID()}"
        val now = System.currentTimeMillis()
        container.storage.sessions.create(id, "Bundled JS library", null, null, now)
        try {
            container.storage.turns.start(id, id, now)
            container.storage.sessionPermissionConfigs.setForSession(
                id,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                now,
            )
            var sequence = 0

            fun call(
                name: String,
                args: JsonObject,
            ) = container.toolExecution.dispatchToolCall("$id-${++sequence}", id, name, args.toString())

            val key =
                container.skillRepository
                    .list(id)
                    .single { it.key.source == SkillSource.BUILT_IN && it.key.name == "data-transform" }
                    .key
            container.skillRepository.setEnabled(key, true, SkillEnablementScope.SESSION, id)
            val resource =
                call(
                    "skills_read",
                    buildJsonObject {
                        put("source", key.source.name)
                        put("ownerId", key.ownerId)
                        put("name", key.name)
                        put("path", "scripts/count-values.js")
                    },
                ).payload()
            assertEquals("scripts/count-values.js", resource.getValue("path").jsonPrimitive.content)
            assertEquals("utf-8", resource.getValue("encoding").jsonPrimitive.content)
            val code = resource.getValue("content").jsonPrimitive.content + "\nreturn valueCounts.count(input);"

            fun run(input: String) =
                call(
                    "code_javascript_run",
                    buildJsonObject {
                        put("code", code)
                        put("input", Json.parseToJsonElement(input))
                    },
                )

            val result =
                run("""["梨","__proto__","梨"]""")
                    .payload()
                    .getValue("result")
                    .jsonPrimitive.content
            assertEquals(
                Json.parseToJsonElement("""[{"value":"梨","count":2},{"value":"__proto__","count":1}]"""),
                Json.parseToJsonElement(result),
            )
            val invalid = run("[1]")
            assertTrue("$invalid", invalid is ToolDispatchOutcome.ExecutionFailed)
        } finally {
            container.toolPipeline.endTurn(id)
            container.storage.deleteSessionPermanently(id)
        }
    }

    private fun ToolDispatchOutcome.payload(): JsonObject {
        assertTrue("$this", this is ToolDispatchOutcome.Succeeded)
        return Json.parseToJsonElement((this as ToolDispatchOutcome.Succeeded).result.payload).jsonObject
    }
}
