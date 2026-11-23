package com.helix.app.eval

import com.helix.app.HelixApplication
import com.helix.core.model.AgentMode
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.SafetyProfile
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.ToolDispatchOutcome
import com.helix.core.model.ToolName
import com.helix.core.policy.DataOrigin
import com.helix.core.policy.SessionPermissionConfig
import com.helix.extensions.mobileuse.MobileUseWorkflowEntry
import com.helix.extensions.mobileuse.MobileUseWorkflowManagement
import com.helix.extensions.mobileuse.automation.AutomationPermissionCenter
import com.helix.tools.framework.ToolDispatchRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONObject
import java.util.UUID

internal class WorkflowIsolationFixture(
    private val app: HelixApplication,
) : AutoCloseable {
    private val c = app.appContainer
    private val store = MobileUseWorkflowManagement.open(app)
    private val pkg = "${app.packageName}.test"
    private val goal = "sample-" + List(16) { ('a'..'z').random() }.joinToString("")
    private var saved: MobileUseWorkflowEntry? = null

    fun prepare(row: JSONObject): MobileUseWorkflowEntry {
        val session = UUID.randomUUID().toString()
        val turn = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        c.storage.sessions.create(session, "Isolation fixture", null, null, now)
        try {
            c.storage.turns.start(turn, session, now)
            c.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                now,
            )
            check(selectMobileUseForTest(session, setOf(pkg), false))
            val args =
                JSONObject(
                    """{"versionCode":"unknown","steps":[{"action":"tap","role":"list"}],
                    "verify":{"predicate":"visible","role":"item"},"expectedRevision":"new"}""",
                ).put("packageName", pkg)
                    .put("goal", goal)
            val result = dispatch(session, turn, "ui_workflow_save", args) as ToolDispatchOutcome.Succeeded
            val payload = JSONObject(result.result.payload)
            val entry =
                store.list().single {
                    it.packageName == pkg && it.goal == goal &&
                        it.revision == payload.getString("revision")
                }
            saved = entry
            check(payload.getString("status") == "saved")
            verifyPackages(session, turn, entry, row)
            return entry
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
        val otherPackage = "com.helix.feature.files.test"
        check(selectMobileUseForTest(session, setOf(otherPackage), false))
        val missing = JSONObject((lookup(otherPackage) as ToolDispatchOutcome.Succeeded).result.payload)
        check(
            missing.getString("status") == "missing" && goal !in missing.toString() &&
                entry.revision !in missing.toString(),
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
