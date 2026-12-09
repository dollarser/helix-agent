package com.hilex.app.documents

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.util.Base64
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.core.model.AgentMode
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.policy.WorkspaceScope
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.framework.ToolDispatchRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.abs

/** Offline: the production dispatcher exports, then the Documents plugin reopens the registered bytes. */
class HtmlPdfExportJourneyDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container = app.appContainer
    private val storage = container.storage
    private val session = "html-pdf-${UUID.randomUUID()}"
    private val turn = "$session-turn"

    // A supplementary-plane letter must name the same file across the JNI publish boundary.
    private val filename = "𠮷-$session.pdf"
    private val output = File(app.filesDir, "workspaces/app/output/$filename")

    @Before fun selectDocuments() {
        val now = System.currentTimeMillis()
        storage.sessions.create(session, "HTML to PDF journey", null, null, now)
        storage.turns.start(turn, session, now)
        container.pluginService.selectFromUser(session, "bundled-plugin:documents", true)
        container.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            now,
        )
    }

    @After fun cleanUp() {
        if (storage.sessions.list().none { it.id == session }) return
        val artifacts =
            storage.artifacts.listBySession(session).filter {
                it.purpose in
                    setOf("INTERNAL_OBSERVATION", "OUTPUT")
            }
        storage.deleteSessionPermanently(session)
        for (artifact in artifacts) {
            if (storage.artifacts.referenceCount(artifact.relativePath) == 0) outputFile(artifact.relativePath).delete()
        }
        output.delete()
    }

    @Test fun exportedArtifactReopensWithChineseTextPaginatedTableAndEmbeddedPixels() {
        val exported = success(EXPORT, exportArgs(reportHtml()))
        val path = exported.string("path")
        assertEquals("scope:app:output/$filename", path)
        val row = storage.artifacts.resolve(exported.string("artifactRef"))
        assertEquals(session, row.sessionId)
        assertEquals(turn, row.turnId)
        assertEquals("OUTPUT", row.purpose)
        assertEquals(path, row.relativePath)
        assertEquals("application/pdf", row.mediaType)
        assertEquals(row.mediaType, exported.string("mediaType"))
        assertEquals(output.length(), row.size)
        assertEquals(row.size, exported.getValue("size").jsonPrimitive.long)
        assertEquals(FileContentStore.sha256Hex(output), row.sha256)
        assertEquals(row.sha256, exported.string("sha256"))

        val inspected = success("documents_inspect", buildJsonObject { put("path", path) })
        assertEquals(row.sha256, inspected.string("sourceSha256"))
        assertEquals("pdf", inspected.string("format"))
        val ref = inspected.string("documentRef")
        val pages = inspected.getValue("pageCount").jsonPrimitive.int
        assertTrue("Expected a paginated table, got $pages pages", pages in 2..ROW_COUNT)
        val supportsText =
            Build.VERSION.SDK_INT >= 35 ||
                (
                    Build.VERSION.SDK_INT >= 31 &&
                        android.os.ext.SdkExtensions
                            .getExtensionVersion(Build.VERSION_CODES.S) >= 13
                )
        assertEquals(supportsText, inspected.getValue("textExtractionSupported").jsonPrimitive.boolean)
        if (supportsText) assertTableText(ref, pages)
        // On older Android the native reader has pixels, not text extraction. The two distinct embedded
        // images bracket the table without relying on fonts, coordinates or OCR.
        assertRenderedMarker(ref, 1, Color.RED)
        assertRenderedMarker(ref, pages, Color.BLUE)
        assertEquals(row.sha256, FileContentStore.sha256Hex(output))
    }

    @Test fun savedHtmlRequiresSourceReadPermissionAndIsNeverChanged() {
        val binding = requireNotNull(storage.workspaces.binding(session))
        val directory = storage.workspaces.managedDirectory(binding.workspaceId).resolve(binding.relativePath)
        val source = directory.resolve("$session.html").toFile()
        val original = "<html><body><h1>原始报告</h1><p>SOURCE187</p>${image(Color.GREEN)}</body></html>".toByteArray()
        check(source.createNewFile())
        try {
            source.writeBytes(original)
            val relative = listOf(binding.relativePath, source.name).filter(String::isNotEmpty).joinToString("/")
            val args =
                buildJsonObject {
                    put("path", FileScopePath(binding.workspaceId, relative).toModelReference())
                }
            val deniedRules =
                SessionPermissionConfig.copyPreset(SessionPermissionMode.FULL_ACCESS) +
                    (OperationEffect.FILE_READ_WORKSPACE to OperationRule.DENY)
            container.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.custom(deniedRules),
                System.currentTimeMillis(),
            )
            val denied = dispatch(EXPORT, args)
            check(denied is ToolDispatchOutcome.Denied) { "Source read denial did not stop export: $denied" }
            assertEquals(DispatchOutcomeCode.OPERATION_DENIED, denied.code)
            assertFalse(output.exists())
            assertTrue(storage.artifacts.listBySession(session).isEmpty())
            assertArrayEquals(original, source.readBytes())

            container.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            val exported = success(EXPORT, args)
            val inspected = success("documents_inspect", buildJsonObject { put("path", exported.string("path")) })
            assertEquals(exported.string("sha256"), inspected.string("sourceSha256"))
            assertRenderedMarker(inspected.string("documentRef"), 1, Color.GREEN)
            assertArrayEquals(original, source.readBytes())
        } finally {
            source.delete()
        }
    }

    @Test fun duplicateFilenameDoesNotReplaceOrRegisterTheExistingFile() {
        output.parentFile!!.mkdirs()
        assertTrue(output.createNewFile())
        val original = "Existing user bytes, not an export".toByteArray()
        output.writeBytes(original)
        val outcome = dispatch(EXPORT, exportArgs("<p>Replacement</p>"))
        assertTrue("Expected an explicit create failure, got $outcome", outcome is ToolDispatchOutcome.ExecutionFailed)
        assertArrayEquals(original, output.readBytes())
        assertTrue(storage.artifacts.listBySession(session).isEmpty())
    }

    private fun assertTableText(
        ref: String,
        pages: Int,
    ) {
        val markers = Regex("ITEM[0-9]{3}X")
        val actual = mutableListOf<String>()
        for (page in 1..pages) {
            val read = success("documents_read", pageArgs(ref, page))
            assertFalse(read.getValue("truncated").jsonPrimitive.boolean)
            val text = read.string("text").filterNot(Char::isWhitespace)
            if (page == 1) assertTrue("Chinese heading was not readable: $text", "季度结算明细" in text)
            actual += markers.findAll(text).map { it.value }.toList()
        }
        assertEquals((1..ROW_COUNT).map(::marker), actual)
    }

    private fun assertRenderedMarker(
        ref: String,
        page: Int,
        color: Int,
    ) {
        val view = success("documents_view", pageArgs(ref, page))
        val file = outputFile(view.string("imagePath"))
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
        try {
            val line = IntArray(bitmap.width)
            var matches = 0
            for (y in 0 until bitmap.height step 2) {
                bitmap.getPixels(line, 0, line.size, 0, y, line.size, 1)
                // ICC conversion of the embedded image can round a channel by one (green → #01ff00).
                matches +=
                    line.count { pixel ->
                        Color.alpha(pixel) == Color.alpha(color) &&
                            abs(Color.red(pixel) - Color.red(color)) <= 1 &&
                            abs(Color.green(pixel) - Color.green(color)) <= 1 &&
                            abs(Color.blue(pixel) - Color.blue(color)) <= 1
                    }
            }
            assertTrue("Expected embedded marker on page $page, found $matches matching pixels", matches >= 16)
        } finally {
            bitmap.recycle()
        }
    }

    private fun reportHtml() =
        buildString {
            append("<!doctype html><html lang='zh-CN'><meta charset='utf-8'><body><h1>季度结算明细</h1>")
            append(image(Color.RED))
            append("<table><thead><tr><th>编号</th><th>金额</th></tr></thead><tbody>")
            for (i in 1..ROW_COUNT) {
                append("<tr><td>${marker(i)}</td><td>$i</td></tr>")
            }
            append("</tbody></table>")
            append(image(Color.BLUE))
            append("</body></html>")
        }

    private fun image(color: Int): String {
        val bitmap = createBitmap(48, 24)
        try {
            bitmap.eraseColor(color)
            val bytes = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            return "<img src='data:image/png;base64,${Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)}'>"
        } finally {
            bitmap.recycle()
        }
    }

    private fun marker(i: Int) = "ITEM${i.toString().padStart(3, '0')}X"

    private fun outputFile(reference: String): File {
        val path = FileScopePath.fromModelReference(reference)
        require(path.scopeId == "app" && path.relativePath.startsWith("output/"))
        return File(app.filesDir, "workspaces/app/${path.relativePath}")
    }

    private fun exportArgs(html: String) =
        buildJsonObject {
            put("html", html)
            put("filename", filename)
        }

    private fun pageArgs(
        ref: String,
        page: Int,
    ) = buildJsonObject {
        put("documentRef", ref)
        put("page", page)
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private fun success(
        name: String,
        args: JsonObject,
    ): JsonObject {
        val outcome = dispatch(name, args)
        check(outcome is ToolDispatchOutcome.Succeeded) { "$name: $outcome" }
        check(!outcome.result.truncated)
        return Json.parseToJsonElement(outcome.result.payload).jsonObject
    }

    private fun dispatch(
        name: String,
        args: JsonObject,
    ): ToolDispatchOutcome =
        container.toolPipeline.dispatcher.dispatch(
            ToolDispatchRequest(
                toolCallId = UUID.randomUUID().toString(),
                turnId = turn,
                sessionId = session,
                toolName = ToolName(name),
                toolVersion = requireNotNull(container.toolPipeline.resolveLatest(name)).version,
                args = args,
                mode = AgentMode.ACT,
                profile = container.profileStore.profile,
                executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                dataOrigin = DataOrigin.WORKSPACE,
                scope = WorkspaceScope(requireNotNull(storage.workspaces.binding(session)).workspaceId),
                uiToken = "chat:$turn",
            ),
        )

    private companion object {
        const val EXPORT = "documents_html_to_pdf"
        const val ROW_COUNT = 120
    }
}
