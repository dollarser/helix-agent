package com.hilex.app.export

import com.hilex.app.audit.clearSessionRunLog
import com.hilex.app.chat.SessionFork
import com.hilex.app.infrastructure.conversation.UserMessageEditor
import com.hilex.feature.conversation.application.MessageEditResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real Room -> prepared JSONL -> granted system document; no model/provider account is configured. */
class SessionExportJourneyDeviceTest {
    @Test fun cancellationWhileOpeningTargetRemainsCancellationAndCleansTheNewFile() =
        runBlocking {
            SessionExportFixture().use { fixture ->
                fixture.service.cleanupInterrupted()
                fixture.seed()
                val target = fixture.create("slow-open")
                val export = async { fixture.service.export("selected", target) }
                withTimeout(15000) { while (fixture.opens(target) == 0) delay(25) }
                assertTrue(export.isActive)
                export.cancel()
                withTimeout(5000) { export.join() }
                assertFalse(fixture.exists(target))
                assertTrue(fixture.temporaryIsEmpty())
                assertEquals(
                    1,
                    fixture.storage.messages
                        .listBySession("selected")
                        .size,
                )
            }
        }

    @Test fun writesAndClosesActualDocumentWithCompleteTailAndStableMessageIdentity() =
        runBlocking {
            SessionExportFixture().use { fixture ->
                fixture.service.cleanupInterrupted()
                fixture.seed()
                val target = fixture.create("normal")
                fixture.service.export("selected", target)
                assertEquals(
                    "Normal completion must not send cancellation to the provider",
                    0,
                    fixture.cancellations(target),
                )
                val rows = parseExportRows(fixture.read(target))
                assertEquals("\"header\"", rows.first()["type"].toString())
                assertEquals("\"complete\"", rows.last()["type"].toString())
                assertEquals(
                    rows.size.toString(),
                    rows
                        .last()
                        .getValue("data")
                        .jsonObject["recordCount"]
                        .toString(),
                )
                assertTrue(rows.any { it["recordId"].toString() == "\"message:message-0\"" })
                assertTrue(fixture.temporaryIsEmpty())
                assertFalse(fixture.service.cleanupInterrupted().interrupted)
            }
        }

    @Test fun clearedSessionReopensForHistoryEditForkAndContentExport() =
        runBlocking {
            SessionExportFixture().use { fixture ->
                fixture.seed()
                fixture.storage.messages.append("answer", "selected", null, "ASSISTANT", "TEXT", "original reply")
                clearSessionRunLog("selected")
                fixture.reopen()

                val storage = fixture.storage
                val history = storage.messages.listBySession("selected").map { storage.messages.readContent(it) }
                assertEquals(listOf("message 0 " + "x".repeat(1024), "original reply"), history)
                val editor = UserMessageEditor(storage)
                val editResult = editor.save(editor.load("selected", "message-0"), "edited question")
                assertEquals(MessageEditResult.SAVED, editResult)
                SessionFork(storage).create("selected", "answer", "branch", "History branch", 2)
                val copied = storage.messages.listBySession("branch").filter { it.kind == "TEXT" }
                val copiedContent = copied.map { storage.messages.readContent(it) }
                assertEquals(listOf("edited question", "original reply"), copiedContent)
                assertTrue(copied.none { it.id == "message-0" || it.id == "answer" })

                val target = fixture.create("normal")
                fixture.service.export("selected", target)
                val rows = parseExportRows(fixture.read(target))
                assertEquals(
                    "header",
                    rows
                        .first()
                        .getValue("type")
                        .jsonPrimitive.content,
                )
                assertEquals(
                    "complete",
                    rows
                        .last()
                        .getValue("type")
                        .jsonPrimitive.content,
                )
                val count =
                    rows
                        .last()
                        .getValue("data")
                        .jsonObject
                        .getValue("recordCount")
                        .jsonPrimitive.content
                assertEquals(rows.size.toString(), count)
                val byId = rows.associateBy { it.getValue("recordId").jsonPrimitive.content }
                mapOf("message-0" to "edited question", "answer" to "original reply").forEach { (id, expected) ->
                    val message = byId.getValue("message:$id").getValue("data").jsonObject
                    val content = byId.getValue(message.getValue("contentId").jsonPrimitive.content)
                    assertEquals(
                        expected,
                        content
                            .getValue("data")
                            .jsonObject
                            .getValue("text")
                            .jsonPrimitive.content,
                    )
                }
            }
        }

    private fun parseExportRows(document: String) =
        document
            .lineSequence()
            .filter(String::isNotEmpty)
            .map { Json.parseToJsonElement(it).jsonObject }
            .toList()

    @Test fun revokedWriteFailureAndRealEnospcRejectSuccessAndCleanOnlyCreatedTarget() =
        runBlocking {
            SessionExportFixture().use { fixture ->
                fixture.service.cleanupInterrupted()
                fixture.seed()
                val unrelated = fixture.create("normal")
                for (kind in listOf("denied", "write-error", "no-space")) {
                    val target = fixture.create(kind)
                    var failed = false
                    try {
                        fixture.service.export("selected", target)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        failed = true
                        if (kind == "no-space") {
                            if (!failure.toString().contains(
                                    "ENOSPC",
                                )
                            ) {
                                throw AssertionError("Must exercise actual ENOSPC", failure)
                            }
                        }
                    }
                    assertTrue("$kind must fail", failed)
                    assertFalse("$kind target must be removed", fixture.exists(target))
                    assertTrue(fixture.exists(unrelated))
                    assertTrue(fixture.temporaryIsEmpty())
                    assertEquals(
                        1,
                        fixture.storage.messages
                            .listBySession("selected")
                            .size,
                    )
                }
            }
        }

    @Test fun peerErrorObservedAtCloseCannotBecomeSuccessfulExport() =
        runBlocking {
            SessionExportFixture().use { fixture ->
                fixture.service.cleanupInterrupted()
                fixture.seed()
                val target = fixture.create("close-error")
                var failed = false
                var written = 0L
                try {
                    fixture.service.export("selected", target) {
                        written = it
                        fixture.failClose(target)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                }
                assertTrue("Bytes must have reached the descriptor before its close check", written > 0)
                assertTrue(failed)
                assertFalse(fixture.exists(target))
                assertTrue(fixture.temporaryIsEmpty())
            }
        }

    @Test fun cancellationClosesBlockedPipeAndLeavesOriginalSessionIntact() =
        runBlocking {
            SessionExportFixture().use { fixture ->
                fixture.service.cleanupInterrupted()
                fixture.seed(128)
                val target = fixture.create("slow")
                val export = async { fixture.service.export("selected", target) }
                withTimeout(15000) { while (fixture.opens(target) == 0) delay(25) }
                delay(250) // The provider intentionally never reads; the export is larger than pipe capacity.
                assertTrue(export.isActive)
                export.cancel()
                withTimeout(5000) { export.join() }
                assertFalse(fixture.exists(target))
                assertTrue(fixture.temporaryIsEmpty())
                assertEquals(
                    128,
                    fixture.storage.messages
                        .listBySession("selected")
                        .size,
                )
            }
        }
}
