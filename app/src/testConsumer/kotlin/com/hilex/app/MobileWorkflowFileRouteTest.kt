package com.hilex.app

import com.hilex.app.automation.AutomationModule
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.policy.PluginSelectionScope
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MobileWorkflowFileRouteTest {
    @Test fun workflowReadsAndWritesAreUnavailableInConsumerEvenWithABoundSelection() {
        val path = "scope:mobile-use:org.example.App"
        assertFalse(AppWorkspaceTools.isDocument("grep", path))
        val note = "$path/create-note.md"
        val calls =
            mapOf(
                "read" to
                    buildJsonObject {
                        put("path", path)
                        put("maxEntries", Long.MAX_VALUE)
                    },
                "glob" to
                    buildJsonObject {
                        put("path", path)
                        put("maxResults", Long.MAX_VALUE)
                    },
                "write" to
                    buildJsonObject {
                        put("path", note)
                        put("content", "---\nname: create-note\ndescription: Create a note\n---\nOpen the editor.")
                    },
            )
        for ((tool, args) in calls) {
            assertTrue(AppWorkspaceTools.isDocument(tool, if (tool == "write") note else path))
            val request =
                ExecutableToolCall(
                    "call",
                    tool,
                    "1",
                    args,
                    ExecutionTargetType.LOCAL_ANDROID,
                    Instant.MAX,
                    NoCancellation,
                    sessionId = "session",
                    authorizationScopeRef = PluginSelectionScope("consumer-selection").toScopeRef(),
                )
            val denied = ToolExecutorResult.Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", sideEffectFree = true)
            assertEquals(denied, AutomationModule.workflowFile(request))
            assertEquals(denied, AutomationModule.workflowFile(request.copy(authorizationScopeRef = null)))
        }
    }
}
