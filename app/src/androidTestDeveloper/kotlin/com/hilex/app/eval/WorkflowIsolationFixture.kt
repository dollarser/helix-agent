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
import org.junit.Assert.assertThrows
import java.util.UUID

internal fun workflowSkillMarkdown(
    name: String,
    description: String,
    body: String,
): String = "---\nname: $name\ndescription: $description\n---\n$body"

internal class WorkflowIsolationFixture(
    private val app: HelixApplication,
    private val pkg: String = "${app.packageName}.test",
    private val goal: String = "example-" + UUID.randomUUID().toString().take(8),
    private val markdown: String =
        workflowSkillMarkdown(goal, "Inspect the list in the test app.", "# 打开列表\n\n1. 点按列表。\n2. 确认列表项可见。"),
) : AutoCloseable {
    private val c = app.appContainer
    private val store = MobileUseWorkflowManagement.open(app)
    private var saved: MobileUseWorkflowEntry? = null

    fun prepare(row: JSONObject): MobileUseWorkflowEntry {
        val entry =
            inFixtureSession { _, turn ->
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
        inFixtureSession { session, turn ->
            val key = entry.workflowSkillKey()
            check(c.skillRepository.listForModel(session, turn).any { it.key == key })
            check(c.skillRepository.read(key, session, turn).rawContent == entry.markdown)
            val path = "scope:mobile-use:$pkg/$goal.md"
            val read = dispatch(turn, "read", JSONObject().put("path", path)) as ToolDispatchOutcome.Succeeded
            val payload = JSONObject(read.result.payload)
            check(
                payload.getString("path") == path && payload.getString("text") == markdown && payload.getBoolean("eof"),
            )
            val otherDirectory = JSONObject().put("path", "scope:mobile-use:${app.packageName}")
            val listing = dispatch(turn, "read", otherDirectory) as ToolDispatchOutcome.Succeeded
            val names = JSONObject(listing.result.payload).getJSONArray("entries")
            check((0 until names.length()).none { names.getString(it).substringAfterLast('/') == "$goal.md" })
        }
        verifyUnselected(entry)
        row.put("crossPackageSkillRead", true)
        verifyDocumentChanges(row)
        return entry
    }

    private fun verifyDocumentChanges(row: JSONObject) {
        val title = "fixture-${UUID.randomUUID()}"
        val document = workflowSkillMarkdown(title, "Navigate in the test app.", "Open the list.")
        val path = "scope:mobile-use:$pkg/$title.md"
        val target = JSONObject().put("path", path)
        inFixtureSession { _, turn ->
            val create = JSONObject().put("path", path).put("content", document)
            check(dispatch(turn, "write", create) is ToolDispatchOutcome.Succeeded)
            check(dispatch(turn, "read", target) is ToolDispatchOutcome.Succeeded)
            val change = JSONObject().put("path", path).put("oldText", "the list").put("newText", "Settings")
            check(dispatch(turn, "edit", change) is ToolDispatchOutcome.Succeeded)
        }
        inFixtureSession { _, turn ->
            val result = dispatch(turn, "read", target) as ToolDispatchOutcome.Succeeded
            val original = JSONObject(result.result.payload).getString("text")
            check(original == document.replace("the list", "Settings"))
            val expanded = "$original\n\nConfirm the Settings title."
            val append = JSONObject().put("path", path).put("oldText", original).put("newText", expanded)
            check(dispatch(turn, "edit", append) is ToolDispatchOutcome.Succeeded)
        }
        val updated = document.replace("the list", "Settings") + "\n\nConfirm the Settings title."
        val note = MobileUseWorkflowEntry(pkg, title, updated)
        verifyUnselected(note)
        inFixtureSession { session, turn ->
            val key = note.workflowSkillKey()
            check(c.skillRepository.listForModel(session, turn).any { it.key == key })
            check(c.skillRepository.read(key, session, turn).rawContent == updated)
            val result = dispatch(turn, "read", target) as ToolDispatchOutcome.Succeeded
            val persisted = JSONObject(result.result.payload).getString("text")
            check(persisted == updated)
            check(dispatch(turn, "files_delete", target) is ToolDispatchOutcome.Succeeded)
        }
        inFixtureSession { _, turn ->
            check(dispatch(turn, "read", target) is ToolDispatchOutcome.ExecutionFailed)
            val directory = JSONObject().put("path", "scope:mobile-use:$pkg")
            val listing = dispatch(turn, "read", directory) as ToolDispatchOutcome.Succeeded
            check(title !in JSONObject(listing.result.payload).getJSONArray("entries").toString())
        }
        row.put("editedDocumentReadInNewSession", true).put("deletedDocumentAbsentInNewSession", true)
    }

    private fun <T> inFixtureSession(
        selected: Boolean = true,
        block: (String, String) -> T,
    ): T {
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
            check(pkg != app.packageName)
            MobileUseEvaluationSelection(app).use { selection ->
                if (selected) {
                    selection.select(session, setOf(app.packageName), wholePhone = false)
                    selection.useMainDisplay()
                }
                return block(session, turn)
            }
        } finally {
            c.storage.deleteSessionPermanently(session)
        }
    }

    private fun verifyUnselected(entry: MobileUseWorkflowEntry) {
        inFixtureSession(selected = false) { session, turn ->
            val key = entry.workflowSkillKey()
            check(c.skillRepository.listForModel(session, turn).none { it.key.name == key.name })
            assertThrows(IllegalArgumentException::class.java) { c.skillRepository.read(key, session, turn) }
            val path = "scope:mobile-use:$pkg/${entry.goal}.md"
            val target = JSONObject().put("path", path)
            val read = dispatch(turn, "read", target)
            check(read is ToolDispatchOutcome.Denied || read is ToolDispatchOutcome.ExecutionFailed) { "$read" }
            val write = dispatch(turn, "write", target.put("content", entry.markdown + "\nConfirm the page title."))
            check(write is ToolDispatchOutcome.Denied || write is ToolDispatchOutcome.ExecutionFailed) { "$write" }
            check(entry in store.list())
        }
    }

    fun verifyUiScope() {
        inFixtureSession { _, turn ->
            val launch = dispatch(turn, "ui_launch", JSONObject().put("packageName", pkg))
            check(
                launch is ToolDispatchOutcome.ExecutionFailed && launch.sideEffectFree &&
                    "TARGET_NOT_ALLOWLISTED" in launch.detail,
            ) { "Unexpected out-of-scope launch: $launch" }
        }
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
