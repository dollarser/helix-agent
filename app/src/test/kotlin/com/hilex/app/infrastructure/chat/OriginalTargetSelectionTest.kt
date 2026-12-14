package com.hilex.app.infrastructure.chat

import com.hilex.app.agent.WorkflowReviewTarget
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginalTargetSelectionTest {
    private val move =
        OriginalCallFact(
            "move",
            "files_move",
            WorkflowReviewTarget.builtIn,
            "INTERRUPTED",
            obj("""{"source":"scope:ws:pending.txt","destination":"scope:ws:archived.txt"}"""),
            "ws",
            false,
        )

    @Test fun onlyTheBoundDestinationIsOfferedForUnknownOrJustCompletedMove() {
        for (call in listOf(move, move.copy(state = "COMPLETED", verified = true))) {
            val selection = OriginalTargetSelection()
            selection.record(call)
            val check = selection.targets("move").single()
            assertEquals("read", check.tool)
            assertEquals(obj("""{"path":"scope:ws:archived.txt"}"""), check.arguments)
            if (call.verified) assertTrue(selection.targets("unrelated-script").isEmpty())
            selection.record(
                move.copy(id = "reader", name = "read", state = "COMPLETED", args = check.arguments, verified = true),
            )
            assertTrue(selection.targets("reader").isEmpty())
        }
    }

    @Test fun closedModelOrSettledWriteAloneNeedsNoObservation() {
        val selection = OriginalTargetSelection()
        val settled = move.copy(state = "COMPLETED", verified = true)
        selection.record(settled)
        for (state in listOf("COMPLETED", "FAILED", "CANCELLED", null)) {
            val eligibleId = settled.id.takeIf { unfinishedMoveReadback("round-1", "round-1", state) }
            assertTrue(selection.targets(eligibleId).isEmpty())
        }
        assertTrue(!unfinishedMoveReadback("round-1", "unrelated", "INTERRUPTED"))
        assertTrue(unfinishedMoveReadback("round-1", "round-1", "INTERRUPTED"))
        for (name in listOf("write", "edit", "files_mkdir", "files_delete")) {
            val write = settled.copy(name = name, args = obj("""{"path":"scope:ws:result.txt"}"""))
            val writes = OriginalTargetSelection()
            writes.record(write)
            assertTrue(writes.targets(write.id).isEmpty())
        }
    }

    @Test fun wrongScopeOwnerStateOrUnboundPathCannotCreateAnInspection() {
        val calls =
            listOf(
                move.copy(workspace = null),
                move.copy(owner = "untrusted"),
                move.copy(state = "DENIED"),
                move.copy(state = "COMPLETED"),
                move.copy(args = obj("""{"destination":"archived.txt"}""")),
                move.copy(args = obj("""{"destination":"scope:ws:dir/../archive.txt"}""")),
            )
        calls.forEach { call ->
            val selection = OriginalTargetSelection()
            selection.record(call)
            assertTrue(selection.targets("move").isEmpty())
        }
    }

    @Test fun workflowReadUsesTheExactAuthorizedDocumentShapeNotAFileStatOrDirectory() {
        val selection = OriginalTargetSelection()
        val path = "scope:mobile-use:com.example.app/check.md"
        selection.record(move.copy(name = "write", workspace = null, args = obj("""{"path":"$path"}""")))
        assertEquals(JsonPrimitive(path), selection.targets("move").single().arguments["path"])
        val other = OriginalTargetSelection()
        other.record(move.copy(name = "files_copy", args = obj("""{"destination":"$path"}""")))
        assertTrue(other.targets("move").isEmpty())
    }

    @Test fun setTextCanCheckTheReadableFieldButCannotAttestToAClickOrReplayItsValue() {
        val mobile = move.copy(owner = WorkflowReviewTarget.owner, workspace = null)
        val set =
            mobile.copy(
                name = "mobile_set_text",
                args = obj("""{"target":{"ref":"one"},"value":"private input"}"""),
            )

        fun snapshot(redacted: Boolean) =
            mobile.copy(name = "mobile_screen", state = "COMPLETED", verified = true) {
                obj(
                    """{"view":"tree","status":"SUCCESS","package":"com.example.app","nodes":[
                        {"ref":"one","resourceId":"field","editable":true,"redacted":$redacted}]}""",
                )
            }
        val selection = OriginalTargetSelection()
        selection.record(snapshot(false))
        selection.record(set)
        val target = selection.targets(set.id).single()
        assertEquals("mobile_find", target.tool)
        assertEquals(obj("""{"selector":{"package":"com.example.app","resourceId":"field"}}"""), target.arguments)
        val readback = mobile.copy(name = "mobile_find", args = target.arguments, state = "COMPLETED", verified = true)
        val incomplete =
            listOf(
                "",
                """, "captureComplete":false, "hasMoreResults":false""",
                """, "captureComplete":true, "hasMoreResults":true""",
            )
        for (flags in incomplete) {
            selection.record(readback.copy { obj("""{"status":"NOT_FOUND"$flags}""") })
            assertEquals(target, selection.targets(set.id).single())
        }
        val absent = obj("""{"status":"NOT_FOUND","captureComplete":true,"hasMoreResults":false}""")
        selection.record(readback.copy { absent })
        assertTrue(selection.targets(set.id).isEmpty())
        val stale = OriginalTargetSelection()
        stale.record(snapshot(false))
        stale.record(mobile.copy(name = "mobile_scroll"))
        stale.record(set)
        assertTrue(stale.targets(set.id).isEmpty())
        val other = OriginalTargetSelection()
        other.record(snapshot(true))
        other.record(set)
        other.record(set.copy(name = "mobile_click"))
        assertTrue(other.targets(set.id).isEmpty())
    }

    private fun obj(text: String) = requireNotNull(parseEvidenceObject(text))
}
