package com.hilex.feature.conversation.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommandTitleTest {
    @Test fun validDescriptionWinsOtherwiseUseOnlyActualArguments() {
        val args = """{"script":"printf \"a b\" \"\"","description":"unvalidated","cwd":"/private"}"""
        assertEquals("Print sample", CommandTitle.title(args, "Print sample"))
        assertEquals("printf \"a b\" \"\"", CommandTitle.title(args, null))
        assertEquals("printf ok…", CommandTitle.title("""{"script":"printf ok\nprintf done"}""", ""))
        assertEquals("x".repeat(119) + "…", CommandTitle.title("""{"script":"${"x".repeat(150)}"}""", null))
    }

    @Test fun malformedSensitiveAndControlTextFallBackWithoutEcho() {
        for (args in listOf(
            "not json",
            "{}",
            """{"argv":[null]}""",
            """{"argv":["pwd"]}""",
            """{"script":" ","env":{"A":"private"}}""",
            """{"script":"echo --token private"}""",
            """{"script":"echo hello\ncurl -H 'Authorization: private'"}""",
            """{"script":"printf ghp_0123456789abcdefgh"}""",
            """{"script":"echo foo\u202ebar"}""",
            """{"argv":["pwd"],"script":"different"}""",
            """{"argv":false,"script":"pwd"}""",
            """{"argv":["pwd"],"script":null}""",
            """{"argv":null}""",
            """{"script":17}""",
            """{"script":"\u000bpwd"}""",
            """{"script":"pwd\u2029"}""",
        )) {
            assertNull(args, CommandTitle.title(args, null))
        }
    }

    @Test fun controlUsesOnlyAnUnambiguousOriginalTaskInTheCurrentRows() {
        val start = row("bash", "start", """{"script":"pwd","run_in_background":true}""")
        for (name in CommandTitle.controls.keys - "code_linux_job_read_log") {
            val args = if (name == "jobs_await") """{"handles":["start"]}""" else """{"originalCallId":"start"}"""
            val control = row(name, "control", args)
            assertEquals(
                start.requestSummary,
                CommandTitle
                    .attachOriginalTitles(listOf(start, control))
                    .last()
                    .originalJob
                    ?.arguments,
            )
            val foreground = start.copy(requestSummary = """{"script":"pwd"}""")
            assertNull(CommandTitle.attachOriginalTitles(listOf(foreground, control)).last().originalJob)
            assertNull(CommandTitle.attachOriginalTitles(listOf(control)).last().originalJob)
            assertNull(
                CommandTitle
                    .attachOriginalTitles(
                        listOf(start, start.copy(turnId = "other"), control),
                    ).last()
                    .originalJob,
            )
        }
        val multi = row("jobs_await", "wait", """{"handles":["start","another"]}""")
        assertNull(CommandTitle.attachOriginalTitles(listOf(start, multi)).last().originalJob)
    }

    @Test fun logReferenceRequiresExactTurnAndCallIncludingForegroundCommands() {
        val source = row("bash", "same", """{"script":"pwd"}""")
        val other = source.copy(turnId = "other", modelIntent = "Other command")

        fun log(ref: String) = row("code_linux_job_read_log", "log", """{"logRef":"$ref","source":"saved"}""")
        val rows = CommandTitle.attachOriginalTitles(listOf(source, other, log("other/same"), log("foreign/same")))
        assertEquals("Other command", rows[2].originalJob?.description)
        assertNull(rows[3].originalJob)
    }

    private fun row(
        name: String,
        id: String,
        args: String,
    ) = ToolTimelineRow("turn", id, name, args, "", null, null)
}
