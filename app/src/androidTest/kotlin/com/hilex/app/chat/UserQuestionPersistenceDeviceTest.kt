package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.input.InputConfiguration
import com.hilex.core.model.input.SessionInputDelivery
import com.hilex.core.model.input.SessionInputSpec
import com.hilex.core.storage.HelixStorage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class UserQuestionPersistenceDeviceTest {
    @Test fun observesCompletedCallAnswerWithdrawalAndDismissalWithoutATimeline() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val name = "question-observer-${UUID.randomUUID()}"
            val directory = File(context.cacheDir, name)
            val storage = HelixStorage.open(context, "$name.db", directory)
            val service = UserQuestionService(storage)
            val states = Channel<List<UserQuestionService.Question>>(Channel.UNLIMITED)
            val observer = launch { service.observePending("s").collect { states.send(it) } }

            suspend fun next() = withTimeout(5_000) { states.receive() }
            try {
                storage.sessions.create("s", "Questions", null, null, 1)
                storage.sessions.create("other", "Other", null, null, 1)
                val args = Json.parseToJsonElement("""{"question":"Format?"}""").jsonObject
                service.offer("elsewhere", "other", null, args)
                storage.turns.start("t", "s", 1)
                val call = storage.toolCalls.append("c", "t", "wire", "ask_user", "1", "{}", "RUNNING")
                service.offer("question:s:t:c", "s", "t", args)
                assertTrue(next().isEmpty())
                assertTrue(service.pending("s").isEmpty())
                storage.toolCalls.updateState(call, ToolCallState.COMPLETED)
                val question = next().single()
                assertEquals("question:s:t:c", question.id)
                val input =
                    SessionInputSpec(
                        question.answerRequestId,
                        "s",
                        SessionInputDelivery.QUEUE,
                        null,
                        0,
                        "PDF",
                        emptyList(),
                        InputConfiguration("provider", "model", "ACT", "fixture"),
                        2,
                    )
                storage.sessionInputs.accept(input)
                assertTrue(next().isEmpty())
                assertTrue(storage.sessionInputs.withdrawPending(input.inputId, 0, 3))
                val retry = next().single()
                assertEquals(
                    "${input.inputId}:retry:${storage.sessionInputs.get(input.inputId)?.sequence}",
                    retry.answerRequestId,
                )
                service.dismiss(retry)
                assertTrue(next().isEmpty())
            } finally {
                observer.cancel()
                observer.join()
                storage.close()
                context.deleteDatabase("$name.db")
                directory.deleteRecursively()
            }
        }

    @Test fun questionAndDismissalSurviveStorageReopen() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val name = "question-${UUID.randomUUID()}"
            val directory = File(context.cacheDir, name)
            var storage = HelixStorage.open(context, "$name.db", directory)
            try {
                storage.sessions.create("session", "Questions", null, null, 1)
                val service = UserQuestionService(storage)
                val args = Json.parseToJsonElement("""{"question":"Format?","options":["PDF","Markdown"]}""").jsonObject
                service.offer("q", "session", null, args)
                service.offer("q", "session", null, args)
                assertEquals(1, service.pending("session").size)
                storage.close()
                storage = HelixStorage.open(context, "$name.db", directory)
                val restored = UserQuestionService(storage)
                assertEquals(listOf("PDF", "Markdown"), restored.pending("session").single().options)
                restored.dismiss(restored.pending("session").single())
                storage.close()
                storage = HelixStorage.open(context, "$name.db", directory)
                assertTrue(UserQuestionService(storage).pending("session").isEmpty())
            } finally {
                storage.close()
                context.deleteDatabase("$name.db")
                directory.deleteRecursively()
            }
        }
}
