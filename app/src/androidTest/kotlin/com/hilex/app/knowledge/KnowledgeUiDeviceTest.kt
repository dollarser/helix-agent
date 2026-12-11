package com.hilex.app.knowledge

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.R
import com.hilex.app.ui.stableChatLayoutScreenshot
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.core.storage.knowledge.PostMedia
import com.hilex.core.storage.knowledge.PostMediaKind
import com.hilex.core.storage.knowledge.SourceEdit
import com.hilex.core.storage.knowledge.deleteSourceOriginals
import com.hilex.tools.android.PublicXPost
import com.hilex.ui.shared.HelixUiDesign
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import com.hilex.ui.shared.R as SharedR

/** Replaces chat-prefill share tests with the collection-first product contract. No model is called. */
class KnowledgeUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val restoration by lazy { StateRestorationTester(compose) }

    @Test fun offlinePostImageIsShownWithTextAndRemovedOnlyWithItsSource() =
        fixture { service, store, _ ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val image = android.graphics.Bitmap.createBitmap(2400, 640, android.graphics.Bitmap.Config.ARGB_8888)
            val random = java.util.Random(1234)
            val row = IntArray(image.width)
            for (y in 0 until image.height) {
                for (x in row.indices) row[x] = random.nextInt() or android.graphics.Color.BLACK
                image.setPixels(row, 0, row.size, 0, y, row.size, 1)
            }
            val bytes =
                java.io
                    .ByteArrayOutputStream()
                    .also {
                        check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }.toByteArray()
            image.recycle()
            assertTrue(bytes.size > 4 * 1024 * 1024)
            val source =
                runBlocking {
                    val current = service.items.first().single()
                    val hash = saveKnowledgePostImage(store, current.id, bytes)
                    assertEquals(hash, saveKnowledgePostImage(store, current.id, bytes))
                    val invalid = "not an image".toByteArray()
                    assertTrue(runCatching { saveKnowledgePostImage(store, current.id, invalid) }.isFailure)
                    store.save(current.copy(postMedia = listOf(PostMedia(PostMediaKind.IMAGE, hash, 0))))
                }
            openSource(source.id)
            scroll("knowledge-source-body")
            compose.onNodeWithTag("knowledge-source-body").assertIsDisplayed()
            scroll("knowledge-post-image-0")
            val description = context.getString(R.string.knowledge_post_image, 1)
            compose.waitUntil(5000) { compose.onNodeWithContentDescription(description).isDisplayed() }
            restoration.emulateSavedInstanceStateRestore()
            compose.waitUntil(5000) { compose.onNodeWithTag("knowledge-detail").isDisplayed() }
            scroll("knowledge-post-image-0")
            compose.waitUntil(5000) { compose.onNodeWithContentDescription(description).isDisplayed() }
            assertTrue(service.postImageBytes(source, 0).contentEquals(bytes))
            runBlocking { service.remove(source.id, source) }
            assertTrue(store.documents.references("originals/${source.id}").isEmpty())
        }

    @Test fun largeOfflinePostVideoRendersClosesCompletesAndReportsMissingFile() =
        fixture { service, store, _ ->
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val context = instrumentation.targetContext
            val file = File.createTempFile("post-playback-", ".mp4", context.cacheDir)
            val source =
                try {
                    instrumentation.context.assets.open("documents/post-playback.mp4").use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    }
                    // Valid ISO BMFF padding; exercise a real decoder above the photo ceiling without a large fixture.
                    java.io.RandomAccessFile(file, "rw").use {
                        val padding = 16 * 1024 * 1024
                        it.seek(it.length())
                        it.writeInt(padding)
                        it.writeBytes("free")
                        it.setLength(it.length() + padding - 8)
                    }
                    runBlocking {
                        val item = service.items.first().single()
                        val hash = saveKnowledgePostVideo(store, item.id, file)
                        store.save(item.copy(postMedia = listOf(PostMedia(PostMediaKind.VIDEO, hash, 0))))
                    }
                } finally {
                    file.delete()
                }
            openSource(source.id)
            scroll("knowledge-post-video-0")
            val play = compose.onNodeWithTag("knowledge-post-video-0")
            val rendering =
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    context.getString(R.string.knowledge_post_video_started),
                )
            repeat(2) { attempt ->
                play.performClick()
                compose.waitUntil(15_000) { compose.onAllNodes(rendering).fetchSemanticsNodes().isNotEmpty() }
                if (attempt == 0) compose.onNodeWithTag("knowledge-post-video-close").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasTestTag("knowledge-post-video-close")).fetchSemanticsNodes().isEmpty()
                }
            }
            store.documents.deleteSourceOriginals(source.id)
            play.performClick()
            val missing = context.getString(R.string.knowledge_post_video_missing)
            compose.waitUntil(5000) { compose.onAllNodes(hasText(missing)).fetchSemanticsNodes().isNotEmpty() }
        }

    @Test fun videoLimitAndSaveFailureExplainPartialSourceAndKeepEditedText() =
        fixture { service, store, _ ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val item = runBlocking { service.items.first().single() }
            val body = "Hand-edited post text"
            openSource(item.id)
            for ((reason, message) in listOf(
                PublicXPost.MediaIssue.VIDEO_TOO_LARGE to R.string.knowledge_post_video_too_large,
                PublicXPost.MediaIssue.VIDEO_UNAVAILABLE to R.string.knowledge_post_video_unavailable,
            )) {
                runBlocking {
                    val current = requireNotNull(store.get(item.id))
                    store.save(
                        current.copy(
                            state = "INCOMPLETE",
                            detail = reason.knowledgeDetail(),
                            extracted = body,
                            edit = SourceEdit.BODY,
                        ),
                    )
                }
                compose.waitUntil(5000) {
                    compose.onAllNodes(hasText(context.getString(message))).fetchSemanticsNodes().isNotEmpty()
                }
                scroll("knowledge-source-body")
                compose.onNodeWithText(body).assertIsDisplayed()
                assertEquals(body, runBlocking { store.get(item.id)?.extracted })
            }
        }

    @Test fun categoriesOwnTheirCreationActionAndSearchDoesNotChangeType() =
        fixture(extraSources = 5) { service, _, _ ->
            val title =
                InstrumentationRegistry.getInstrumentation().targetContext.getString(
                    com.hilex.app.ShellDestination.Knowledge.titleRes,
                )
            compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("shell-top-bar"))).assertIsDisplayed()
            compose.onNodeWithTag("knowledge-import").assertIsDisplayed()
            compose.onNodeWithTag("knowledge-new-note").assertDoesNotExist()
            capture("sources")
            compose.onNodeWithTag("knowledge-tab-knowledge").performClick()
            compose.onNodeWithTag("knowledge-new-knowledge").assertIsDisplayed()
            compose.onNodeWithTag("knowledge-new-note").assertDoesNotExist()
            capture("knowledge-empty")
            compose.onNodeWithTag("knowledge-new-knowledge").performClick()
            compose.onNodeWithTag("knowledge-note-body").performTextReplacement("A synthetic reusable method.")
            compose.onNodeWithTag("knowledge-note-save").performClick()
            compose.waitUntil(5000) {
                compose.onAllNodes(hasTestTag("knowledge-note-preview")).fetchSemanticsNodes().isNotEmpty()
            }
            val savedKnowledge =
                runBlocking {
                    service.noteService.notes
                        .first()
                        .single()
                }
            assertEquals("KNOWLEDGE", savedKnowledge.kind)
            assertEquals(
                InstrumentationRegistry.getInstrumentation().targetContext.getString(
                    R.string.knowledge_untitled_knowledge,
                ),
                savedKnowledge.title,
            )
            capture("knowledge-reading")
            compose.onNodeWithTag("knowledge-note-back").performClick()
            capture("knowledge")
            compose.onNodeWithTag("knowledge-tab-notes").performClick()
            compose.onNodeWithTag("knowledge-new-note").assertIsDisplayed()
            compose.onNodeWithTag("knowledge-new-knowledge").assertDoesNotExist()
            compose.onNodeWithTag("knowledge-import").assertDoesNotExist()
            capture("notes-empty")
            compose.onNodeWithTag("knowledge-library-more").performClick()
            compose.onNodeWithTag("knowledge-library-settings").assertIsDisplayed()
        }

    @Test fun emptyCategoriesKeepTheirActionAndNeverCreateContentOnTabOrCancel() =
        fixture(empty = true) { service, _, _ ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            for ((tab, action, message) in listOf(
                Triple("sources", "knowledge-import", R.string.knowledge_empty_sources),
                Triple("knowledge", "knowledge-new-knowledge", R.string.knowledge_empty_knowledge),
                Triple("notes", "knowledge-new-note", R.string.knowledge_empty_notes),
            )) {
                compose.onNodeWithTag("knowledge-tab-$tab").performClick()
                compose.onNodeWithTag(action).assertIsDisplayed()
                compose.onNodeWithText(context.getString(message)).assertIsDisplayed()
                capture("empty-$tab")
            }
            compose.onNodeWithTag("knowledge-new-note").performClick()
            compose.onNodeWithTag("knowledge-note-back").performClick()
            assertTrue(
                runBlocking {
                    service.noteService.notes
                        .first()
                        .isEmpty()
                },
            )
            assertTrue(runBlocking { service.items.first().isEmpty() })
            compose.onNodeWithTag("knowledge-tab-sources").performClick()
            compose.onNodeWithTag("knowledge-search").performTextReplacement("missing")
            compose.waitUntil(5000) {
                compose.onAllNodes(hasTestTag("knowledge-clear-search")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("knowledge-new-note").assertDoesNotExist()
            capture("empty-search")
            compose.onNodeWithTag("knowledge-clear-search").assertIsDisplayed().performClick()
            compose.waitUntil(5000) {
                compose.onNodeWithText(context.getString(R.string.knowledge_empty_sources)).isDisplayed()
            }
            compose.onNodeWithText(context.getString(R.string.knowledge_empty_sources)).assertIsDisplayed()
        }

    @Test fun saveNoteIsExplicitAndDoesNotBecomeReviewedKnowledge() =
        fixture { service, _, _ ->
            compose.onNodeWithTag("knowledge-tab-notes").performClick()
            compose.onNodeWithTag("knowledge-new-note").performClick()
            compose.onNodeWithTag("knowledge-note-title").performTextReplacement("Synthetic note")
            scroll("knowledge-note-body", "knowledge-note-editor")
            compose.onNodeWithTag("knowledge-note-body").performTextReplacement("# Original observation")
            assertTrue(
                runBlocking {
                    service.noteService.notes
                        .first()
                        .isEmpty()
                },
            )
            capture("editing")
            compose.onNodeWithTag("knowledge-note-save").performClick()
            compose.waitUntil(5000) {
                runBlocking {
                    service.noteService.notes
                        .first()
                        .size == 1
                }
            }
            val note =
                runBlocking {
                    service.noteService.notes
                        .first()
                        .single()
                }
            assertEquals("NOTE", note.kind)
            assertEquals("DRAFT", note.state)
            compose.waitUntil(5000) {
                compose.onAllNodes(hasTestTag("knowledge-note-preview")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("knowledge-note-preview").assertIsDisplayed()
            compose.onNodeWithTag("knowledge-note-save").assertDoesNotExist()
            capture("reading")
            compose.onNodeWithTag("knowledge-note-back").performClick()
            capture("notes")
        }

    @Test fun unsavedEditorRestoresAndDiscardDoesNotCreateANote() =
        fixture { service, _, _ ->
            compose.onNodeWithTag("knowledge-tab-notes").performClick()
            compose.onNodeWithTag("knowledge-new-note").performClick()
            scroll("knowledge-note-body", "knowledge-note-editor")
            compose.onNodeWithTag("knowledge-note-body").performTextReplacement("Unsaved synthetic content")
            restoration.emulateSavedInstanceStateRestore()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("knowledge-note-body")).fetchSemanticsNodes().isNotEmpty() }
            scroll("knowledge-note-body", "knowledge-note-editor")
            compose.onNodeWithTag("knowledge-note-body").assertTextContains("Unsaved synthetic content")
            compose.onNodeWithTag("knowledge-note-back").performClick()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            compose.onNodeWithText(context.getString(SharedR.string.common_discard_edit)).performClick()
            assertTrue(
                runBlocking {
                    service.noteService.notes
                        .first()
                        .isEmpty()
                },
            )
            compose.onNodeWithTag("knowledge-search").assertIsDisplayed()
        }

    @Test fun readingIsBodyFirstAndEditingDoesNotSaveUntilConfirmed() =
        fixture { service, _, _ ->
            val id =
                runBlocking {
                    service.noteService.createEmptyTestNote("Synthetic Markdown").also {
                        service.noteService.save(
                            requireNotNull(service.noteService.get(it)),
                            "Synthetic Markdown",
                            "# Heading\n\n**Saved fact**",
                            true,
                        )
                    }
                }
            compose.onNodeWithTag("knowledge-tab-notes").performClick()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("knowledge-note-$id")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("knowledge-note-$id").performClick()
            compose.onNodeWithTag("knowledge-note-preview").assertIsDisplayed()
            compose.onNodeWithTag("knowledge-note-save").assertDoesNotExist()
            compose.onNodeWithTag("knowledge-note-model").assertDoesNotExist()
            capture("reading")
            compose.onNodeWithTag("knowledge-note-toggle-mode").performClick()
            scroll("knowledge-note-body", "knowledge-note-editor")
            compose.onNodeWithTag("knowledge-note-body").performTextReplacement("# Unsaved edit")
            assertEquals("# Heading\n\n**Saved fact**", runBlocking { service.noteService.get(id)?.body })
            capture("editing")
            compose.onNodeWithTag("knowledge-note-save").performClick()
            compose.waitUntil(5000) { runBlocking { service.noteService.get(id)?.body == "# Unsaved edit" } }
            assertEquals("DRAFT", runBlocking { service.noteService.get(id)?.state })
            compose.onNodeWithTag("knowledge-note-management").performClick()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            compose.onNodeWithText(context.getString(R.string.knowledge_export_note)).assertIsDisplayed()
        }

    @Test fun knowledgeReaderTracksPersistedTextAndEditsTheDisplayedRevision() =
        fixture { service, _, _ ->
            compose.onNodeWithTag("knowledge-tab-knowledge").performClick()
            compose.onNodeWithTag("knowledge-new-knowledge").performClick()
            compose.onNodeWithTag("knowledge-note-title").performTextReplacement("Knowledge title")
            compose.onNodeWithTag("knowledge-note-save").performClick()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("knowledge-note-preview")).fetchSemanticsNodes().isNotEmpty() }
            val updated =
                runBlocking {
                    val entry =
                        service.noteService.notes
                            .first()
                            .single()
                    service.noteService.save(entry, "External title", "Latest persisted content", true)
                    requireNotNull(service.noteService.get(entry.id))
                }
            compose.waitUntil(5000) { compose.onAllNodes(hasText(updated.body)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("knowledge-note-toggle-mode").performClick()
            compose.onNodeWithTag("knowledge-note-title").assertTextContains(updated.title)
            compose
                .onNodeWithTag(
                    "knowledge-note-body",
                ).assertTextContains(updated.body)
                .performTextReplacement("Edited content")
            assertEquals(updated, runBlocking { service.noteService.get(updated.id) })
            compose.onNodeWithTag("knowledge-note-save").performClick()
            compose.waitUntil(5000) { runBlocking { service.noteService.get(updated.id)?.body == "Edited content" } }
            val edited = runBlocking { requireNotNull(service.noteService.get(updated.id)) }
            assertEquals("KNOWLEDGE", edited.kind)
            assertEquals("DRAFT", edited.state)
        }

    @Test fun bodyOnlyLongNoteKeepsCursorAcrossRecreationAndSavesExplicitly() =
        fixture { service, _, _ ->
            compose.onNodeWithTag("knowledge-tab-notes").performClick()
            compose.onNodeWithTag("knowledge-new-note").performClick()
            capture("writing-empty")
            val content = (1..80).joinToString("\n\n") { "Paragraph $it · 合成笔记内容，验证长文连续编辑。" }
            compose.onNodeWithTag("knowledge-note-body").performTextReplacement(content)
            compose.onNodeWithTag("knowledge-note-body").performTextReplacement("x".repeat(MAX_KNOWLEDGE_TEXT + 1))
            compose.onNodeWithTag("knowledge-note-body").assertTextContains(content)
            compose.onNodeWithTag("knowledge-editor-limit").assertIsDisplayed()
            compose.onNodeWithTag("knowledge-note-body").performTextReplacement(content)
            compose.onNodeWithTag("knowledge-note-body").performTextInputSelection(TextRange(40))
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithTag("knowledge-note-body").assertTextContains(content)
            compose.onNodeWithTag("knowledge-note-body").assert(
                SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(40)),
            )
            assertTrue(
                runBlocking {
                    service.noteService.notes
                        .first()
                        .isEmpty()
                },
            )
            capture("writing-long")
            compose.onNodeWithTag("knowledge-note-save").performClick()
            compose.waitUntil(5000) {
                runBlocking {
                    service.noteService.notes
                        .first()
                        .size == 1
                }
            }
            val saved =
                runBlocking {
                    service.noteService.notes
                        .first()
                        .single()
                }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            assertEquals(context.getString(R.string.knowledge_untitled_note), saved.title)
            assertEquals(content, saved.body)
            assertEquals("NOTE", saved.kind)
            capture("writing-saved")
        }

    @Test fun conflictingSaveKeepsTheWritingPageAndUnsavedText() =
        fixture { service, _, _ ->
            val id =
                runBlocking {
                    service.noteService.createEmptyTestNote("Conflict fixture").also {
                        service.noteService.save(
                            requireNotNull(service.noteService.get(it)),
                            "Conflict fixture",
                            "Initial",
                            false,
                        )
                    }
                }
            compose.onNodeWithTag("knowledge-tab-notes").performClick()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("knowledge-note-$id")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("knowledge-note-$id").performClick()
            compose.onNodeWithTag("knowledge-note-toggle-mode").performClick()
            compose.onNodeWithTag("knowledge-note-body").performTextReplacement("Unsaved local writing")
            runBlocking {
                service.noteService.save(
                    requireNotNull(service.noteService.get(id)),
                    "Conflict fixture",
                    "External change",
                    false,
                )
            }
            compose.onNodeWithTag("knowledge-note-save").performClick()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            compose.waitUntil(5000) {
                compose
                    .onAllNodes(
                        hasText(context.getString(R.string.knowledge_note_save_failed)),
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.onNodeWithTag("knowledge-note-body").assertTextContains("Unsaved local writing")
            compose.onNodeWithTag("knowledge-note-save").assertIsDisplayed()
            assertEquals("External change", runBlocking { service.noteService.get(id)?.body })
        }

    @Test fun sourceReaderShowsBodyAndReferencesWithoutManagementForms() =
        fixture { service, store, draft ->
            val link = "https://x.com/synthetic/status/123456?s=20"
            val raw = "Original caption\n\n$link"
            val source =
                runBlocking {
                    val current = service.items.first().single()
                    val body = "Verified synthetic post body"
                    val verified = current.copy(rawText = raw, sourceUrl = link, extracted = body)
                    store.save(verified)
                }
            openSource(source.id)
            scroll("knowledge-source-body")
            compose.onNodeWithTag("knowledge-source-body").assertIsDisplayed()
            compose.onNodeWithText(source.extracted).assertIsDisplayed()
            compose.onNodeWithTag("knowledge-summary").assertDoesNotExist()
            compose.onNodeWithTag("knowledge-raw").assertDoesNotExist()
            val actions =
                listOf(
                    "knowledge-reference",
                    "knowledge-distill",
                    "knowledge-retry",
                    "knowledge-edit-source-note",
                )
            actions.forEach {
                compose.onNodeWithTag(it).assertDoesNotExist()
            }
            capture("source-reading")
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            compose.onNodeWithTag("knowledge-view-original").assertDoesNotExist()
            openSourceMenu()
            compose.onNodeWithTag("knowledge-view-original").performClick()
            compose.onNodeWithTag("knowledge-raw").assertIsDisplayed().assertTextEquals(raw)
            androidx.test.espresso.Espresso
                .pressBack()
            compose.onNodeWithTag("knowledge-raw").assertDoesNotExist()
            openSourceMenu()
            listOf(
                "knowledge-reference" to R.string.knowledge_ask_content,
                "knowledge-distill" to R.string.knowledge_make_knowledge,
                "knowledge-retry" to R.string.knowledge_retry,
                "knowledge-edit-source-note" to R.string.knowledge_edit_source_note,
            ).forEach { (tag, label) ->
                compose.onNodeWithTag(tag).assertIsDisplayed().assertTextContains(context.getString(label))
            }
            compose.onNodeWithTag("knowledge-reference").performClick()
            compose.waitUntil(5000) { draft.get() != null }
            val selected =
                com.hilex.core.model.input.KnowledgeReferenceCodec
                    .decode(
                        requireNotNull(draft.get()),
                    ).single()
            assertEquals(source.id, selected.resourceId)
            assertEquals(knowledgeHash(source.extracted.ifBlank { source.rawText }), selected.sourceHash)
            assertTrue(runBlocking { store.notes.first().isEmpty() })
        }

    @Test fun openRequestResolvesUnlistedSourceAndDistinguishesMissingFromReadFailure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val documents = KnowledgeFixtureDocuments()
        val history = KnowledgeFixtureDocuments()
        val writer = KnowledgeStore(documents, history)
        val source = CollectedSource("unlisted", "Unlisted title", 1L, "test", "", "Body", state = "READY")
        val noteId =
            runBlocking {
                val original = writer.insert(source)
                val id = createStoredTestNote(writer, listOf(source.id), "Linked note")
                writer.remove(original)
                id
            }
        val service = KnowledgeService(context, store = KnowledgeStore(documents, history))
        try {
            runBlocking { service.recovery.join() }
            restoration.setContent { KnowledgeScreen(service, onReference = { false }) }
            compose.waitUntil(5000) { service.sourceRefresh.value > 0 }
            val note = compose.onNodeWithTag("knowledge-note-$noteId")
            compose.waitUntil(5000) { note.isDisplayed() }
            note.performClick()
            val sources = compose.onNodeWithTag("knowledge-note-sources")
            compose.waitUntil(5000) { sources.isDisplayed() }
            sources.performClick()
            var saved = runBlocking { writer.insert(source) }
            assertTrue(service.items.value.isEmpty())
            compose.onNodeWithText(context.getString(R.string.knowledge_distill_open_source)).performClick()
            compose.waitUntil(5000) { compose.onNodeWithTag("knowledge-detail").isDisplayed() }
            compose.waitUntil(5000) { compose.onNodeWithText(source.title).isDisplayed() }

            runBlocking { service.refresh() }
            compose.onNodeWithTag("knowledge-back").performClick()
            saved = runBlocking { writer.save(saved.copy(title = "Revised title")) }
            assertEquals(
                source.title,
                service.items.value
                    .single()
                    .title,
            )
            service.openRequests.value = source.id
            compose.waitUntil(5000) { compose.onNodeWithText(saved.title).isDisplayed() }

            verifyDuplicateSourceReadRecovery(documents, service, saved.title)

            runBlocking {
                writer.remove(saved)
                service.refresh()
            }
            val missing = context.getString(R.string.knowledge_source_missing)
            compose.waitUntil(5000) { compose.onNodeWithText(missing).isDisplayed() }
            compose.onNodeWithTag("knowledge-back").performClick()
            compose.onNodeWithTag("knowledge-search").assertIsDisplayed()
        } finally {
            service.close()
        }
    }

    private fun verifyDuplicateSourceReadRecovery(
        documents: KnowledgeFixtureDocuments,
        service: KnowledgeService,
        expectedTitle: String,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = documents.list("sources").single()
        val duplicate = documents.save("sources", "second.md", file.bytes)
        runBlocking { service.refresh() }
        val failed = context.getString(R.string.knowledge_source_read_failed)
        compose.waitUntil(5000) { compose.onNodeWithText(failed).isDisplayed() }
        documents.delete(duplicate)
        compose.onNodeWithTag("knowledge-source-read-retry").performClick()
        compose.waitUntil(5000) { compose.onNodeWithText(expectedTitle).isDisplayed() }
    }

    @Test fun sourceEditorInitializesOnFirstSuccessfulRead() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = KnowledgeStore(KnowledgeFixtureDocuments(), KnowledgeFixtureDocuments())
        val service = KnowledgeService(context, store = store)
        try {
            runBlocking { service.recovery.join() }
            val source = runBlocking { store.insert(CollectedSource("late", "Loaded title", 1L, "test", "", "Body")) }
            val read = androidx.compose.runtime.mutableStateOf<CollectedSource?>(null)
            restoration.setContent { KnowledgeSourceEditor(source.id, read.value, service) {} }
            val save = compose.onNodeWithTag("knowledge-note-save")
            save.assertIsNotEnabled()
            compose.onNodeWithTag("knowledge-note-body").assertDoesNotExist()
            compose.runOnIdle { read.value = source }
            waitForSourceSaveEnabled()
            compose.onNodeWithTag("knowledge-note-title").assertTextContains(source.title)
            val body = compose.onNodeWithTag("knowledge-note-body")
            body.assertTextContains(source.readableText).performTextReplacement("Edit")
            save.performClick()
            compose.waitUntil(5000) { service.items.value.any { it.id == source.id && it.readableText == "Edit" } }
        } finally {
            service.close()
        }
    }

    @Test fun sourceReadRetryRestoresSavingWithoutReplacingEditorDraft() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val documents = KnowledgeFixtureDocuments()
        val store = KnowledgeStore(documents, KnowledgeFixtureDocuments())
        val source = CollectedSource("retry-edit", "Initial title", 1L, "test", "", "Initial body", state = "READY")
        runBlocking { store.insert(source) }
        val service = KnowledgeService(context, store = store)
        try {
            runBlocking { service.recovery.join() }
            restoration.setContent { KnowledgeScreen(service, onReference = { false }) }
            service.openRequests.value = source.id
            val edit = compose.onNodeWithTag("knowledge-edit-source")
            compose.waitUntil(5000) { edit.isDisplayed() }
            edit.performClick()
            val title = compose.onNodeWithTag("knowledge-note-title")
            val body = compose.onNodeWithTag("knowledge-note-body")
            compose.waitUntil(5000) { title.isDisplayed() }
            title.assertTextContains(source.title).performTextReplacement("Local title")
            body.assertTextContains(source.readableText).performTextReplacement("Local body")
            val duplicate = documents.save("sources", "duplicate.md", documents.list("sources").single().bytes)
            runBlocking { service.refresh() }
            val failed = compose.onNodeWithText(context.getString(R.string.knowledge_source_read_failed))
            compose.waitUntil(5000) { failed.isDisplayed() }
            restoration.emulateSavedInstanceStateRestore()
            compose.waitUntil(5000) { failed.isDisplayed() }
            val save = compose.onNodeWithTag("knowledge-note-save")
            save.assertIsNotEnabled()
            title.assertTextContains("Local title")
            body.assertTextContains("Local body")
            compose.onNodeWithText(context.getString(R.string.knowledge_source_missing)).assertDoesNotExist()
            compose.onNodeWithTag("knowledge-back").performClick()
            compose.onNodeWithText(context.getString(R.string.knowledge_save_draft_back)).assertIsNotEnabled()
            compose.onNodeWithText(context.getString(R.string.knowledge_keep_editing)).performClick()
            documents.delete(duplicate)
            compose.onNodeWithTag("knowledge-source-read-retry").performClick()
            waitForSourceSaveEnabled()
            save.assertIsEnabled().performClick()
            compose.waitUntil(5000) { edit.isDisplayed() }
            val saved = runBlocking { requireNotNull(store.get(source.id)) }
            assertEquals("Local title", saved.title)
            assertEquals("Local body", saved.readableText)
        } finally {
            service.close()
        }
    }

    private fun waitForSourceSaveEnabled() {
        compose.waitUntil(5000) {
            compose.onAllNodes(hasTestTag("knowledge-note-save") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun unavailablePostShowsOriginalShareOnlyAfterExplicitAction() =
        fixture { service, store, _ ->
            val link = "https://x.com/synthetic/status/123456"
            val raw = "A shared link\n$link"
            val source =
                runBlocking {
                    val current = service.items.first().single()
                    store.save(
                        current.copy(
                            rawText = raw,
                            sourceUrl = link,
                            extracted = "",
                            state = "INCOMPLETE",
                            detail = "x-post-unavailable",
                        ),
                    )
                }
            openSource(source.id)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            compose.onNodeWithText(context.getString(R.string.knowledge_post_unavailable)).assertIsDisplayed()
            compose.onNodeWithTag("knowledge-source-body").assertDoesNotExist()
            compose.onNodeWithTag("knowledge-raw").assertDoesNotExist()
            compose.onNodeWithTag("knowledge-retry").assertDoesNotExist()
            compose.onNodeWithTag("knowledge-view-original").assertDoesNotExist()
            openSourceMenu()
            compose
                .onNodeWithTag("knowledge-view-original")
                .assertTextContains(context.getString(R.string.knowledge_view_original))
                .performClick()
            compose.onNodeWithTag("knowledge-raw").assertIsDisplayed().assertTextEquals(raw)
            assertEquals(source, runBlocking { store.get(source.id) })
        }

    @Test fun sourceDistillationCancelAndDirectSavePreserveFullTextAndOriginal() =
        fixture { service, store, draft ->
            val source =
                runBlocking {
                    val body = "Long evidence paragraph. ".repeat(1050) + "Final line"
                    store.save(
                        service.items
                            .first()
                            .single()
                            .copy(extracted = body),
                    )
                }
            openSource(source.id)
            openSourceMenu()
            compose.onNodeWithTag("knowledge-distill").performClick()
            compose.onNodeWithTag("knowledge-distill-agent").assertIsDisplayed()
            compose.onNodeWithTag("knowledge-candidate-body").assertDoesNotExist()
            compose.onNodeWithTag("knowledge-distill-options-close").performClick()
            assertEquals(null, draft.get())
            assertTrue(runBlocking { store.notes.first().isEmpty() })
            openSourceMenu()
            compose.onNodeWithTag("knowledge-distill").performClick()
            compose.onNodeWithTag("knowledge-distill-direct").assertIsDisplayed().performClick()
            compose.waitUntil(5000) { runBlocking { store.notes.first().size == 1 } }
            val note = runBlocking { store.notes.first().single() }
            assertEquals("KNOWLEDGE", note.kind)
            assertEquals("DRAFT", note.state)
            assertEquals(source.readableText, note.body)
            assertEquals(null, draft.get())
            assertEquals(source, runBlocking { store.get(source.id) })
            assertEquals(listOf(source.id), runBlocking { store.noteSources(note.id).map { it.sourceId } })
            scroll("knowledge-note-sources", "knowledge-note-editor")
            compose.onNodeWithTag("knowledge-note-sources").performClick()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            compose.onNodeWithText(context.getString(R.string.knowledge_distill_open_source)).performClick()
            compose.onNodeWithTag("knowledge-back").assertIsDisplayed()
        }

    @Test fun failedAgentSubmissionFromDetailLeavesSourcesAndKnowledgeIntact() =
        fixture(extraSources = 1) { service, store, draft ->
            val source = runBlocking { service.items.first().first() }
            openSource(source.id)
            openSourceMenu()
            compose.onNodeWithTag("knowledge-distill").performClick()
            compose.onNodeWithTag("knowledge-distill-agent").performClick()
            compose.waitUntil(5000) { draft.get() != null }
            val references =
                com.hilex.core.model.input.KnowledgeReferenceCodec
                    .decode(requireNotNull(draft.get()))
            assertEquals(source.id, references.single().resourceId)
            compose.onNodeWithTag("knowledge-distill-options-close").performClick()
            assertTrue(runBlocking { store.notes.first().isEmpty() })
            assertEquals(source, runBlocking { store.get(source.id) })
        }

    @Test fun noteCandidatePreservesOriginalAndRequiresExplicitSave() =
        fixture { service, store, _ ->
            val id =
                runBlocking {
                    service.noteService.createEmptyTestNote("Synthetic observations").also {
                        service.noteService.save(
                            requireNotNull(service.noteService.get(it)),
                            "Synthetic observations",
                            "# Observation",
                            false,
                        )
                    }
                }
            compose.onNodeWithTag("knowledge-tab-notes").performClick()
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("knowledge-note-$id")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("knowledge-note-$id").performClick()
            compose.onNodeWithTag("knowledge-create-knowledge").performClick()
            compose.onNodeWithTag("knowledge-candidate-close").performClick()
            assertEquals(1, runBlocking { store.notes.first().size })
            compose.onNodeWithTag("knowledge-create-knowledge").performClick()
            compose.onNodeWithTag("knowledge-candidate-save").assertIsDisplayed().performClick()
            compose.waitUntil(5000) { runBlocking { store.notes.first().size == 2 } }
            assertEquals("# Observation", runBlocking { store.note(id)?.body })
            assertEquals(
                "DRAFT",
                runBlocking {
                    store.notes
                        .first()
                        .single { it.kind == "KNOWLEDGE" }
                        .state
                },
            )
        }

    @Test fun searchAndCategoryRestoreAndEmptyStateCanClearQuery() =
        fixture { service, _, _ ->
            compose.onNodeWithTag("knowledge-tab-notes").performClick()
            compose.onNodeWithTag("knowledge-search").performTextReplacement("no-synthetic-match")
            compose.waitUntil(
                5000,
            ) { compose.onAllNodes(hasTestTag("knowledge-library-empty")).fetchSemanticsNodes().isNotEmpty() }
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithTag("knowledge-search").assertTextContains("no-synthetic-match")
            compose.onNodeWithTag("knowledge-notes-list").assertIsDisplayed()
            assertEquals(1, runBlocking { service.items.first().size })
            compose.onNodeWithTag("knowledge-clear-search").assertIsDisplayed().performClick()
            compose.onNodeWithTag("knowledge-clear-search").assertDoesNotExist()
        }

    @Test fun sourceNoteConflictPreservesDraftAndReopeningLoadsCurrentNote() =
        fixture { service, store, _ ->
            val source =
                runBlocking {
                    store.save(
                        service.items
                            .first()
                            .single()
                            .copy(summary = "Existing summary"),
                    )
                }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            openSource(source.id)
            openSourceMenu()
            compose.onNodeWithTag("knowledge-edit-source-note").performClick()
            val field = compose.onNodeWithTag("knowledge-summary")
            val save = compose.onNodeWithTag("knowledge-save-summary")
            field.assertTextContains("Existing summary").performTextReplacement("Local draft")
            runBlocking { store.save(source.copy(summary = "External edit")) }
            save.performClick()
            val error = context.getString(R.string.knowledge_note_save_failed)
            compose.waitUntil(5000) {
                compose.onAllNodes(hasText(error)).fetchSemanticsNodes().isNotEmpty()
            }
            field.assertTextContains("Local draft")
            assertEquals("External edit", runBlocking { store.get(source.id)?.summary })
            compose.onNodeWithTag("knowledge-source-note-editor-close").performClick()
            openSourceMenu()
            compose.onNodeWithTag("knowledge-edit-source-note").performClick()
            field.assertTextContains("External edit").performTextReplacement("Reviewed note")
            save.performClick()
            compose.waitUntil(5000) {
                compose.onAllNodes(hasTestTag("knowledge-summary")).fetchSemanticsNodes().isEmpty()
            }
            assertEquals("Reviewed note", runBlocking { store.get(source.id)?.summary })
        }

    @Test fun editedSourcePersistsAcrossExtractionAndSuppliesSearchAndReferences() =
        fixture { service, store, _ ->
            val originalText = "Original file bytes"
            val source = runBlocking { sourceWithTextOriginal(service, store, originalText) }
            val previous =
                runBlocking {
                    val imported = service.references.select("SOURCE", source.id)
                    val renamed = service.saveSourceContent(source, "File to review", source.readableText)
                    assertNull(service.references.preview(imported))
                    service.retry(renamed).join()
                    val refreshed = requireNotNull(store.get(source.id))
                    assertTrue(refreshed.readableText.contains(originalText))
                    assertEquals(renamed.title, refreshed.title)
                    service.references.select("SOURCE", source.id)
                }
            openSource(source.id)
            scroll("knowledge-source-body")
            compose.waitUntil(5000) {
                compose.onAllNodes(hasText(originalText, substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("knowledge-edit-source").performClick()
            val title = "Revised title"
            val text = "Distinctive revised paragraph"
            submitSourceEdit(originalText, title, text)
            scroll("knowledge-source-body")
            compose.onNodeWithText(text).assertIsDisplayed()
            runBlocking {
                val edited = requireNotNull(store.get(source.id))
                assertEquals(title, edited.title)
                assertEquals("Source note", edited.summary)
                assertNull(service.references.preview(previous))
                service.retry(edited).join()
                val current = requireNotNull(store.get(source.id))
                assertEquals("READY", current.state)
                assertEquals(text, current.readableText)
                assertEquals(source.rawText, current.rawText)
                assertEquals(originalText, service.originalBytes(current, 0).decodeToString())
                assertEquals(source.id, service.search("Distinctive").single().id)
                val reference = service.references.select("SOURCE", source.id)
                assertEquals(title, reference.title)
                assertEquals(text, service.references.preview(reference))
                val document = requireNotNull(service.agentAccess.read("source", source.id))
                assertEquals(kotlinx.serialization.json.JsonPrimitive(text), document["text"])
                assertEquals(kotlinx.serialization.json.JsonPrimitive(reference.sourceHash), document["sourceRevision"])
                val renamed = service.saveSourceContent(current, "Second title", text)
                assertNull(service.references.preview(reference))
                val cleared = service.saveSourceContent(renamed, renamed.title, "")
                service.retry(cleared).join()
                assertEquals("", store.get(source.id)?.readableText)
                assertTrue(service.search("Distinctive").isEmpty())
            }
        }

    private suspend fun sourceWithTextOriginal(
        service: KnowledgeService,
        store: KnowledgeStore,
        text: String,
    ) = service.items.first().single().let { item ->
        val file = store.documents.save("originals/${item.id}", "0.txt", text.toByteArray())
        val metadata =
            JSONObject()
                .put(
                    "reference",
                    file.reference,
                ).put("mime", "text/plain")
                .put("name", "input.txt")
        store.save(item.copy(filesJson = JSONArray().put(metadata).toString(), summary = "Source note"))
    }

    @Test fun discardingSourceEditReturnsToPersistedBody() =
        fixture { service, store, _ ->
            val source = runBlocking { service.items.first().single() }
            openSource(source.id)
            compose.onNodeWithTag("knowledge-edit-source").performClick()
            compose.onNodeWithTag("knowledge-note-body").performTextReplacement("Discard this change")
            compose.onNodeWithTag("knowledge-back").performClick()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            compose.onNodeWithText(context.getString(SharedR.string.common_discard_edit)).performClick()
            compose.onNodeWithTag("knowledge-edit-source").assertIsDisplayed()
            assertEquals(source, runBlocking { store.get(source.id) })
        }

    private fun submitSourceEdit(
        originalText: String,
        title: String,
        text: String,
    ) {
        val titleField = compose.onNodeWithTag("knowledge-note-title")
        val bodyField = compose.onNodeWithTag("knowledge-note-body")
        titleField.assertTextContains("File to review").performTextReplacement(title)
        bodyField.assertTextContains(originalText, substring = true).performTextReplacement(text)
        titleField.assertTextContains(title)
        bodyField.assertTextContains(text)
        compose.onNodeWithTag("knowledge-note-save").performClick()
        val error =
            InstrumentationRegistry.getInstrumentation().targetContext.getString(
                R.string.knowledge_note_save_failed,
            )
        compose.waitUntil(5000) {
            compose.onAllNodes(hasTestTag("knowledge-detail")).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodes(hasText(error)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(error).assertDoesNotExist()
    }

    @Test fun conflictingSourceEditKeepsBothDraftFields() =
        fixture { service, store, _ ->
            val source = runBlocking { service.items.first().single() }
            openSource(source.id)
            compose.onNodeWithTag("knowledge-edit-source").performClick()
            val title = compose.onNodeWithTag("knowledge-note-title")
            val body = compose.onNodeWithTag("knowledge-note-body")
            title.assertTextContains(source.title).performTextReplacement("Draft title")
            body.assertTextContains(source.readableText).performTextReplacement("Draft prose")
            val external = runBlocking { service.saveSourceContent(source, "External title", source.readableText) }
            waitForSourceSaveEnabled()
            compose.onNodeWithTag("knowledge-note-save").performClick()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val error = context.getString(R.string.knowledge_note_save_failed)
            compose.waitUntil(5000) { compose.onAllNodes(hasText(error)).fetchSemanticsNodes().isNotEmpty() }
            title.assertTextContains("Draft title")
            body.assertTextContains("Draft prose")
            assertEquals(external, runBlocking { store.get(source.id) })
            runBlocking { store.remove(external) }
            val missing = context.getString(R.string.knowledge_source_missing)
            compose.waitUntil(5000) { compose.onNodeWithText(missing).isDisplayed() }
            compose.onNodeWithTag("knowledge-source-read-retry").assertDoesNotExist()
            compose.onNodeWithTag("knowledge-note-save").assertIsNotEnabled()
            title.assertTextContains("Draft title")
            body.assertTextContains("Draft prose")
            assertNull(runBlocking { store.get(source.id) })
        }

    @Test fun unreadableSourceShowsReadingHintWithOriginalInMenu() =
        fixture { service, store, _ ->
            val source =
                runBlocking {
                    val current = service.items.first().single()
                    store.save(current.copy(extracted = "", state = "INCOMPLETE", detail = "original-only"))
                }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            openSource(source.id)
            val hint = context.getString(R.string.knowledge_visual_reading_hint)
            compose.onNodeWithTag("knowledge-detail").performScrollToNode(hasText(hint))
            compose.onNodeWithText(hint).assertIsDisplayed()
            compose.onNodeWithTag("knowledge-view-original").assertDoesNotExist()
            openSourceMenu()
            compose.onNodeWithTag("knowledge-view-original").performClick()
            compose.onNodeWithTag("knowledge-raw").assertTextEquals(source.rawText)
        }

    @Test fun sourceDeleteIsSecondaryAndCancelPreservesOriginal() =
        fixture(extraSources = 1) { service, store, _ ->
            val sources = runBlocking { service.items.first() }
            assertEquals(2, sources.size)
            compose.onNodeWithTag("knowledge-library-more").performClick()
            compose.onNodeWithTag("knowledge-select-mode").performClick()
            sources.forEach {
                scroll("knowledge-select-${it.id}", "knowledge-list")
                compose.onNodeWithTag("knowledge-select-${it.id}").performClick()
            }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val selection = context.getString(R.string.knowledge_clear_selection, 2)
            compose.onNodeWithTag("knowledge-clear-selection").assertTextContains(selection)
            compose.onNodeWithText(context.getString(R.string.knowledge_delete_sources)).performClick()
            capture("source-delete-confirmation")
            compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
            sources.forEach { assertEquals(it, runBlocking { store.get(it.id) }) }
        }

    @Test fun importCancellationDoesNotCreateContent() =
        fixture { service, _, _ ->
            compose.onNodeWithTag("knowledge-import").performClick()
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            compose.waitUntil(5000) {
                automation.rootInActiveWindow
                    ?.packageName
                    ?.toString()
                    ?.endsWith("documentsui") == true
            }
            val backAction = android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
            assertTrue(automation.performGlobalAction(backAction))
            compose.waitUntil(5000) {
                compose.onAllNodes(hasTestTag("knowledge-search")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("knowledge-search").assertIsDisplayed()
            assertEquals(1, runBlocking { service.items.first().size })
            assertTrue(
                runBlocking {
                    service.noteService.notes
                        .first()
                        .isEmpty()
                },
            )
        }

    private fun openSource(id: String) {
        compose.onNodeWithTag("knowledge-item-$id").performClick()
        compose.waitUntil(5000) { compose.onNodeWithTag("knowledge-detail").isDisplayed() }
    }

    private fun openSourceMenu() {
        compose.onNodeWithTag("knowledge-note-management").performClick()
    }

    private fun capture(name: String) {
        val profile = InstrumentationRegistry.getArguments().getString("knowledgeUiCapture") ?: return
        require(profile.matches(Regex("[a-z0-9-]{1,30}")))
        compose.waitForIdle()
        val bitmap = stableChatLayoutScreenshot()
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "knowledge-ui-captures")
        check(root.isDirectory || root.mkdirs())
        try {
            File(root, "$profile-$name.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun scroll(
        tag: String,
        parent: String = "knowledge-detail",
    ) {
        if (parent == "knowledge-note-editor" && tag == "knowledge-note-body") {
            compose.onNodeWithTag(tag).performScrollTo()
        } else {
            compose.onNodeWithTag(parent).performScrollToNode(hasTestTag(tag))
        }
    }

    private fun addSources(
        service: KnowledgeService,
        extraSources: Int,
    ) {
        repeat(extraSources) { index ->
            runBlocking {
                service
                    .capture(
                        Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, "合成资料 ${index + 1} · 用于检查较长标题和列表换行\n这是布局测试内容。"),
                        "模拟器合成资料",
                    ).join()
            }
        }
    }

    private fun fixture(
        extraSources: Int = 0,
        empty: Boolean = false,
        block: (KnowledgeService, KnowledgeStore, AtomicReference<String?>) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "knowledge-test-${UUID.randomUUID()}.db"
        val store = KnowledgeStore(context, name)
        val service = KnowledgeService(context, store = store)
        val draft = AtomicReference<String?>(null)
        val visible = androidx.compose.runtime.mutableStateOf(true)
        if (!empty) {
            runBlocking {
                service
                    .capture(
                        Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, "Synthetic 知识 collection"),
                        "synthetic source",
                    ).join()
            }
        }
        addSources(service, extraSources)
        service.openRequests.value = null
        try {
            restoration.setContent {
                if (visible.value) {
                    com.hilex.ui.shared.HelixTheme {
                        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .safeDrawingPadding()
                                    .wrapContentWidth(Alignment.CenterHorizontally)
                                    .widthIn(max = HelixUiDesign.contentWidth),
                            ) {
                                LibraryTestPage(service, draft)
                            }
                        }
                    }
                }
            }
            compose.waitUntil(5000) {
                compose
                    .onAllNodes(
                        androidx.compose.ui.test
                            .hasTestTag("knowledge-search"),
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.onNodeWithTag("knowledge-tab-sources").performClick()
            block(service, store, draft)
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            service.close()
            clearKnowledgeDocuments(context, name)
        }
    }
}

private fun captureReferences(
    draft: AtomicReference<String?>,
    references: List<com.hilex.core.model.input.KnowledgeReference>,
): Boolean {
    draft.set(
        com.hilex.core.model.input.KnowledgeReferenceCodec
            .encode(references),
    )
    return true
}

@androidx.compose.runtime.Composable
@Suppress("FunctionName")
private fun LibraryTestPage(
    service: KnowledgeService,
    draft: AtomicReference<String?>,
) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    Column {
        com.hilex.app.ui.CompactPageHeader(
            context.getString(com.hilex.app.ShellDestination.Knowledge.titleRes),
            {},
        )
        KnowledgeScreen(service, onDistillAgent = { source ->
            captureReferences(draft, listOf(source))
            false
        }) { refs -> captureReferences(draft, refs) }
    }
}
