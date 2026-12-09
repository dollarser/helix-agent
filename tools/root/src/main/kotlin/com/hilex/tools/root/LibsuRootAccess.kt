package com.hilex.tools.root

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import java.util.concurrent.atomic.AtomicInteger

/** Production libsu adapter. Merely constructing it does not inspect or request Root. */
class LibsuRootAccess(
    context: Context,
    serviceClass: Class<out HelixRootService> = HelixRootService::class.java,
) : RootOperationPort {
    private val driver = LibsuRootAccessDriver(context.applicationContext, serviceClass)
    private val controller = RootAccessController(driver)

    /** Existing, explicitly granted connection only; never launches a shell or binds on demand. */
    fun connectedBinder(): IBinder? =
        driver.connectedBinder().takeIf {
            controller.status() == RootAccessStatus(RootGrantState.GRANTED, RootServiceState.CONNECTED)
        }

    /** Passive observation only: does not request Root or start a service. */
    val cachedAppGrant: Boolean? get() = controller.cachedAppGrant

    override fun status(): RootAccessStatus = controller.status()

    override fun execute(request: RootOperationRequest): RootOperationResult = controller.execute(request)

    fun onProfileChanged(isAdvanced: Boolean): RootAccessStatus = controller.onProfileChanged(isAdvanced)

    fun onAppBackgrounded(): RootAccessStatus = controller.onAppBackgrounded()

    /** Must only be called from the explicit user-facing "Request Root" action. */
    fun requestRoot(): RootRequestStatus = controller.requestRoot()

    fun requestAuthorization(): RootRequestStatus = controller.requestRoot(connect = false)

    fun connectAuthorized(): RootRequestStatus = controller.connectAuthorized()

    fun disconnect() = controller.disconnect()

    internal fun rootServiceProcessIdForTest(): Int? = controller.rootServiceProcessIdForTest()
}

@Suppress("TooManyFunctions") // one adapter owns the complete libsu/Binder lifecycle
private class LibsuRootAccessDriver(
    private val context: Context,
    private val serviceClass: Class<out HelixRootService>,
) : RootAccessDriver {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var connection: ServiceConnection? = null

    @Volatile private var serviceBinder: IBinder? = null
    private var lossCallback: (() -> Unit)? = null
    private val requestGeneration = AtomicInteger()
    private var deathRecipient: IBinder.DeathRecipient? = null

    override fun cachedGrant(): Boolean? = Shell.isAppGrantedRoot()

    fun connectedBinder(): IBinder? = serviceBinder?.takeIf { it.isBinderAlive }

    override fun authorizedShellAvailable(): Boolean = Shell.getCachedShell()?.isRoot == true

    override fun requestRoot(onResult: (RootRequestOutcome) -> Unit) {
        val generation = requestGeneration.incrementAndGet()
        Shell.EXECUTOR.execute {
            val outcome =
                try {
                    if (requestAuthorizedShell()) {
                        RootRequestOutcome.GRANTED
                    } else {
                        RootRequestOutcome.DENIED
                    }
                } catch (_: java.io.IOException) {
                    RootRequestOutcome.UNAVAILABLE
                } catch (_: RuntimeException) {
                    RootRequestOutcome.UNAVAILABLE
                }
            if (requestGeneration.get() == generation) {
                mainHandler.post {
                    if (requestGeneration.get() == generation) {
                        onResult(outcome)
                    }
                }
            }
        }
    }

    override fun bindRootService(
        onConnected: (processId: Int) -> Unit,
        onLost: () -> Unit,
    ) {
        mainHandler.post {
            if (connection != null) return@post
            lossCallback = onLost
            val newConnection = rootServiceConnection(onConnected, onLost)
            connection = newConnection
            try {
                // libsu removes connection entries after invoking callbacks. Always enqueue callbacks
                // so our unbind cannot re-enter its ArrayMap iterator during service death.
                RootService.bind(Intent(context, serviceClass), { mainHandler.post(it) }, newConnection)
            } catch (_: RuntimeException) {
                clearConnection()
                onLost()
                return@post
            }
            mainHandler.postDelayed(
                {
                    if (connection === newConnection && serviceBinder == null) {
                        clearConnection()
                        onLost()
                    }
                },
                ROOT_SERVICE_BIND_TIMEOUT_MS,
            )
        }
    }

    override fun disconnect() {
        requestGeneration.incrementAndGet()
        mainHandler.post {
            clearConnection()
        }
    }

    override fun execute(request: RootOperationRequest): RootOperationResult {
        val binder = serviceBinder ?: return RootOperationResult.Failed("ROOT_NOT_CONNECTED")
        return try {
            RootServiceCodec.transact(binder, request)
        } catch (_: Exception) {
            mainHandler.post {
                if (serviceBinder === binder) notifyLost()
            }
            RootOperationResult.Failed("ROOT_SERVICE_LOST")
        }
    }

    private fun rootServiceConnection(
        onConnected: (processId: Int) -> Unit,
        onLost: () -> Unit,
    ): ServiceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName,
                binder: IBinder,
            ) {
                if (connection !== this) {
                    RootService.unbind(this)
                    return
                }
                serviceBinder = binder
                val recipient =
                    IBinder.DeathRecipient {
                        mainHandler.post {
                            if (connection === this && serviceBinder === binder) notifyLost()
                        }
                    }
                deathRecipient = recipient
                try {
                    binder.linkToDeath(recipient, 0)
                    onConnected(readProcessId(binder))
                } catch (_: Exception) {
                    clearConnection()
                    onLost()
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                if (connection === this) notifyLost()
            }

            override fun onBindingDied(name: ComponentName) {
                if (connection === this) notifyLost()
            }

            override fun onNullBinding(name: ComponentName) {
                if (connection === this) notifyLost()
            }
        }

    private fun readProcessId(binder: IBinder): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(RootServiceProtocol.DESCRIPTOR)
            check(binder.transact(RootServiceProtocol.GET_PROCESS_ID, data, reply, 0))
            reply.readException()
            reply.readInt()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun notifyLost() {
        val callback = lossCallback
        clearConnection()
        callback?.invoke()
    }

    private fun clearConnection() {
        val oldConnection = connection
        try {
            deathRecipient?.let { serviceBinder?.unlinkToDeath(it, 0) }
        } catch (_: NoSuchElementException) {
            Unit
        }
        connection = null
        serviceBinder = null
        deathRecipient = null
        lossCallback = null
        if (oldConnection != null) {
            try {
                RootService.unbind(oldConnection)
            } catch (_: IllegalStateException) {
                Unit
            }
        }
    }

    private companion object {
        const val ROOT_SERVICE_BIND_TIMEOUT_MS = 10_000L

        @Synchronized
        private fun requestAuthorizedShell(): Boolean {
            // libsu caches the fallback sh after su fails. Only an explicit request retries su.
            val cached = Shell.getCachedShell()
            if (cached != null && !cached.isRoot) cached.close()
            return Shell.getShell().isRoot
        }
    }
}
