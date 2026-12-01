package com.helix.app.proot

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.runtime.proot.client.PackageManagerProotRuntimeProbe
import com.helix.runtime.proot.client.ProotConnection
import com.helix.runtime.proot.client.ProotRuntimeSupervisor
import com.helix.runtime.proot.client.RepairEntryResult
import com.helix.runtime.proot.core.RuntimeLockCodec
import com.helix.runtime.proot.ipc.ProotHandshakeClient
import com.helix.runtime.proot.ipc.ProotRuntimeAvailability
import com.helix.runtime.proot.ipc.ProotRuntimeProtocol
import com.helix.runtime.proot.ipc.UnavailableCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Developer binding checks for the PRoot service in the target APK's private process.
 * scripts/verify-integrated-runtimes.py selects the death/rebind and null-bind methods.
 */
@RunWith(AndroidJUnit4::class)
class ProotRuntimeBindingE2eDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val supervisor = ProotRuntimeSupervisor(context)

    private fun requireWarmCompanion() {
        assumeTrue(
            "Developer target package is unavailable",
            companionInstalled(context),
        )
        assumeTrue(
            "Developer target package is stopped",
            !probeStoppedState(context),
        )
    }

    // ------------------------------------------------------------------
    // SAFE methods: pass under the plain connected run with a warm companion.
    // ------------------------------------------------------------------

    @Test
    fun coldBindHandshakeVerifiesTheLockConsistentDescriptor() {
        requireWarmCompanion()
        if (!supervisor.installationReady()) ensureInstalledRuntime(context)
        val availability =
            runOnWorker { supervisor.verify(System.currentTimeMillis()) } as ProotRuntimeAvailability.Verified
        val descriptor = availability.descriptor
        assertEquals(ProotRuntimeProtocol.PROTOCOL_VERSION, descriptor.protocolVersion)
        assertEquals("arm64-v8a", descriptor.abi)
        assertEquals(listOf("handshake", "jobs", "stdio"), descriptor.capabilities)
        // Independently read the installed APK's pinned asset, not a pre-MCP-stdio
        // historical digest or the handshake's own manifest response.
        val companionContext = context.createPackageContext(context.packageName, 0)
        val embeddedLock =
            companionContext.assets.open("runtime/runtime-lock.json").bufferedReader().use {
                RuntimeLockCodec.parse(it.readText())
            }
        assertEquals(RuntimeLockCodec.sha256Hex(embeddedLock), descriptor.lockSha256)
        val versionName =
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        assertEquals(versionName, descriptor.runtimeVersion)
        assertEquals(descriptor.lockSha256, supervisor.installation().manifest?.lockSha256)
    }

    @Test
    fun aSecondVerificationChecksTheCurrentInstalledCopy() {
        requireWarmCompanion()
        if (!supervisor.installationReady()) ensureInstalledRuntime(context)
        val first = runOnWorker { supervisor.verify(System.currentTimeMillis()) }
        assertTrue("first verification must pass: $first", first is ProotRuntimeAvailability.Verified)
        assertTrue(supervisor.installationReady())
        val second = runOnWorker { supervisor.verify(System.currentTimeMillis()) }
        assertTrue(
            "second verification against the anchor must pass: $second",
            second is ProotRuntimeAvailability.Verified,
        )
    }

    @Test
    // @Suppress("SwallowedException") — the DeadObjectException from the
    // self-kill transact IS the expected signal (the server died before its
    // reply got out); nothing is lost, the DEAD_OBJECT assertion below is the
    // real check.
    @Suppress("SwallowedException")
    fun aProcessDeathIsDeadObjectAndTheColdRebindRecovers() {
        requireWarmCompanion()
        if (!supervisor.installationReady()) ensureInstalledRuntime(context)
        runOnWorker {
            val connection = supervisor.openConnection()
            val opened = connection as ProotConnection.Opened
            // Debug crash-injection seam: kill the companion process mid-binding.
            // The transact itself may throw DeadObjectException when the server
            // dies before its reply is delivered — that IS the expected signal,
            // not a failure.
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                try {
                    opened.binder.transact(ProotRuntimeProtocol.TX_DEBUG_SELF_KILL, data, reply, 0)
                } catch (e: DeadObjectException) {
                    // killed before the reply got out — expected
                }
            } finally {
                data.recycle()
                reply.recycle()
            }
            Thread.sleep(1_000)
            val outcome = ProotHandshakeClient.handshake(opened.binder)
            val failed = outcome as ProotHandshakeClient.Outcome.Failed
            assertEquals(UnavailableCause.DEAD_OBJECT, failed.cause)
            supervisor.closeConnection()
            // ADR-0007: no process liveness in availability — the cold rebind works.
            val recovered = supervisor.verify(System.currentTimeMillis())
            assertTrue(
                "cold rebind after death must recover: $recovered",
                recovered is ProotRuntimeAvailability.Verified,
            )
            Unit
        }
    }

    @Test
    fun theUserGatedRepairEntryOpensAndTheCompanionVerifies() {
        requireWarmCompanion()
        if (!supervisor.installationReady()) ensureInstalledRuntime(context)
        val opened = supervisor.openRepairActivity()
        assertTrue("repair entry must open the minimal activity: $opened", opened is RepairEntryResult.Opened)
        Thread.sleep(2_000)
        val availability =
            runOnWorker { supervisor.verify(System.currentTimeMillis()) } as ProotRuntimeAvailability.Verified
        assertEquals(ProotRuntimeProtocol.PROTOCOL_VERSION, availability.descriptor.protocolVersion)
    }

    @Test
    fun aNullOnBindIsAnImmediateBindRefusedNotATimeout() {
        requireWarmCompanion()
        if (!supervisor.installationReady()) ensureInstalledRuntime(context)
        runOnWorker<Unit>(timeoutMs = 30_000L) {
            val intent =
                Intent()
                    .setComponent(
                        ComponentName(
                            context.packageName,
                            ProotRuntimeProtocol.SERVICE_CLASS,
                        ),
                    ).putExtra(ProotRuntimeProtocol.EXTRA_DEBUG_NULL_BIND, true)
            val arrived = CountDownLatch(1)
            val which =
                java.util.concurrent.atomic
                    .AtomicReference("none")
            val binderBox =
                java.util.concurrent.atomic
                    .AtomicReference<IBinder>()
            val connection =
                object : android.content.ServiceConnection {
                    override fun onServiceConnected(
                        name: ComponentName,
                        service: IBinder,
                    ) {
                        binderBox.set(service)
                        which.set("connected")
                        arrived.countDown()
                    }

                    override fun onServiceDisconnected(name: ComponentName) {
                        // no-op: the null-binding path is under test
                    }

                    override fun onNullBinding(name: ComponentName) {
                        which.set("null")
                        arrived.countDown()
                    }

                    override fun onBindingDied(name: ComponentName) {
                        which.set("died")
                        arrived.countDown()
                    }
                }
            val ctx = context
            require(ctx.bindService(intent, connection, Context.BIND_AUTO_CREATE))
            try {
                assertTrue("the platform must deliver a binding event (latch)", arrived.await(15, TimeUnit.SECONDS))
                assertEquals("the debug seam must produce a NULL binding", "null", which.get())
                assertNull("a null binding must carry no binder", binderBox.get())
            } finally {
                ctx.unbindService(connection)
            }
        }
    }

    @Test
    fun missingRuntimeServiceIsStablyReported() {
        // The instrumentation APK is installed but does not declare the private runtime service.
        val testPackage = InstrumentationRegistry.getInstrumentation().context.packageName
        val missing = ProotRuntimeSupervisor(context, PackageManagerProotRuntimeProbe(context, testPackage))
        val unavailable =
            runOnWorker { missing.verify(System.currentTimeMillis()) } as ProotRuntimeAvailability.Unavailable
        assertEquals(UnavailableCause.NOT_INSTALLED, unavailable.cause)
        assertEquals(
            RepairEntryResult.Unavailable(UnavailableCause.NOT_INSTALLED),
            missing.openRepairActivity(),
        )
    }
}

// ----------------------------------------------------------------------
// Device-state probes + the worker runner (file-level to keep the test class
// within the detekt function budget).
// ----------------------------------------------------------------------

// @Suppress("SwallowedException") — a NameNotFound IS the answer: "companion
// not installed" (which is also "not stopped").
@Suppress("SwallowedException")
private fun companionAppInfo(context: Context): ApplicationInfo? =
    try {
        context.packageManager.getPackageInfo(context.packageName, 0).applicationInfo
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

private fun companionInstalled(context: Context): Boolean = companionAppInfo(context) != null

/** The companion's force-stopped state as seen across packages (FLAG_STOPPED). */
private fun probeStoppedState(context: Context): Boolean {
    val appInfo = companionAppInfo(context) ?: return false
    return appInfo.flags and ApplicationInfo.FLAG_STOPPED != 0
}

/**
 * Runs [block] on a worker thread and waits with a hard deadline. Safe to
 * block here: `am instrument` (AndroidJUnitRunner) executes test methods on
 * the `Instr:` thread, NOT the main thread — the main looper keeps running,
 * so the ServiceConnection callbacks (delivered on the main looper) can
 * complete the blocking bind. Never call this from the main thread: a plain
 * `future.get()` there would deadlock the handshake.
 *
 * @Suppress("TooGenericExceptionCaught") — EVERY worker failure must surface as
 * the future's failure (fail-closed test semantics); no type is special.
 */
@Suppress("TooGenericExceptionCaught", "ThrowsCount")
private fun <T> runOnWorker(
    timeoutMs: Long = 60_000L,
    block: () -> T,
): T {
    val future = CompletableFuture<T>()
    Thread {
        try {
            future.complete(block())
        } catch (e: Throwable) {
            future.completeExceptionally(e)
        }
    }.start()
    return try {
        future.get(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (e: java.util.concurrent.ExecutionException) {
        throw e.cause ?: e
    } catch (e: InterruptedException) {
        throw IllegalStateException("worker interrupted", e)
    } catch (e: java.util.concurrent.TimeoutException) {
        throw IllegalStateException("worker exceeded ${timeoutMs}ms", e)
    }
}
