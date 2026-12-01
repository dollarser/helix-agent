package com.helix.app.chat

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.HelixApplication
import com.helix.app.proot.ExecutionOwnershipStore
import com.helix.app.registerSessionRuntimeTools
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.NoCancellation
import com.helix.runtime.quickjs.JsExecutionClient
import com.helix.runtime.quickjs.JsNativeAccessSettings
import com.helix.runtime.quickjs.JsNativeExecutionService
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ExecutionOwnership
import com.helix.tools.framework.ToolExecutorResult
import com.helix.tools.framework.ToolRegistry
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@SdkSuppress(minSdkVersion = 36, maxSdkVersion = 36)
class NativeJavascriptSameBootAdmissionDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun freshNativeCallRunsWithCorruptIdleInventory() =
        withFixture { root ->
            val record = File(root, "owner")
            assertCompleted(request(record, "return 11"), 11)
            assertTrue(store(record).owners().isEmpty())
            corrupt(record)
            assertFreshExecution(record)
        }

    @Test fun anonymousActiveNativeCallRejectsContenderUntilOriginalBinderDies() =
        withFixture { root ->
            val record = File(root, "owner")
            val started = File(root, "started")
            val release = File(root, "release")
            val finished = File(root, "finished")
            val contender = File(root, "contender")
            val nonce = UUID.randomUUID().toString()
            val gate = JsonPrimitive(release.path)
            release.writeText("wait")
            val script =
                """
                native.files.writeText(${JsonPrimitive(started.path)}, 'ready');
                let signal;
                while ((signal = native.files.readText($gate)) !== '$nonce') {
                    native.java.staticCall('java.lang.Thread', 'sleep', ['long'], ['25']);
                }
                native.files.writeText(${JsonPrimitive(finished.path)}, signal);
                return 73;
                """.trimIndent()
            val pool = Executors.newSingleThreadExecutor()
            try {
                val old = pool.submit<ToolExecutorResult> { request(record, script) }
                val deadline = SystemClock.elapsedRealtime() + 15_000
                while (!started.exists() && !old.isDone && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(25)
                }
                assertTrue("Original native script never started", started.isFile)
                val originalOwner = store(record).owners().single()
                assertTrue(originalOwner.executionId.startsWith("quickjs-native:"))
                observeRunningBinder { binder ->
                    corrupt(record)
                    val attempt = "native.files.writeText(${JsonPrimitive(contender.path)}, 'ran'); return 1"
                    val rejected = request(record, attempt)
                    assertTrue(rejected.toString(), rejected is ToolExecutorResult.Failed)
                    rejected as ToolExecutorResult.Failed
                    val status = rejected.auditDetail?.get("status")
                    assertEquals(rejected.detail, JsonPrimitive("NATIVE_HOST_BUSY"), status)
                    assertTrue(rejected.sideEffectFree)
                    assertFalse(contender.exists())
                    assertFalse(JsExecutionClient(context).retireNativeHost(UUID.randomUUID().toString()))
                    assertTrue("Original native process died during contention", binder.pingBinder())
                    assertFalse(old.isDone)
                    assertFalse(finished.exists())
                    release.writeText(nonce)
                    assertCompleted(old.get(15, TimeUnit.SECONDS), 73)
                    assertEquals(nonce, finished.readText())
                    assertFalse("Original Binder survived completion", binder.isBinderAlive)
                }
                assertFreshExecution(record)
                assertFalse(contender.exists())
            } finally {
                release.writeText(nonce)
                pool.shutdown()
                check(pool.awaitTermination(30, TimeUnit.SECONDS)) { "Original native caller did not exit" }
            }
        }

    private fun assertFreshExecution(record: File) {
        val marker = File(record.parentFile, "fresh")
        val script = "native.files.writeText(${JsonPrimitive(marker.path)}, 'fresh'); return 42"
        assertCompleted(request(record, script), 42)
        assertEquals("fresh", marker.readText())
    }

    private fun assertCompleted(
        result: ToolExecutorResult,
        value: Int,
    ) {
        assertTrue(result.toString(), result is ToolExecutorResult.Completed)
        val output = (result as ToolExecutorResult.Completed).output.jsonObject
        assertEquals(JsonPrimitive(value.toString()), output["result"])
    }

    private fun corrupt(record: File) {
        assertTrue(record.isFile)
        record.writeBytes(byteArrayOf(0, 0, 0, 1, 0)) // Truncate the count after the version header.
        val inventory = store(record).inventory()
        assertTrue(inventory.hasUnknownOwners && inventory.unknownMayBeRunning)
        assertTrue(inventory.owners.isEmpty())
    }

    private fun store(record: File) =
        ExecutionOwnershipStore.shared(record, File(record.parentFile, "evidence"), ::boot)

    // Reconstruct both the host coordinator and the file-backed store on each call. A contender
    // sharing the original coordinator could be refused solely by its process-local active set.
    private fun request(
        record: File,
        source: String,
    ): ToolExecutorResult {
        val ownership = ExecutionOwnership(store(record))
        val registry = ToolRegistry()
        val app = context.applicationContext as HelixApplication
        registerSessionRuntimeTools(
            registry,
            com.helix.app.SessionRuntimeTools(JsExecutionClient(context)),
            requireNotNull(app.appContainer.userQuestions),
            ownership,
            { null },
        )
        val tool = requireNotNull(registry.resolveLatestBinding("code_javascript_run"))
        val call =
            ExecutableToolCall(
                UUID.randomUUID().toString(),
                tool.ref.name.value,
                tool.ref.version.value
                    .toString(),
                buildJsonObject {
                    put("access", "native")
                    put("code", source)
                },
                ExecutionTargetType.LOCAL_QUICKJS,
                Instant.now().plusSeconds(30),
                NoCancellation,
            )
        return ownership.guard(tool.executor).execute(call)
    }

    private fun observeRunningBinder(action: (IBinder) -> Unit) {
        val connected = CountDownLatch(1)
        val original = AtomicReference<IBinder>()
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(
                    name: ComponentName,
                    service: IBinder,
                ) {
                    original.compareAndSet(null, service)
                    connected.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName) = Unit
            }
        // Attach only after the script's marker, without creating a replacement service.
        val intent = Intent(context, JsNativeExecutionService::class.java)
        assertTrue(context.bindService(intent, 0, context.mainExecutor, connection))
        try {
            assertTrue("No Binder for the live native script", connected.await(5, TimeUnit.SECONDS))
            action(requireNotNull(original.get()))
        } finally {
            context.unbindService(connection)
        }
    }

    private fun boot() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)

    private fun withFixture(action: (File) -> Unit) {
        check(context.packageName == "com.helix.agent.developer.asrvalidation")
        val initialBoot = boot()
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "native-admission-").toFile()
        val settings = JsNativeAccessSettings(context)
        val enabled = settings.enabled
        try {
            settings.setEnabled(true)
            action(root)
            assertEquals(initialBoot, boot())
        } finally {
            settings.setEnabled(enabled)
            root.deleteRecursively()
        }
    }
}
