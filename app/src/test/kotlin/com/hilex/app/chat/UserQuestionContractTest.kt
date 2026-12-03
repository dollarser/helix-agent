package com.hilex.app.chat

import com.helix.core.model.ModelRequest
import com.helix.provider.openai.chat.ChatCompletionsRequestEncoder
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.infrastructure.prompt.packagedPromptTemplates
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserQuestionContractTest {
    @Test fun packagedQuestionGuidancePassesTheActualModelSchemaAndPresentationPath() {
        val descriptor = UserQuestionTool.descriptor()
        val schema = ToolModelSchemaProjection.project(descriptor)
        assertEquals("ask_user", schema.name.value)
        assertTrue(schema.description.contains("AWAITING_ANSWER"))
        assertTrue(schema.description.contains("Answers do not grant tool permissions"))
        assertTrue(schema.description.none { it.code in 0x00..0x1F || it.code in 0x7F..0x9F })
    }

    @Test fun packagedQuestionToolPassesProductionRegistrationValidation() {
        val descriptor = UserQuestionTool.descriptor()
        val registry =
            com.helix.tools.framework
                .ToolRegistry()
        registry.register(
            descriptor,
            object : com.helix.tools.framework.ToolExecutor {
                override fun execute(call: com.helix.tools.framework.ExecutableToolCall) =
                    com.helix.tools.framework.ToolExecutorResult.Cancelled
            },
        )
        assertEquals("ask_user", descriptor.name.value)
        assertEquals(com.helix.core.model.ToolOperationClass.METADATA, descriptor.operationClass)
    }

    @Test fun supportsChoicesAndCustomOnlyQuestions() {
        val choices =
            UserQuestionService.decode(
                "q",
                "s",
                Json
                    .parseToJsonElement(
                        """{"question":"Which format?","options":["PDF","Markdown"],"multiple":true}""",
                    ).jsonObject,
            )
        assertEquals(listOf("PDF", "Markdown"), choices.options)
        assertTrue(choices.multiple)
        val custom =
            UserQuestionService.decode(
                "q",
                "s",
                Json
                    .parseToJsonElement(
                        """{"question":"What should the report cover?"}""",
                    ).jsonObject,
            )
        assertTrue(custom.options.isEmpty())
    }

    private val format = UserQuestionService.Question("q", "s", "Format?", listOf("PDF", "Markdown", "CSV"), false)

    @Test fun switchingOptionsAfterTypingSubmitsOnlyTheFinalSelection() {
        val typed = UserQuestionService.AnswerDraft().toggle("CSV", false).edit("Earlier text")
        assertTrue(typed.selected.isEmpty())
        val switched = typed.toggle("PDF", false).toggle("Markdown", false)
        assertEquals("", switched.custom)
        assertEquals(setOf("Markdown"), switched.selected)
        assertEquals("Format?\nMarkdown", switched.submission(format).text)
    }

    @Test fun multiselectSubmitsRemainingLabelsInQuestionOrderAndCanSwitchToCustom() {
        val question = format.copy(multiple = true)
        val selected =
            UserQuestionService
                .AnswerDraft()
                .edit("Old")
                .toggle("CSV", true)
                .toggle("Markdown", true)
                .toggle("PDF", true)
                .toggle("Markdown", true)
        assertEquals("Format?\nPDF; CSV", selected.submission(question).text)
        val custom = selected.edit("  Plain text  ")
        assertTrue(custom.selected.isEmpty())
        assertEquals("Format?\nPlain text", custom.submission(question).text)
    }

    @Test fun modelRequestCarriesTheSubmittedAnswerAsUserText() {
        val choice = UserQuestionService.AnswerDraft().edit("Old answer").toggle("PDF", false)
        val submission = choice.submission(format)
        val rows =
            listOf(
                ChatHistoryBuilder.PersistedRow(null, "ASSISTANT", UserQuestionService.KIND, format.text),
                ChatHistoryBuilder.PersistedRow("turn", "USER", ChatHistoryBuilder.KIND_TEXT, submission.text),
            )
        val request = ModelRequest("fixture", ChatHistoryBuilder.toModelMessagesStrict(rows))
        val wire = ChatCompletionsRequestEncoder { error("Text answer has no images") }.encode(request)
        val message =
            Json
                .parseToJsonElement(wire)
                .jsonObject
                .getValue("messages")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("user", message.getValue("role").jsonPrimitive.content)
        assertEquals("Format?\nPDF", message.getValue("content").jsonPrimitive.content)
    }

    @Test fun freeTextOnlyRequiresANonblankAnswer() {
        val question = format.copy(options = emptyList())
        val draft = UserQuestionService.AnswerDraft().edit("Plain text")
        assertEquals("Format?\nPlain text", draft.submission(question).text)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { draft.edit(" ").submission(question) }
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateOptionsAreRejected() {
        UserQuestionService.decode(
            "q",
            "s",
            Json
                .parseToJsonElement(
                    """{"question":"Pick","options":["same","same"]}""",
                ).jsonObject,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankQuestionIsRejected() {
        UserQuestionService.decode("q", "s", Json.parseToJsonElement("""{"question":" "}""").jsonObject)
    }

    @Test fun shippedGuidanceSeparatesAnswersFromApproval() {
        val guidance = packagedPromptTemplates.text("ask-user")
        assertTrue(guidance.contains("Answers do not grant tool permissions"))
        assertTrue(guidance.contains("Continue independent work"))
    }
}
