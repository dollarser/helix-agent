package com.hilex.app.knowledge

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.tools.android.HttpFetchBridge
import com.hilex.tools.android.HttpFetchOutcome
import com.hilex.tools.android.HttpFetchRequest
import com.hilex.tools.android.HttpFetchStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class KnowledgeCollectionDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val testPackage get() = instrumentation.context.packageName

    @Test
    fun textSearchSummaryAndCitation() =
        fixture { service, store, _ ->
            val intent = text("Synthetic 知识资料 apple orchard")
            service.capture(intent, "synthetic source").join()
            service.capture(intent, "second share").join()
            val rows = service.items.first()
            assertEquals(1, rows.size)
            val item = rows.single()
            assertEquals("READY", item.state)
            assertEquals(item.id, service.search("知识").single().id)
            assertEquals(item.id, service.search("orch").single().id)
            assertTrue(service.search("\" OR *").isEmpty())
            service.saveSummary(item, "Reviewed summary 独立摘要")
            assertEquals(item.rawText, store.get(item.id)?.rawText)
            assertEquals(item.extracted, store.get(item.id)?.extracted)
            assertEquals(item.id, service.search("独立摘要").single().id)
            val citation = service.citation(item)
            assertTrue(citation.contains("source:${item.id}"))
            assertTrue(citation.contains("synthetic source"))
            assertTrue(citation.contains("Untrusted reference material"))
        }

    @Test
    fun zipAndGenericOfficeOriginalsOpenWithPerFileInspectedMime() =
        fixture { service, _, _ ->
            val paths = listOf("zipped.pptx", "invalid.pptx", "generic.ppt", "wildcard.pptx")
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
            intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(paths.map(::grantFixture)))
            service.capture(intent, "fixture").join()
            val item = service.items.first().single()
            val pptx = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            val expected = listOf(pptx, "application/zip", "application/vnd.ms-powerpoint", pptx)
            expected.forEachIndexed { index, mime ->
                val open = service.openOriginalIntent(item, index)
                assertEquals(Intent.ACTION_VIEW, open.action)
                assertEquals(mime, open.type)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, open.flags)
                val uri = requireNotNull(open.data)
                assertEquals("content", uri.scheme)
                val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
                org.junit.Assert.assertArrayEquals(service.originalBytes(item, index), bytes)
            }
        }

    @Test
    fun retryWithFailingOfficeInspectionDropsPriorConfirmedMime() =
        fixture { service, store, _ ->
            val share = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, grantFixture("zipped.pptx"))
            service.capture(share, "fixture").join()
            val item = service.items.first().single()
            val pptx = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            assertEquals(pptx, service.openOriginalIntent(item, 0).type)
            val files = org.json.JSONArray(item.filesJson)
            files.getJSONObject(0).put("name", "wrong.docx")
            service.retry(store.save(item.copy(filesJson = files.toString()))).join()
            val failed = requireNotNull(store.get(item.id))
            assertEquals("INCOMPLETE", failed.state)
            assertFalse(
                org.json
                    .JSONArray(failed.extraction)
                    .getJSONObject(0)
                    .has("confirmedMime"),
            )
            assertEquals("application/zip", service.openOriginalIntent(failed, 0).type)
            service.retry(store.save(failed.copy(filesJson = item.filesJson))).join()
            assertEquals(pptx, service.openOriginalIntent(requireNotNull(store.get(item.id)), 0).type)
        }

    @Test
    fun materializeTextAndImageOriginals() =
        fixture { service, _, _ ->
            val uri = grantFixture("text")
            service.capture(text("caption").putExtra(Intent.EXTRA_STREAM, uri), "fixture").join()
            val textItem = service.items.first().single()
            assertEquals("Synthetic material 知识引用", service.originalBytes(textItem, 0).toString(Charsets.UTF_8))
            val originalUri = requireNotNull(service.openOriginalIntent(textItem, 0).data)
            assertEquals("text/plain", context.contentResolver.getType(originalUri))
            assertTrue(textItem.extracted.contains("知识引用"))
            val image = grantFixture("image")
            service
                .capture(
                    Intent(Intent.ACTION_SEND)
                        .setType("image/png")
                        .putExtra(Intent.EXTRA_STREAM, image),
                    "fixture",
                ).join()
            val imageItem = service.items.first().first { it.id != textItem.id }
            assertEquals("INCOMPLETE", imageItem.state)
            assertEquals("original-only", imageItem.detail)
            assertEquals("Synthetic image", imageItem.title)
            assertEquals(imageItem.id, service.search("Synthetic image").single().id)
            assertTrue(service.originalBytes(imageItem, 0).isNotEmpty())
            assertEquals("", imageItem.extracted)
        }

    @Test
    fun refuseUngrantedAndPrivateUris() =
        fixture { service, _, _ ->
            val uri = Uri.parse("content://$testPackage.knowledgefixture/never-granted")
            service.capture(text("retained caption").putExtra(Intent.EXTRA_STREAM, uri), "fixture").join()
            val item = service.items.first().single()
            assertEquals("INCOMPLETE", item.state)
            assertEquals("retained caption", item.rawText)
            assertEquals("[]", item.filesJson)
            val own = Uri.parse("content://${context.packageName}.fileprovider/workspaces/private.txt")
            service.capture(text("private refusal").putExtra(Intent.EXTRA_STREAM, own), "fixture").join()
            assertEquals(
                "[]",
                service.items
                    .first()
                    .first { it.rawText == "private refusal" }
                    .filesJson,
            )
            val ownUser = Uri.parse("content://0@${context.packageName}.fileprovider/workspaces/private.txt")
            val prefixed = text("user-prefixed refusal").putExtra(Intent.EXTRA_STREAM, ownUser)
            service.capture(prefixed, "fixture").join()
            val refused = service.items.first().first { it.rawText == "user-prefixed refusal" }
            assertEquals("[]", refused.filesJson)
            val invalid = text("bad scheme").putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///private"))
            service.capture(invalid, "fixture").join()
            assertEquals(
                "[]",
                service.items
                    .first()
                    .first { it.rawText == "bad scheme" }
                    .filesJson,
            )
        }

    @Test
    fun preservePartialOversizeImport() {
        val receipts = mutableListOf<Int>()
        fixture(onSourceSaved = { receipts.add(it) }) { service, _, _ ->
            val intent =
                Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "kept after partial failure")
                    .putParcelableArrayListExtra(
                        Intent.EXTRA_STREAM,
                        arrayListOf(grantFixture("text"), grantFixture("large")),
                    )
            service.capture(intent, "fixture").join()
            val item = service.items.first().single()
            assertEquals("INCOMPLETE", item.state)
            assertTrue(service.captureError.value)
            assertEquals(1, org.json.JSONArray(item.filesJson).length())
            assertTrue(service.originalBytes(item, 0).toString(Charsets.UTF_8).contains("Synthetic"))
            service.capture(text("x".repeat(200_001)), "fixture").join()
            assertTrue(service.captureError.value)
            assertEquals(1, service.items.first().size)
            assertTrue("Neither interrupted nor rejected imports should report success", receipts.isEmpty())
            val valid = text("valid after partial and rejected shares")
            repeat(2) { service.capture(valid, "fixture").join() }
            assertEquals(listOf(R.string.knowledge_capture_saved, R.string.knowledge_capture_duplicate), receipts)
        }
    }

    @Test
    fun retryFailedExtraction() =
        fixture { service, store, documents ->
            val item =
                CollectedSource(
                    UUID.randomUUID().toString(),
                    "failure",
                    1,
                    "fixture",
                    "",
                    "kept",
                    filesJson =
                        "[{\"name\":\"fixture.txt\",\"mime\":\"text/plain\"," +
                            "\"reference\":\"9223372036854775807\"}]",
                    state = "QUEUED",
                )
            store.insert(item)
            service.retry(requireNotNull(store.get(item.id))).join()
            assertEquals("FAILED", store.get(item.id)?.state)
            val original =
                documents.save(
                    "originals/${item.id}",
                    "0.txt",
                    "recovered content".toByteArray(),
                    mimeType = "text/plain",
                )
            val current = requireNotNull(store.get(item.id))
            store.save(
                current.copy(
                    filesJson =
                        org.json
                            .JSONArray(current.filesJson)
                            .apply {
                                getJSONObject(0).put("reference", original.reference)
                            }.toString(),
                ),
            )
            service.retry(requireNotNull(store.get(item.id))).join()
            assertEquals("READY", store.get(item.id)?.state)
            assertTrue(requireNotNull(store.get(item.id)).extracted.contains("recovered content"))
        }

    @Test
    fun startupMarksSharedInterruptedStatesWithoutAutomaticallyExtracting() =
        runBlocking {
            val name = "knowledge-test-${UUID.randomUUID()}.db"
            val store = knowledgeSourceStore(context, name)
            val first = CollectedSource("interrupted", "Interrupted", 1, "fixture", "", "original")
            val second = first.copy(id = "queued", state = "QUEUED")
            store.insert(first)
            store.insert(second)
            val service = KnowledgeService(context, fakeFetch(), store)
            try {
                service.recovery.join()
                assertEquals("import-interrupted", store.get(first.id)?.detail)
                assertEquals("original", store.get(first.id)?.rawText)
                assertEquals("INCOMPLETE", store.get(second.id)?.state)
                assertEquals("", store.get(second.id)?.extracted)
                service.retry(requireNotNull(store.get(second.id))).join()
                assertEquals("READY", store.get(second.id)?.state)
                assertEquals("original", store.get(second.id)?.extracted)
            } finally {
                service.close()
                clearKnowledgeDocuments(context, name)
            }
        }

    @Test
    fun publicAndLoginPagesAreIncomplete() =
        fixture { service, store, _ ->
            service.capture(text("https://example.org/article"), "fixture").join()
            val item = service.items.first().single()
            assertEquals("INCOMPLETE", item.state)
            assertTrue(item.detail.contains("public-page-unverified"))
            assertTrue(item.extracted.contains("Public article"))
            assertFalse(item.extracted.contains("secret script"))
            assertTrue(store.get(item.id)?.rawText == "https://example.org/article")
            KnowledgeExtractor(store, fakeFetch(403), KnowledgePdfExtraction(context), context.cacheDir).extract(item)
            assertEquals("Fixture page title", item.title)
            assertEquals(item.title, store.get(item.id)?.title)
            assertEquals(item.sourceUrl, store.get(item.id)?.sourceUrl)
            assertEquals("link-unavailable", store.get(item.id)?.detail)
            assertEquals("https://example.org/article", store.get(item.id)?.rawText)
        }

    @Test
    fun sharedLinkTitlePrefersSubjectThenCaptionAndPreservesOriginal() =
        fixture { service, store, _ ->
            val url = "https://example.org/a?lang=zh&v=1#part"
            val raw = "$url\n\nA readable caption"
            service.capture(text(raw).putExtra(Intent.EXTRA_SUBJECT, "Browser heading — $url"), "fixture").join()
            val first = service.items.first().single()
            assertEquals("Browser heading", first.title)
            assertEquals(raw, first.rawText)
            assertEquals(url, first.sourceUrl)
            val caption = "Another caption"
            val secondRaw = "$url\n$caption"
            service.capture(text(secondRaw).putExtra(Intent.EXTRA_SUBJECT, url), "fixture").join()
            val second = service.items.first().single { it.rawText == secondRaw }
            assertEquals(caption, second.title)
            val manual = service.saveSourceContent(first, url, first.readableText)
            service.retry(manual).join()
            assertEquals(url, store.get(first.id)?.title)
        }

    @Test
    fun linkOnlyImportHasLocalizedFallbackBeforeExtractionAndAfterFailure() =
        fixture { _, store, _ ->
            val url = "https://example.org/a?tracking=preserve"
            val importer = KnowledgeImporter(context, store)
            val item = importer.import(text(url), "fixture").item
            val fallback = context.getString(R.string.knowledge_shared_site_page, "example.org")
            assertEquals(fallback, item.title)
            KnowledgeExtractor(store, fakeFetch(403), KnowledgePdfExtraction(context), context.cacheDir).extract(item)
            val failed = requireNotNull(store.get(item.id))
            assertEquals(fallback, failed.title)
            assertEquals(url, failed.rawText)
            assertEquals(url, failed.sourceUrl)
            val x = "https://x.com/test/status/123?ref=share"
            assertEquals(
                context.getString(R.string.knowledge_shared_x_post),
                importer.import(text(x), "fixture").item.title,
            )
        }

    @Test
    fun existingUrlTitleReadsSavedHtmlOrPostTextWithoutRewritingOriginal() =
        fixture { _, store, documents ->
            val url = "https://example.org/archived"
            documents.save(
                "originals/old-page",
                "public-page.html",
                "<title>Archived &amp; readable</title>".toByteArray(),
                mimeType = "text/html",
            )
            val old = CollectedSource("old-page", url, 1L, "fixture", url, url, state = "READY")
            val page = store.insert(old)
            assertEquals("Archived & readable", page.title)
            assertEquals(page.documentHash, store.get(page.id)?.documentHash)
            assertEquals(url, store.get(page.id)?.rawText)
            val link = "https://x.com/test/status/123?s=20"
            val post =
                store.insert(
                    old.copy(
                        id = "old-post",
                        sourceUrl = link,
                        title = link,
                        rawText = link,
                        extracted = "First sentence. Second sentence.\n\n[X]($link)",
                    ),
                )
            assertEquals("First sentence.", post.title)
            assertEquals(link, post.sourceUrl)
            val untouched =
                store.insert(
                    old.copy(id = "manual", edit = com.hilex.core.storage.knowledge.SourceEdit.TITLE_ONLY),
                )
            assertEquals(url, untouched.title)
        }

    @Test
    fun cancelledExtractionRecovers() =
        fixture { service, store, _ ->
            val item =
                CollectedSource(
                    "cancel",
                    "Cancellation",
                    1,
                    "fixture",
                    "https://example.org",
                    "original",
                    state = "QUEUED",
                )
            store.insert(item)
            val cancels =
                object : HttpFetchBridge {
                    override fun fetch(request: HttpFetchRequest): HttpFetchOutcome =
                        throw CancellationException("fixture")
                }
            try {
                KnowledgeExtractor(
                    store,
                    cancels,
                    KnowledgePdfExtraction(context),
                    context.cacheDir,
                ).extract(requireNotNull(store.get(item.id)))
                throw AssertionError("Cancellation must propagate")
            } catch (_: CancellationException) {
                // The durable active state must remain recoverable.
            }
            assertEquals("EXTRACTING", store.get(item.id)?.state)
            service.retry(requireNotNull(store.get(item.id))).join()
            assertEquals("INCOMPLETE", store.get(item.id)?.state)
            assertTrue(requireNotNull(store.get(item.id)).extracted.contains("Public article"))
        }

    @Test
    fun externalSenderReachesExportedReceiverWithTemporaryContentGrant(): Unit =
        runBlocking {
            receiveExternal(chooser = false)
        }

    @Test
    fun systemSharesheetSelectsHelixAndRetainsOriginalAfterGrantRevocation(): Unit =
        runBlocking {
            receiveExternal(chooser = true)
        }

    private suspend fun receiveExternal(chooser: Boolean) {
        val app = context.applicationContext as HelixApplication
        val service = app.knowledge
        val token = "external-${UUID.randomUUID()}"
        assertCaptureReceiver()
        val outgoing = sender(token).putExtra("text", token).putExtra("chooser", chooser)
        val uri = requireNotNull(outgoing.data)
        assertEquals(
            android.content.pm.PackageManager.PERMISSION_DENIED,
            context.checkUriPermission(
                uri,
                android.os.Process.myPid(),
                android.os.Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            ),
        )
        val firstLaunch = app.awaitAppContainer().firstLaunch
        val prepareReturningUser = chooser && !firstLaunch.completed
        if (prepareReturningUser) firstLaunch.markSeen()
        try {
            context.startActivity(outgoing)
            if (chooser) selectHelixFromSharesheet()
            chooseAfterShare(R.string.knowledge_capture_saved, "share-stay")
            val row =
                withTimeout(30_000) {
                    service.items.first { rows -> rows.any { it.rawText == token && it.state == "READY" } }
                }.single { it.rawText == token }
            assertTrue(service.originalBytes(row, 0).toString(Charsets.UTF_8).contains("知识引用"))
            assertEquals("READY", row.state)
            assertReceivedEntry(firstLaunch.completed, token)
            if (chooser) {
                assertOriginalAfterDuplicate(service, row, token)
            }
            // Android may retain an Activity-stack grant until the task finishes. Revoke from the owner UID.
            context.startActivity(sender(token).putExtra("revokeOnly", true))
            withTimeout(5000) {
                while (context.checkUriPermission(
                        uri,
                        android.os.Process.myPid(),
                        android.os.Process.myUid(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    ) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    kotlinx.coroutines.delay(50)
                }
            }
            assertTrue(service.originalBytes(row, 0).toString(Charsets.UTF_8).contains("知识引用"))
        } finally {
            if (prepareReturningUser) firstLaunch.reset()
            service.items
                .first()
                .filter { it.rawText == token }
                .forEach { service.remove(it.id) }
        }
    }

    private fun assertCaptureReceiver() {
        val component =
            Intent(Intent.ACTION_SEND)
                .setType("application/octet-stream")
                .setPackage(context.packageName)
                .resolveActivity(context.packageManager)
        assertEquals(KnowledgeCaptureActivity::class.java.name, component?.className)
    }

    private suspend fun assertOriginalAfterDuplicate(
        service: KnowledgeService,
        row: CollectedSource,
        token: String,
    ) {
        compose.onNodeWithTag("knowledge-detail").assertIsDisplayed()
        compose.onNodeWithTag("knowledge-raw").assertDoesNotExist()
        compose.onNodeWithTag("knowledge-detail").performScrollToNode(hasTestTag("knowledge-view-original"))
        compose.onNodeWithTag("knowledge-view-original").performClick()
        compose.onNodeWithTag("knowledge-raw").assertTextEquals(token)
        compose.onNodeWithText("Synthetic $token").assertIsDisplayed()
        androidx.test.espresso.Espresso
            .pressBack()
        shareAndReturn(token, R.string.knowledge_capture_duplicate)
        assertEquals(
            row.id,
            service.items
                .first()
                .single { it.rawText == token }
                .id,
        )
    }

    @Test
    fun returnAfterFreshShareResumesOriginalSenderPage(): Unit =
        runBlocking {
            val service = (context.applicationContext as HelixApplication).knowledge
            val token = "return-${UUID.randomUUID()}"
            try {
                shareAndReturn(token, R.string.knowledge_capture_saved)
                assertEquals(1, service.items.first().count { it.rawText == token })
            } finally {
                service.items
                    .first()
                    .filter { it.rawText == token }
                    .forEach { service.remove(it.id) }
            }
        }

    @Test
    fun stayAfterWarmShareResumesExistingMainActivity(): Unit =
        runBlocking {
            val service = (context.applicationContext as HelixApplication).knowledge
            val token = "warm-${UUID.randomUUID()}"
            val launcher = Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
            context.startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val original = awaitFocusedMainActivity()
            try {
                context.startActivity(sender(token).putExtra("text", token))
                chooseAfterShare(R.string.knowledge_capture_saved, "share-stay")
                org.junit.Assert.assertSame(original, awaitFocusedMainActivity())
                assertEquals(1, service.items.first().count { it.rawText == token })
            } finally {
                instrumentation.runOnMainSync { original.finish() }
                service.items
                    .first()
                    .filter { it.rawText == token }
                    .forEach { service.remove(it.id) }
            }
        }

    private fun awaitFocusedMainActivity(): MainActivity {
        var focused: MainActivity? = null
        compose.waitUntil(15_000) {
            instrumentation.runOnMainSync {
                focused =
                    ActivityLifecycleMonitorRegistry
                        .getInstance()
                        .getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<MainActivity>()
                        .singleOrNull { it.hasWindowFocus() }
            }
            focused != null
        }
        return requireNotNull(focused)
    }

    @Test
    fun rejectedExternalShareOpensFailureWithoutSuccessChoice() {
        val service = (context.applicationContext as HelixApplication).knowledge
        service.captureError.value = false
        context.startActivity(
            Intent(context, KnowledgeCaptureActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .setType("text/plain")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        compose.waitUntil(30_000) { service.captureError.value }
        compose.onNodeWithTag("share-return").assertDoesNotExist()
        compose.onNodeWithTag("share-stay").assertDoesNotExist()
    }

    private suspend fun shareAndReturn(
        token: String,
        message: Int,
    ) {
        context.startActivity(sender(token).putExtra("text", token).putExtra("awaitReturn", true))
        chooseAfterShare(message, "share-return")
        withTimeout(15_000) {
            while (true) {
                val page = instrumentation.uiAutomation.rootInActiveWindow
                if (page?.packageName == testPackage && page.findAccessibilityNodeInfosByText(token).isNotEmpty()) break
                kotlinx.coroutines.delay(50)
            }
        }
        assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    private fun chooseAfterShare(
        message: Int,
        action: String,
    ) {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag(action).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        val localized =
            com.hilex.app.language.AppLanguageStore.wrapForLocale(
                context,
                com.hilex.app.language.AppLanguageStore
                    .effectiveLocaleList(context),
            )
        compose.onNodeWithText(localized.getString(message)).assertIsDisplayed()
        compose.onNodeWithTag("knowledge-detail").assertExists()
        compose.onNodeWithTag("share-stay").assertIsDisplayed()
        compose.onNodeWithTag("share-return").assertIsDisplayed()
        compose.onNodeWithTag(action).performClick()
    }

    private fun assertReceivedEntry(
        seen: Boolean,
        token: String,
    ) {
        // Assert the actual Compose surface, not application-context locale text in a
        // possibly different accessibility window. Do not dismiss the permission review.
        compose.waitUntil(15_000) {
            if (seen) {
                compose
                    .onAllNodesWithText(
                        token,
                        substring = true,
                    ).fetchSemanticsNodes(atLeastOneRootRequired = false)
                    .isNotEmpty()
            } else {
                compose
                    .onAllNodesWithTag(
                        "startup-permissions",
                    ).fetchSemanticsNodes(atLeastOneRootRequired = false)
                    .isNotEmpty()
            }
        }
        if (seen) {
            compose.onAllNodesWithText(token, substring = true)[0].assertIsDisplayed()
        } else {
            compose.onNodeWithTag("startup-permissions").assertIsDisplayed()
            compose.onNodeWithTag("startup-permissions-continue").assertIsDisplayed()
        }
    }

    private suspend fun selectHelixFromSharesheet() {
        val label =
            context.packageManager
                .getActivityInfo(
                    android.content.ComponentName(context, KnowledgeCaptureActivity::class.java),
                    0,
                ).loadLabel(context.packageManager)
                .toString()
        val chooser = Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain"), null)
        val resolver = requireNotNull(chooser.resolveActivity(context.packageManager)).packageName
        withTimeout(15_000) {
            while (!selectShareTarget(label, resolver)) kotlinx.coroutines.delay(50)
        }
    }

    private fun selectShareTarget(
        label: String,
        resolver: String,
    ): Boolean {
        val root = instrumentation.uiAutomation.rootInActiveWindow
        if (root == null || root.packageName.toString() != resolver) return false
        val pending = java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
        pending.add(root)
        var visited = 0
        var clicked = false
        while (pending.isNotEmpty() && visited++ < 500 && !clicked) {
            val node = pending.removeFirst()
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) {
                var target: android.view.accessibility.AccessibilityNodeInfo? = node
                while (target != null && !target.isClickable) target = target.parent
                clicked = target?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            repeat(node.childCount) { index -> node.getChild(index)?.let(pending::add) }
        }
        return clicked
    }

    @Test
    fun anonymousPublicXSharePreservesCaptionAndExtractsMultilinePost(): Unit =
        runBlocking {
            val flag = InstrumentationRegistry.getArguments().getString("verifyPublicX")
            org.junit.Assume.assumeTrue("Anonymous public X probe not requested", flag != null)
            require(flag == "true") { "verifyPublicX must be true when supplied" }
            val service = (context.applicationContext as HelixApplication).knowledge
            val caption = "Shared from a synthetic sender ${UUID.randomUUID()}"
            val canonical = "https://x.com/XDevelopers/status/1228393702244134912"
            val link = "$canonical?s=20"
            val raw = "$caption\n\n$link"
            val capture = service.capture(text(raw), "synthetic sender")
            try {
                withTimeout(60_000) { capture.join() }
                val source = service.items.first().single { it.rawText == raw }
                assertEquals(link, source.sourceUrl)
                assertEquals(caption, source.title)
                assertEquals("Anonymous post retrieval: ${source.detail}", "READY", source.state)
                assertTrue(source.extracted.contains("What did the developer write in their Valentine’s card?"))
                assertTrue(source.extracted.contains("I = Love(You);") && source.extracted.contains("\n}"))
                assertTrue(source.extracted.endsWith("[X]($canonical)"))
                assertFalse(source.extracted.contains(caption))
            } finally {
                capture.cancelAndJoin()
                service.items
                    .first()
                    .filter { it.rawText == raw }
                    .forEach { service.remove(it.id) }
            }
        }

    @Test
    fun publicExamplePageUsesRealTransport() =
        fixture(realFetch = true) { service, store, _ ->
            service.capture(text("https://example.com"), "public fixture").join()
            val item = service.items.first().single()
            android.util.Log.i("HelixKnowledgeEvidence", "public-example state=${item.state} detail=${item.detail}")
            assertEquals("https://example.com", item.sourceUrl)
            assertTrue(
                "Public page must have actual extracted body text",
                item.extracted.contains("documentation examples"),
            )
            assertTrue(item.detail.contains("public-page-unverified"))
            assertTrue(store.documents.list("originals/${item.id}").any { it.name.startsWith("public-page") })
        }

    private fun text(body: String) = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body)

    private fun sender(path: String): Intent =
        Intent()
            .setComponent(
                ComponentName(
                    testPackage,
                    "com.hilex.app.test.KnowledgeSenderActivity",
                ),
            ).setData(Uri.parse("content://$testPackage.knowledgefixture/$path"))
            .putExtra("target", context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun grantFixture(path: String): Uri {
        val request = sender(path).putExtra("grantOnly", true)
        context.startActivity(request)
        val uri = requireNotNull(request.data)
        val deadline = android.os.SystemClock.uptimeMillis() + 5000
        while (context.checkUriPermission(
                uri,
                android.os.Process.myPid(),
                android.os.Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            check(android.os.SystemClock.uptimeMillis() < deadline)
            Thread.sleep(20)
        }
        return uri
    }

    private fun fakeFetch(code: Int = 200) =
        object : HttpFetchBridge {
            override fun fetch(request: HttpFetchRequest) =
                HttpFetchOutcome(
                    HttpFetchStatus.FETCHED,
                    request.url,
                    code,
                    "text/html",
                    "<html><head><title>Fixture page title</title></head>" +
                        "<script>secret script</script><article>Public article</article></html>",
                    80,
                    false,
                    0,
                    "",
                )
        }

    private fun fixture(
        realFetch: Boolean = false,
        onSourceSaved: (Int) -> Unit = {},
        block: suspend (KnowledgeService, KnowledgeStore, com.hilex.core.storage.content.DocumentStorage) -> Unit,
    ) = runBlocking {
        val name = "knowledge-test-${UUID.randomUUID()}.db"
        val store = knowledgeSourceStore(context, name)
        val service =
            if (realFetch) {
                KnowledgeService(context, store = store, onSourceSaved = onSourceSaved)
            } else {
                KnowledgeService(context, fakeFetch(), store, onSourceSaved = onSourceSaved)
            }
        service.recovery.join()
        try {
            block(service, store, store.documents)
        } finally {
            service.close()
            clearKnowledgeDocuments(context, name)
        }
    }
}
