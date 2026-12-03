package com.hilex.app.documents

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.model.AgentMode
import com.helix.core.model.DispatchOutcomeCode
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.OperationEffect
import com.helix.core.model.OperationRule
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.ToolDispatchOutcome
import com.helix.core.model.ToolName
import com.helix.core.policy.DataOrigin
import com.helix.core.policy.SessionPermissionConfig
import com.helix.core.policy.WorkspaceScope
import com.helix.core.storage.content.FileContentStore
import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ScopeRootResolver
import com.helix.tools.framework.ToolDispatchRequest
import com.hilex.app.HelixApplication
import com.hilex.app.chat.SessionWorkspaceService
import com.hilex.app.files.SharedStorageAccess
import com.hilex.app.ui.RequiresStorageHostPhase
import com.hilex.app.ui.SharedStoragePermissionRule
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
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
import java.io.File
import java.util.UUID

/** Offline production dispatcher, real workspace/snapshot, isolated reader and both packaged formats. */
class PresentationReadingDeviceTest {
    private val container = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
    private val storage = container.storage
    private val session = "slides-${UUID.randomUUID()}"
    private val turn = "$session-turn"
    private val binding get() = requireNotNull(storage.workspaces.binding(session))
    private val full = SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS)

    @Before fun selectDocuments() {
        val now = System.currentTimeMillis()
        storage.sessions.create(session, "Slide reading", null, null, now)
        storage.turns.start(turn, session, now)
        container.pluginService.selectFromUser(session, "bundled-plugin:documents", true)
        container.sessionPermissionEdit.saveSessionConfig(session, full, now)
    }

    @After fun cleanup() {
        if (storage.sessions.list().any { it.id == session }) storage.deleteSessionPermanently(session)
    }

    @Test fun inspectAndReadScopedPresentationsInSlideOrder() {
        for (format in listOf("ppt", "pptx")) {
            val directory = storage.workspaces.managedDirectory(binding.workspaceId).resolve(binding.relativePath)
            val file = directory.resolve("$session.$format").toFile()
            check(file.createNewFile())
            try {
                writeFixture(file, format)
                verifyDeck(file, format)
            } finally {
                file.delete()
            }
        }
    }

    @Test fun editRequiresSourceReadAndPublishesOnlyAVersionBoundSeparateCopy() {
        val directory = storage.workspaces.managedDirectory(binding.workspaceId).resolve(binding.relativePath)
        val source = directory.resolve("$session.pptx").toFile()
        val filename = "$session-edited.pptx"
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val output = app.filesDir.resolve("workspaces/app/output/$filename")
        check(source.createNewFile())
        try {
            writeFixture(source, "pptx")
            val relative = listOf(binding.relativePath, source.name).filter(String::isNotEmpty).joinToString("/")
            val path = FileScopePath(binding.workspaceId, relative).toModelReference()
            val observed = success("documents_inspect", buildJsonObject { put("path", path) }).string("sourceSha256")

            fun arguments(hash: String) =
                buildJsonObject {
                    put("path", path)
                    put("sourceSha256", hash)
                    put("filename", filename)
                    put("location", 2)
                    put("oldText", "Indigo slide 2")
                    put("newText", "Amended slide")
                }
            val tool = "documents_edit"
            for (effect in listOf(OperationEffect.FILE_READ_WORKSPACE, OperationEffect.FILE_MUTATION_EXTERNAL)) {
                assertEditDenied(arguments(observed), effect)
                assertFalse(output.exists())
                assertEquals(observed, FileContentStore.sha256Hex(source))
            }
            container.sessionPermissionEdit.saveSessionConfig(session, full, System.currentTimeMillis())
            assertTrue(dispatch(tool, arguments("0".repeat(64))) is ToolDispatchOutcome.ExecutionFailed)
            assertFalse(output.exists())
            val result = success(tool, arguments(observed))
            val row = storage.artifacts.resolve(result.string("artifactRef"))
            assertEquals(session, row.sessionId)
            assertEquals(turn, row.turnId)
            assertEquals("OUTPUT", row.purpose)
            assertEquals("scope:app:output/$filename", row.relativePath)
            assertEquals(FileContentStore.sha256Hex(output), row.sha256)
            assertEquals(row.sha256, result.string("sha256"))
            val inspect = success("documents_inspect", buildJsonObject { put("path", row.relativePath) })
            val read = success("documents_read", buildJsonObject { put("documentRef", inspect.string("documentRef")) })
            val slides = read.getValue("slides").jsonArray
            assertTrue(slides[0].jsonObject.string("text").contains("Indigo slide 1"))
            assertTrue(slides[1].jsonObject.string("text").contains("Amended slide"))
            assertFalse(slides[1].jsonObject.string("text").contains("Indigo slide 2"))
            assertTrue(dispatch(tool, arguments(observed)) is ToolDispatchOutcome.ExecutionFailed)
            assertEquals(row, storage.artifacts.listBySession(session).single { it.purpose == "OUTPUT" })
            assertEquals(row.sha256, FileContentStore.sha256Hex(output))
            assertEquals(observed, FileContentStore.sha256Hex(source))
        } finally {
            output.delete()
            source.delete()
        }
    }

    @Test fun ambiguousPptxEditLeavesSourceAndOutputUntouchedInBothSaveModes() {
        val directory = storage.workspaces.managedDirectory(binding.workspaceId).resolve(binding.relativePath)
        val source = directory.resolve("$session.pptx").toFile()
        val filename = "$session-copy.pptx"
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val output = app.filesDir.resolve("workspaces/app/output/$filename")
        check(source.createNewFile())
        try {
            writePptxTableFixture(source)
            val before = source.readBytes()
            val relative = listOf(binding.relativePath, source.name).filter(String::isNotEmpty).joinToString("/")
            val path = FileScopePath(binding.workspaceId, relative).toModelReference()
            val inspect = success("documents_inspect", buildJsonObject { put("path", path) })
            val read = success("documents_read", buildJsonObject { put("documentRef", inspect.string("documentRef")) })
            assertEquals(
                "Indigo slide 2\nIndigo slide 2\t\t80",
                read
                    .getValue("slides")
                    .jsonArray[1]
                    .jsonObject
                    .string("text"),
            )
            for (target in listOf(null, filename)) {
                val args =
                    buildJsonObject {
                        put("path", path)
                        put("sourceSha256", inspect.string("sourceSha256"))
                        put("location", 2)
                        put("oldText", "Indigo slide 2")
                        put("newText", "Revised")
                        target?.let { put("filename", it) }
                    }
                val failure = dispatch("documents_edit", args)
                check(failure is ToolDispatchOutcome.ExecutionFailed) { failure.toString() }
                assertTrue(failure.detail, "AMBIGUOUS_MATCH" in failure.detail)
                assertTrue(failure.sideEffectFree)
                assertArrayEquals(before, source.readBytes())
                assertFalse(output.exists())
                assertTrue(storage.artifacts.listBySession(session).none { it.purpose == "OUTPUT" })
            }
        } finally {
            source.delete()
            output.delete()
        }
    }

    @Test fun editDocxTableRowReopensAndLeavesOriginalUnchanged() {
        val directory = storage.workspaces.managedDirectory(binding.workspaceId).resolve(binding.relativePath)
        val source = directory.resolve("$session.docx").toFile()
        val filename = "$session-edited.docx"
        val output =
            ApplicationProvider.getApplicationContext<HelixApplication>().filesDir.resolve(
                "workspaces/app/output/$filename",
            )
        check(source.createNewFile())
        try {
            writeDocxFixture(source)
            val relative = listOf(binding.relativePath, source.name).filter(String::isNotEmpty).joinToString("/")
            val path = FileScopePath(binding.workspaceId, relative).toModelReference()
            val observed = success("documents_inspect", buildJsonObject { put("path", path) }).string("sourceSha256")
            val result =
                success(
                    "documents_edit",
                    buildJsonObject {
                        put("path", path)
                        put("sourceSha256", observed)
                        put("filename", filename)
                        put("location", 2)
                        put("oldText", "42")
                        put("newText", "四十三")
                    },
                )
            val row = storage.artifacts.resolve(result.string("artifactRef"))
            assertEquals("scope:app:output/$filename", row.relativePath)
            assertEquals(FileContentStore.sha256Hex(output), row.sha256)
            val inspected = success("documents_inspect", buildJsonObject { put("path", row.relativePath) })
            val read =
                success("documents_read", buildJsonObject { put("documentRef", inspected.string("documentRef")) })
            val blocks = read.getValue("blocks").jsonArray
            assertTrue(blocks[0].jsonObject.string("text").contains("中文文档测试"))
            assertTrue(blocks[1].jsonObject.string("text").contains("四十三"))
            assertEquals(observed, FileContentStore.sha256Hex(source))
        } finally {
            output.delete()
            source.delete()
        }
    }

    @Test fun editDocxInPlaceReopensOriginalTableRowAndRejectsStaleVersion() {
        verifyInPlaceEdit("docx", "blocks", "42", "四十三", writeSource = ::writeDocxFixture)
    }

    @Test fun editDocxWithSourceFilenameReopensOriginalTableRowAndRejectsStaleVersion() {
        verifyInPlaceEdit("docx", "blocks", "42", "四十三", useSourceFilename = true, writeSource = ::writeDocxFixture)
    }

    @Test fun editPptxInPlaceReopensOriginalSlideAndRejectsStaleVersion() {
        verifyInPlaceEdit("pptx", "slides", "Indigo slide 2", "Amended slide") { writeFixture(it, "pptx") }
    }

    @RequiresStorageHostPhase
    @Test fun editDocxInPlaceWritesOriginalInMappedSharedWorkspace() =
        SharedStoragePermissionRule().withGrant {
            val shared = SharedStorageAccess(ApplicationProvider.getApplicationContext<HelixApplication>())
            val selected = FileScopePath(SharedStorageAccess.SCOPE_ID, "Download/$session")
            check(shared.isWritable(selected.scopeId))
            val directory = shared.root().resolve(selected.relativePath).toFile()
            check(directory.mkdirs())
            try {
                val workspaces =
                    SessionWorkspaceService(storage.workspaces, ScopeRootResolver(shared::resolveRoot)) {
                        error("Expected a shared storage directory")
                    }
                val mapped = workspaces.bindProject(selected)
                storage.sessions.updateDetails(session, "Slide reading", mapped)
                assertEquals(mapped, requireNotNull(storage.sessions.find(session)).directoryRef)
                val resource = requireNotNull(storage.workspaces.find(binding.workspaceId))
                assertEquals("EXTERNAL", resource.ownership)
                assertEquals(selected.toModelReference(), resource.locator)
                verifyInPlaceEdit("docx", "blocks", "42", "四十三", directory, writeSource = ::writeDocxFixture)
            } finally {
                directory.deleteRecursively()
            }
        }

    private fun verifyInPlaceEdit(
        format: String,
        textCollection: String,
        oldText: String,
        newText: String,
        directory: File =
            storage.workspaces
                .managedDirectory(
                    binding.workspaceId,
                ).resolve(binding.relativePath)
                .toFile(),
        useSourceFilename: Boolean = false,
        writeSource: (File) -> Unit,
    ) {
        val source = directory.resolve("$session.$format")
        val relative = listOf(binding.relativePath, source.name).filter(String::isNotEmpty).joinToString("/")
        val path = FileScopePath(binding.workspaceId, relative).toModelReference()
        val inspectArgs = buildJsonObject { put("path", path) }
        val tool = "documents_edit"
        check(source.createNewFile())
        try {
            writeSource(source)
            val observed = success("documents_inspect", inspectArgs).string("sourceSha256")
            assertEquals(FileContentStore.sha256Hex(source), observed)

            fun arguments(
                from: String,
                to: String,
            ) = buildJsonObject {
                put("path", path)
                put("sourceSha256", observed)
                if (useSourceFilename) put("filename", source.name)
                put("location", 2)
                put("oldText", from)
                put("newText", to)
            }
            val edit = arguments(oldText, newText)
            for (effect in listOf(OperationEffect.FILE_READ_WORKSPACE, OperationEffect.FILE_MUTATION_WORKSPACE)) {
                assertEditDenied(edit, effect)
                assertEquals(observed, FileContentStore.sha256Hex(source))
            }
            container.sessionPermissionEdit.saveSessionConfig(session, full, System.currentTimeMillis())

            val result = success(tool, edit)
            val updated = FileContentStore.sha256Hex(source)
            assertFalse(observed == updated)
            assertEquals(path, result.string("path"))
            assertEquals(updated, result.string("sha256"))
            val expectedMediaType =
                when (format) {
                    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                    else -> error("Unknown fixture format $format")
                }
            assertEquals(expectedMediaType, result.string("mediaType"))
            assertEquals(source.length(), result.getValue("size").jsonPrimitive.long)
            assertFalse("artifactRef" in result)
            assertTrue(storage.artifacts.listBySession(session).none { it.purpose == "OUTPUT" })

            // The reverse edit matches the current text. Only the source version is stale.
            val stale = dispatch(tool, arguments(newText, oldText))
            assertTrue("$tool: $stale", stale is ToolDispatchOutcome.ExecutionFailed)
            assertEquals(updated, FileContentStore.sha256Hex(source))
            val reopened = success("documents_inspect", inspectArgs)
            assertEquals(path, reopened.string("sourcePath"))
            assertEquals(updated, reopened.string("sourceSha256"))
            val read = success("documents_read", buildJsonObject { put("documentRef", reopened.string("documentRef")) })
            val text =
                read
                    .getValue(textCollection)
                    .jsonArray[1]
                    .jsonObject
                    .string("text")
            assertTrue(text, newText in text)
            assertFalse(text, oldText in text)
        } finally {
            source.delete()
        }
    }

    private fun assertEditDenied(
        arguments: JsonObject,
        effect: OperationEffect,
    ) {
        val rules =
            SessionPermissionConfig.copyPreset(SessionPermissionMode.FULL_ACCESS) + (effect to OperationRule.DENY)
        container.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.custom(rules),
            System.currentTimeMillis(),
        )
        val denied = dispatch("documents_edit", arguments)
        check(denied is ToolDispatchOutcome.Denied) { "$effect: $denied" }
        assertEquals(DispatchOutcomeCode.OPERATION_DENIED, denied.code)
    }

    private fun writeFixture(
        file: File,
        format: String,
    ) {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        assets.open("documents/presentation-smoke.$format").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
    }

    private fun verifyDeck(
        file: File,
        format: String,
    ) {
        val relative = listOf(binding.relativePath, file.name).filter(String::isNotEmpty).joinToString("/")
        val path = FileScopePath(binding.workspaceId, relative).toModelReference()
        val hash = FileContentStore.sha256Hex(file)
        val inspect = success("documents_inspect", buildJsonObject { put("path", path) })
        assertEquals(2, inspect.getValue("slideCount").jsonPrimitive.int)
        assertEquals(format, inspect.string("format"))
        assertEquals(hash, inspect.string("sourceSha256"))
        assertEquals(path, inspect.string("sourcePath"))
        assertFalse("slides" in inspect)
        val ref = inspect.string("documentRef")
        val args = buildJsonObject { put("documentRef", ref) }
        val denied =
            SessionPermissionConfig.copyPreset(SessionPermissionMode.FULL_ACCESS) +
                (OperationEffect.FILE_READ_WORKSPACE to OperationRule.DENY)
        container.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.custom(denied),
            System.currentTimeMillis(),
        )
        val outcome = dispatch("documents_read", args)
        check(outcome is ToolDispatchOutcome.Denied) { "Revoked workspace read did not stop $format: $outcome" }
        assertEquals(DispatchOutcomeCode.OPERATION_DENIED, outcome.code)
        container.sessionPermissionEdit.saveSessionConfig(session, full, System.currentTimeMillis())
        val read = success("documents_read", args)
        assertEquals(hash, read.string("sourceSha256"))
        assertEquals(ref, read.string("documentRef"))
        val slides = read.getValue("slides").jsonArray.map { it.jsonObject }
        assertSlides(format, slides)
        val tail =
            success(
                "documents_read",
                buildJsonObject {
                    put("documentRef", ref)
                    put("startSlide", 2)
                },
            )
        assertEquals(
            slides.last(),
            tail
                .getValue("slides")
                .jsonArray
                .single()
                .jsonObject,
        )
        assertEquals(hash, FileContentStore.sha256Hex(file))
    }

    private fun assertSlides(
        format: String,
        slides: List<JsonObject>,
    ) {
        assertEquals(listOf(1, 2), slides.map { it.getValue("slide").jsonPrimitive.int })
        val titles =
            if (format ==
                "ppt"
            ) {
                listOf("Cobalt opening", "Amber closing 月")
            } else {
                listOf("Indigo slide 1", "Indigo slide 2")
            }
        val notes =
            if (format ==
                "ppt"
            ) {
                listOf("Speaker cobalt only", "Speaker amber only")
            } else {
                listOf("Indigo speaker 1", "Indigo speaker 2")
            }
        for (i in slides.indices) {
            // The binary export also carries an evaluation watermark as body text.
            val body = slides[i].string("text").lines().map(String::trim)
            assertTrue("Missing title ${titles[i]} in $body", titles[i] in body)
            assertFalse(titles[1 - i] in body)
            assertFalse(notes[i] in body)
            assertEquals(notes[i], slides[i].string("notes").trim())
        }
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private fun success(
        name: String,
        args: JsonObject,
    ): JsonObject {
        val result = dispatch(name, args)
        check(result is ToolDispatchOutcome.Succeeded) { "$name: $result" }
        check(!result.result.truncated)
        return Json.parseToJsonElement(result.result.payload).jsonObject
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
                scope = WorkspaceScope(binding.workspaceId),
                uiToken = "chat:$turn",
            ),
        )
}
