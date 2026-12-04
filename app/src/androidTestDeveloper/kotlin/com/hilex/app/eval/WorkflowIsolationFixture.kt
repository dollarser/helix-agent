package com.hilex.app.eval

import com.hilex.app.HelixApplication
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.MobileUseWorkflowEntry
import com.hilex.extensions.mobileuse.MobileUseWorkflowManagement
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.tools.framework.ToolDispatchRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONObject
import java.util.UUID

internal class WorkflowIsolationFixture(
    private val app: HelixApplication,
    private val pkg: String = "${app.packageName}.test",
    private val goal: String = "示例 " + UUID.randomUUID().toString().take(8),
    private val markdown: String = "# 打开列表\n\n1. 点按列表。\n2. 确认列表项可见。",
) : AutoCloseable {
    private val c = app.appContainer
    private val store = MobileUseWorkflowManagement.open(app)
    private var saved: MobileUseWorkflowEntry? = null

    fun prepare(row: JSONObject): MobileUseWorkflowEntry {
        val entry =
            inAuthorizedSession { session, turn ->
                val args =
                    JSONObject()
                        .put("packageName", pkg)
                        .put("goal", goal)
                        .put("markdown", markdown)
                        .put("expectedRevision", "new")
                val result = dispatch(session, turn, "ui_workflow_save", args) as ToolDispatchOutcome.Succeeded
                val payload = JSONObject(result.result.payload)
                check(payload.getString("status") == "saved")
                store
                    .list()
                    .single {
                        it.packageName == pkg && it.goal == goal && it.revision == payload.getString("revision")
                    }.also { saved = it }
            }
        check(entry.markdown == markdown)
        inAuthorizedSession { session, turn -> verifyPackages(session, turn, entry, row) }
        return entry
    }

    private fun <T> inAuthorizedSession(block: (String, String) -> T): T {
        val session = UUID.randomUUID().toString()
        val turn = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        c.storage.sessions.create(session, "Workflow fixture", null, null, now)
        try {
            c.storage.turns.start(turn, session, now)
            c.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                now,
            )
            check(selectMobileUseForTest(session, setOf(pkg), false))
            return block(session, turn)
        } finally {
            deselectMobileUseForTest(session)
            c.storage.deleteSessionPermanently(session)
        }
    }

    private fun verifyPackages(
        session: String,
        turn: String,
        entry: MobileUseWorkflowEntry,
        row: JSONObject,
    ) {
        fun lookup(target: String) =
            dispatch(session, turn, "ui_workflow_lookup", JSONObject().put("packageName", target).put("goal", goal))
        val found = JSONObject((lookup(pkg) as ToolDispatchOutcome.Succeeded).result.payload)
        check(found.getString("status") == "found" && found.getString("revision") == entry.revision)
        val workflow = found.getJSONObject("workflow")
        check(workflow.keys().asSequence().toSet() == setOf("packageName", "goal", "markdown"))
        check(workflow.getString("packageName") == pkg && workflow.getString("goal") == goal)
        check(workflow.getString("markdown") == markdown)
        val otherPackage = "com.hilex.feature.files.test"
        check(selectMobileUseForTest(session, setOf(otherPackage), false))
        val missing = JSONObject((lookup(otherPackage) as ToolDispatchOutcome.Succeeded).result.payload)
        check(
            missing.getString("status") == "missing" && goal !in missing.toString() &&
                entry.revision !in missing.toString() && !missing.has("workflow"),
        )
        val denied = lookup(pkg)
        check(
            denied is ToolDispatchOutcome.ExecutionFailed && denied.detail == "WORKFLOW_TARGET_NOT_AUTHORIZED",
        ) { "Unexpected package denial: $denied" }
        row.put("ownPackageFound", true).put("otherPackageMissing", true).put("outsideGrantDenied", true)
    }

    private fun dispatch(
        session: String,
        turn: String,
        name: String,
        args: JSONObject,
    ): ToolDispatchOutcome =
        c.toolPipeline.dispatcher.dispatch(
            ToolDispatchRequest(
                toolCallId = UUID.randomUUID().toString(),
                turnId = turn,
                sessionId = session,
                toolName = ToolName(name),
                toolVersion = requireNotNull(c.toolPipeline.resolveLatest(name)).version,
                args = Json.parseToJsonElement(args.toString()).jsonObject,
                mode = AgentMode.ACT,
                profile = SafetyProfile.ADVANCED,
                executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                dataOrigin = DataOrigin.WORKSPACE,
                scope = requireNotNull(AutomationPermissionCenter(app).conversationGrant(session)).scope,
                uiToken = "chat:$turn",
            ),
        )

    override fun close() {
        saved?.let { check(store.delete(it)) { "Fixture revision changed before cleanup" } }
    }
}
