package com.hilex.app.chat

import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Questions and dismissals are durable conversation metadata; answers use ordinary input admission. */
class UserQuestionService(
    private val storage: HelixStorage,
) {
    data class Question(
        val id: String,
        val sessionId: String,
        val text: String,
        val options: List<String>,
        val multiple: Boolean,
        val answerRequestId: String = "answer:$id",
    )

    data class AnswerDraft(
        val selected: Set<String> = emptySet(),
        val custom: String = "",
    ) {
        fun toggle(
            option: String,
            multiple: Boolean,
        ): AnswerDraft =
            AnswerDraft(
                selected =
                    when {
                        option in selected -> selected - option
                        multiple -> selected + option
                        else -> setOf(option)
                    },
            )

        fun edit(text: String): AnswerDraft =
            when {
                text.length > 4000 -> this
                text.isBlank() -> copy(custom = text)
                else -> AnswerDraft(custom = text)
            }

        fun submission(question: Question): ChatSubmission {
            require(selected.all { it in question.options })
            require(question.multiple || selected.size <= 1)
            require(custom.length <= 4000 && (custom.isBlank() || selected.isEmpty()))
            val value = custom.trim().ifBlank { question.options.filter { it in selected }.joinToString("; ") }
            require(value.isNotBlank())
            return ChatSubmission(question.sessionId, 0, question.answerRequestId, "${question.text}\n$value")
        }
    }

    fun offer(
        id: String,
        sessionId: String,
        turnId: String?,
        args: JsonObject,
    ) {
        decode(id, sessionId, args)
        storage.withTransaction {
            if (storage.messages.find(id) == null) {
                storage.messages.append(id, sessionId, turnId, "ASSISTANT", KIND, args.toString())
            }
        }
    }

    suspend fun pending(sessionId: String): List<Question> = observePending(sessionId).first()

    fun observePending(sessionId: String): Flow<List<Question>> =
        storage.sessionInputs
            .observeQuestionRows(sessionId, KIND, DISMISSED)
            .distinctUntilChanged()
            .map { rows -> rows.mapNotNull(::pendingQuestion) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)

    private fun pendingQuestion(facts: com.hilex.core.storage.dao.QuestionRow): Question? {
        val row = facts.message
        val requestId = QuestionAnswerAttempt.next(row.id, facts.answerState, facts.answerSequence) ?: return null
        return try {
            val args = readBody(row)?.let(Json::parseToJsonElement) as? JsonObject
            args?.let { decode(row.id, row.sessionId, it).copy(answerRequestId = requestId) }
        } catch (_: IllegalArgumentException) {
            android.util.Log.w("UserQuestion", "Ignored malformed question metadata")
            null
        }
    }

    private fun readBody(row: com.hilex.core.storage.entity.MessageEntity): String? =
        try {
            storage.messages.readContentBounded(row, 32 * 1024)
        } catch (_: java.io.IOException) {
            android.util.Log.w("UserQuestion", "Question metadata is unavailable")
            null
        } catch (_: IllegalArgumentException) {
            android.util.Log.w("UserQuestion", "Question metadata reference is invalid")
            null
        }

    suspend fun dismiss(question: Question) =
        withContext(Dispatchers.IO) {
            storage.withTransaction {
                val id = "dismiss:${question.id}"
                if (storage.messages.find(id) == null) {
                    storage.messages.append(id, question.sessionId, null, "SYSTEM", DISMISSED, question.id)
                }
            }
        }

    suspend fun answer(
        question: Question,
        draft: AnswerDraft,
        chat: ChatService,
    ): Boolean {
        require(pending(question.sessionId).any { it == question }) { "Question is no longer pending" }
        val result = chat.sendQuestionAnswer(draft.submission(question)).await().outcome
        return result is ChatSubmissionOutcome.Accepted || result is ChatSubmissionOutcome.Enqueued
    }

    companion object {
        const val KIND = "user_question"
        const val DISMISSED = "user_question_dismissed"

        const val HISTORY = "user_question_history"

        internal fun forkKind(kind: String): String = if (kind == KIND || kind == DISMISSED) HISTORY else kind

        internal fun decode(
            id: String,
            sessionId: String,
            args: JsonObject,
        ): Question {
            fun text(value: kotlinx.serialization.json.JsonElement?): String =
                requireNotNull((value as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }).content
            val text = text(args["question"])
            val options =
                args["options"]
                    ?.let { value ->
                        requireNotNull(value as? JsonArray).map { text(it) }
                    }.orEmpty()
            require(text.isNotBlank() && text.length <= 1000)
            require(options.size <= 6 && options.distinct().size == options.size)
            require(options.all { it.isNotBlank() && it.length <= 200 })
            val multiple =
                args["multiple"]?.let {
                    val primitive = it as? kotlinx.serialization.json.JsonPrimitive
                    requireNotNull(primitive?.takeUnless { value -> value.isString }?.booleanOrNull)
                } ?: false
            return Question(id, sessionId, text, options, multiple)
        }
    }
}
