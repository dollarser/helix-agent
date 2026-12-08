package com.hilex.app.eval

import com.hilex.app.HelixApplication
import com.hilex.app.runtimebridge.advanceBridgeTestTurn
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.MobileUseWorkflowEntry
import com.hilex.extensions.mobileuse.MobileUseWorkflowManagement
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
            inAuthorizedSession { _, turn ->
                val path = "scope:mobile-use:$pkg/$goal.md"
                val args = JSONObject().put("path", path).put("content", markdown)
                val result = dispatch(turn, "write", args) as ToolDispatchOutcome.Succeeded
                val receipt = JSONObject(result.result.payload)
                check(receipt.getString("path") == path && !receipt.getBoolean("overwritten"))
                store
                    .list()
                    .single {
                        it.packageName == pkg && it.goal == goal && it.markdown == markdown
                    }.also { saved = it }
            }
        check(entry.markdown == markdown)
        inAuthorizedSession { session, turn -> verifyPackages(session, turn, entry, row) }
        verifyDocumentChanges(row)
        return entry
    }

    fun verifyDocumentChanges(row: JSONObject) {
        val title = "Fixture ${UUID.randomUUID()}"
        val path = "scope:mobile-use:$pkg/$title.md"
        val target = JSONObject().put("path", path)
        inAuthorizedSession { _, turn ->
            val create = JSONObject().put("path", path).put("content", "Open the list.")
            check(dispatch(turn, "write", create) is ToolDispatchOutcome.Succeeded)
            check(dispatch(turn, "read", target) is ToolDispatchOutcome.Succeeded)
            val change = JSONObject().put("path", path).put("oldText", "the list").put("newText", "Settings")
            check(dispatch(turn, "edit", change) is ToolDispatchOutcome.Succeeded)
        }
        inAuthorizedSession { _, turn ->
            val result = dispatch(turn, "read", target) as ToolDispatchOutcome.Succeeded
            val original = JSONObject(result.result.payload).getString("text")
            check(original == "Open Settings.")
            val expanded = "$original\n\nConfirm the Settings title."
            val append = JSONObject().put("path", path).put("oldText", original).put("newText", expanded)
            check(dispatch(turn, "edit", append) is ToolDispatchOutcome.Succeeded)
        }
        inAuthorizedSession { _, turn ->
            val result = dispatch(turn, "read", target) as ToolDispatchOutcome.Succeeded
            val persisted = JSONObject(result.result.payload).getString("text")
            check(persisted == "Open Settings.\n\nConfirm the Settings title.")
            check(dispatch(turn, "files_delete", target) is ToolDispatchOutcome.Succeeded)
        }
        inAuthorizedSession { _, turn ->
            check(dispatch(turn, "read", target) is ToolDispatchOutcome.ExecutionFailed)
            val directory = JSONObject().put("path", "scope:mobile-use:$pkg")
            val listing = dispatch(turn, "read", directory) as ToolDispatchOutcome.Succeeded
            check(title !in JSONObject(listing.result.payload).getJSONArray("entries").toString())
        }
        row.put("editedDocumentReadInNewSession", true).put("deletedDocumentAbsentInNewSession", true)
    }

    private fun <T> inAuthorizedSession(block: (String, String) -> T): T {
        val session = UUID.randomUUID().toString()
        val turn = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        c.storage.sessions.create(session, "Workflow fixture", null, null, now)
        try {
            c.storage.turns.start(turn, session, now)
            advanceBridgeTestTurn(app, turn)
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
        fun read(path: String) = dispatch(turn, "read", JSONObject().put("path", path))
        val path = "scope:mobile-use:$pkg/$goal.md"
        val found = JSONObject((read(path) as ToolDispatchOutcome.Succeeded).result.payload)
        check(found.getString("path") == path && found.getString("text") == entry.markdown && found.getBoolean("eof"))
        val otherPackage = "com.hilex.feature.files.test"
        check(selectMobileUseForTest(session, setOf(otherPackage), false))
        val other = read("scope:mobile-use:$otherPackage") as ToolDispatchOutcome.Succeeded
        val listing = JSONObject(other.result.payload)
        val names = listing.getJSONArray("entries")
        check((0 until names.length()).none { names.getString(it).substringAfterLast('/') == "$goal.md" })
        val denied = read(path)
        check(denied is ToolDispatchOutcome.Denied || denied is ToolDispatchOutcome.ExecutionFailed) {
            "Unexpected package access: $denied"
        }
        row.put("ownPackageFound", true).put("otherPackageMissing", true).put("outsideGrantDenied", true)
    }

    private fun dispatch(
        turn: String,
        name: String,
        args: JSONObject,
    ): ToolDispatchOutcome =
        c.toolExecution.dispatchToolCall(UUID.randomUUID().toString(), turn, name, args.toString(), AgentMode.ACT)

    override fun close() {
        saved?.let { check(store.delete(it)) { "Fixture missing at cleanup" } }
    }
}
