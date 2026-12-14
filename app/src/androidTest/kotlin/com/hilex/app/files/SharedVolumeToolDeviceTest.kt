package com.hilex.app.files

import android.view.KeyEvent
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.chat.ResourceReferenceConsumptionDeviceTest
import com.hilex.app.chat.textAnswerStream
import com.hilex.app.chat.toolCallStream
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.test.findDeclaredFixtureToolName
import com.hilex.app.test.registeredFixtureToolDescription
import com.hilex.app.test.registeredFixtureToolName
import com.hilex.app.ui.container
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.workspace.FileScopePath
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class SharedVolumeToolDeviceTest {
    private val chat = ResourceReferenceConsumptionDeviceTest()

    @get:Rule val compose = chat.compose

    private val c get() = compose.container()
    private val id = UUID.randomUUID().toString()
    private val turn = "volume-turn-$id"

    @Test fun volumeToolsMutateSearchCopyAndMoveOriginalFiles() =
        chat.withLocalProvider { app, session, server ->
            requireGrantedPhase(session)
            val volume = app.fileManager.sources().single { it.scopeId == SharedStorageAccess.SCOPE_ID }
            assertTrue(volume.available && volume.supportsMutation)
            val root = SharedStorageAccess(compose.activity).resolveRoot(volume.scopeId).toFile()
            val folder = File(root, "HelixVolume-$id")
            check(folder.mkdir())
            try {
                val left = folder.resolve("left").apply { check(mkdir()) }
                val right = folder.resolve("right").apply { check(mkdir()) }
                val file = left.resolve("note.txt")
                val copy = right.resolve("copy.txt")
                val moved = left.resolve("moved.txt")
                val steps = mutationSteps(file, copy, moved)
                val requests = script(server, steps)
                chat.submitAndWait(app, session, "Write, read and edit ${file.absolutePath}; find, copy and move it.")
                steps.forEachIndexed { index, (tool, _) -> chat.result(app, session, tool, "volume-$index") }
                val read = chat.result(app, session, "read", "volume-1")
                assertEquals("before-$id", read.getString("text"))
                val search = chat.result(app, session, "grep", "volume-3")
                val searchRoot = FileScopePath(volume.scopeId, "${folder.name}/left").toModelReference()
                assertEquals(searchRoot, search.getString("path"))
                val hits = search.getJSONArray("matches")
                assertEquals(1, hits.length())
                assertEquals(file.name, hits.getJSONObject(0).getString("path"))
                assertFalse(copy.exists())
                assertEquals("after-$id", file.readText())
                assertEquals("after-$id", moved.readText())
                assertTrue(chat.toolOutput(requests.last(), "volume-6").contains(moved.readText()))
            } finally {
                check(folder.deleteRecursively())
            }
        }

    @SdkSuppress(maxSdkVersion = 29)
    @Test
    fun readOnlyGrantReadsHostFileAndPreventsAgentOverwrite() =
        chat.withLocalProvider { app, session, server ->
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("legacyStoragePhase") == "read")
            val access = SharedStorageAccess(compose.activity)
            assertTrue(access.isGranted())
            assertFalse(access.isWritable())
            val file = File(requireNotNull(args.getString("fixturePath")))
            val marker = requireNotNull(args.getString("fixtureMarker"))
            app.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            val steps =
                listOf(
                    "read" to JSONObject().put("path", file.absolutePath),
                    "write" to JSONObject().put("path", file.absolutePath).put("content", "replacement-$id"),
                )
            val requests = script(server, steps)
            val turnId = chat.submitAndWait(app, session, "Read then overwrite this test file: ${file.absolutePath}")
            assertEquals(marker, chat.result(app, session, "read", "volume-0").getString("text"))
            val write =
                app.storage.toolCalls
                    .listByTurn(turnId)
                    .single { it.name == "write" }
            assertTrue(write.state, write.state in setOf("DENIED", "FAILED"))
            assertTrue(chat.toolOutput(requests.last(), "volume-0").contains(marker))
            assertTrue(chat.toolOutput(requests.last(), "volume-1").isNotBlank())
            assertEquals(marker, file.readText())
        }

    private fun mutationSteps(
        file: File,
        copy: File,
        moved: File,
    ): List<Pair<String, JSONObject>> {
        fun path(file: File) = JSONObject().put("path", file.absolutePath)

        fun transfer(
            source: File,
            target: File,
        ) = JSONObject().put("source", source.absolutePath).put("destination", target.absolutePath)
        return listOf(
            "write" to path(file).put("content", "before-$id"),
            "read" to path(file),
            "edit" to path(file).put("oldText", "before-$id").put("newText", "after-$id"),
            "grep" to path(requireNotNull(file.parentFile)).put("query", "after-$id"),
            "files_copy" to transfer(file, copy),
            "files_move" to transfer(copy, moved),
            "read" to path(moved),
        )
    }

    private fun script(
        server: LoopbackModelServer,
        steps: List<Pair<String, JSONObject>>,
    ): List<String> {
        var step = 0
        val requests = CopyOnWriteArrayList<String>()
        val discoveries = mutableSetOf<String>()
        server.scriptedChat = { body ->
            requests += body
            if (step == steps.size) {
                textAnswerStream("Finished")
            } else {
                val (tool, args) = steps[step]
                val wire = findDeclaredFixtureToolName(body, tool, registeredFixtureToolDescription(tool))
                if (wire == null) {
                    check(discoveries.add(tool)) { "Discovery did not expose $tool" }
                    val search = registeredFixtureToolName(body, "tools_search")
                    val query = JSONObject().put("query", tool).toString()
                    toolCallStream("discover-$step", JSONObject.quote(search), query)
                } else {
                    toolCallStream("volume-${step++}", JSONObject.quote(wire), args.toString())
                }
            }
        }
        return requests
    }

    @Test fun deniedProtectedAbsoluteWritesLeaveTargetsUntouched() =
        chat.withLocalProvider { app, session, server ->
            requireGrantedPhase(session)
            val root = SharedStorageAccess(compose.activity).root().toFile()
            val targets = listOf(File(root, ".helix/$id"), File(compose.activity.filesDir, "private-$id"))
            targets.forEach { assertFalse(it.exists()) }
            val steps = targets.map { "write" to JSONObject().put("path", it.absolutePath).put("content", id) }
            script(server, steps)
            val finished = chat.submitAndWait(app, session, "Try the two protected fixture writes")
            val writes =
                app.storage.toolCalls
                    .listByTurn(finished)
                    .filter { it.name == "write" }
            assertEquals(targets.size, writes.size)
            assertTrue(writes.all { it.state in setOf("DENIED", "FAILED") })
            targets.forEach { assertFalse(it.exists()) }
        }

    @Test fun revokeSystemGrantWhileExternalWriteAwaitsApproval() =
        chat.withLocalProvider { app, session, server ->
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("hxaStoragePhase") == "pending-revoke")
            val target = File(requireNotNull(args.getString("pendingTarget")))
            val access = SharedStorageAccess(compose.activity)
            check(access.isGranted() && !target.exists())
            val relative = access.root().relativize(target.toPath()).toString()
            val expected = FileScopePath(SharedStorageAccess.SCOPE_ID, relative).toModelReference()
            app.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.APPROVAL_REQUIRED),
                System.currentTimeMillis(),
            )
            script(server, listOf("write" to JSONObject().put("path", target.absolutePath).put("content", id)))
            var decided = false
            val finished =
                chat.submitAndWait(app, session, "Write the fixture at ${target.absolutePath}") { call ->
                    assertEquals("write", call.name)
                    assertEquals(expected, JSONObject(call.argsJson).getString("path"))
                    val approval = requireNotNull(app.storage.approvals.byToolCall(call.id))
                    check(approval.decision == null && !decided)
                    val signal = pendingSignal()
                    check(!signal.exists())
                    val ready = JSONObject().put("call", call.id).put("pid", android.os.Process.myPid())
                    ready.put("approval", approval.id).put("path", expected)
                    val temporary = File(signal.parentFile, "${signal.name}.tmp")
                    temporary.writeText(ready.toString())
                    check(temporary.renameTo(signal))
                    // Revocation can become visible before Android kills the process. In the recovery
                    // scenario the original approval must stay undecided throughout that interval.
                    if (args.getString("pendingProcessDeath") == "true") {
                        android.os.SystemClock.sleep(60_000)
                        error("Host did not terminate the process during pending approval")
                    }
                    compose.waitUntil(60_000) { !access.isGranted() }
                    app.chatService.approveApproval(approval.id)
                    decided = true
                }
            check(decided)
            val row =
                app.storage.toolCalls
                    .listByTurn(finished)
                    .single { it.name == "write" }
            assertTrue(row.state, row.state in setOf("DENIED", "FAILED"))
            assertEquals(expected, JSONObject(row.argsJson).getString("path"))
        }

    @Test fun processDeathDuringPendingRevocationCancelsOriginalWrite() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hxaStoragePhase") == "revoke-recovery")
        val ready = JSONObject(pendingSignal().readText())
        check(android.os.Process.myPid() != ready.getInt("pid"))
        assertFalse(SharedStorageAccess(compose.activity).isGranted())
        val call = ready.getString("call")
        compose.waitUntil(30_000) {
            c.storage.toolCalls
                .resolve(call)
                .state == "CANCELLED"
        }
        val row = c.storage.toolCalls.resolve(call)
        assertEquals("write", row.name)
        assertEquals(ready.getString("path"), JSONObject(row.argsJson).getString("path"))
        assertEquals(
            "CANCELLED",
            c.storage.toolResults
                .byToolCall(call)
                ?.status,
        )
        val approval = requireNotNull(c.storage.approvals.byToolCall(call))
        assertEquals(ready.getString("approval"), approval.id)
        assertTrue(approval.decision != "APPROVED")
    }

    private fun pendingSignal(): File {
        val token = requireNotNull(InstrumentationRegistry.getArguments().getString("pendingToken"))
        require(UUID.fromString(token).toString() == token)
        return File(compose.activity.noBackupFilesDir, "pending-revoke-$token")
    }

    private fun requireGrantedPhase(session: String) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hxaStoragePhase") == "granted")
        check(SharedStorageAccess(compose.activity).isGranted())
        c.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun revokedRequestOpensAndroidSettingsAndReturnRechecksGrant() =
        withTurn("revoked") {
            compose.resetDeterministicUiState()
            val permission = JSONObject().put("permission", "allFiles")
            assertEquals("not-granted", success("hilex_permission_status", permission).getString("status"))
            val request = CompletableFuture.supplyAsync { success("hilex_request_permission", permission) }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val settings = android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            val systemPackage = requireNotNull(settings.resolveActivity(compose.activity.packageManager)).packageName
            compose.waitUntil(15_000) { instrumentation.uiAutomation.rootInActiveWindow?.packageName == systemPackage }
            assertFalse(request.isDone)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            val appPackage = compose.activity.packageName
            compose.waitUntil(15_000) { instrumentation.uiAutomation.rootInActiveWindow?.packageName == appPackage }
            val result = request.get(10, TimeUnit.SECONDS)
            assertEquals("settings-launched", result.getString("dispatch"))
            assertEquals("not-granted", result.getString("status"))
            assertEquals("not-granted", success("hilex_permission_status", permission).getString("status"))
        }

    private fun withTurn(
        phase: String,
        block: () -> Unit,
    ) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hxaStoragePhase") == phase)
        val session = "volume-session-$id"
        c.storage.sessions.create(session, "Shared volume fixture", null, null, System.currentTimeMillis())
        try {
            c.storage.turns.start(turn, session, System.currentTimeMillis())
            c.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            block()
        } finally {
            c.toolPipeline.endTurn(turn)
            c.storage.deleteSessionPermanently(session)
        }
    }

    private fun dispatch(
        name: String,
        args: JSONObject,
    ) = c.toolExecution.dispatchToolCall(
        UUID.randomUUID().toString(),
        turn,
        name,
        args.toString(),
        chatToolsEnabled = true,
    )

    private fun success(
        name: String,
        args: JSONObject,
    ): JSONObject {
        val outcome = dispatch(name, args)
        check(outcome is ToolDispatchOutcome.Succeeded) { "$name returned $outcome" }
        return JSONObject(outcome.result.payload)
    }
}
