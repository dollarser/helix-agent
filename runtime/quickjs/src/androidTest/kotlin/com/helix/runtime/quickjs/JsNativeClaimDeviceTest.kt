package com.helix.runtime.quickjs

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executor

class JsNativeClaimDeviceTest : QuickJsDeviceTestHost() {
    private val context = JsExecutionTestSupport.context
    private val client = JsExecutionClient(context)

    @Test
    fun competingClientsAndStaleRetirementLeaveWinnerUsable() {
        val owner = JsExecutionTestSupport.newExecutionId("owner")
        val other = JsExecutionTestSupport.newExecutionId("other")
        val output = File.createTempFile("native-claim", null, context.cacheDir)
        try {
            output.writeText("keep")
            val intercept =
                ClaimContext {
                    for (id in listOf(owner, other)) {
                        val params = JsExecuteParams(id, "return 2", outputFile = output, nativeAccess = true)
                        val loser = client.execute(params)
                        assertEquals(loser.detail, JsExecutionStatus.NATIVE_HOST_BUSY, loser.status)
                    }
                    assertFalse(client.retireNativeHost(other))
                    assertEquals("keep", output.readText())
                }
            val result = JsExecutionClient(intercept).execute(JsExecuteParams(owner, "return 42", nativeAccess = true))
            assertEquals(result.detail, JsExecutionStatus.SUCCESS, result.status)
            assertEquals("42", result.outputUtf8.decodeToString())
            assertEquals(1, intercept.claims)
            assertFalse(intercept.original.isBinderAlive)
        } finally {
            output.delete()
        }
    }

    @Test
    fun lostClaimReplyUnbindsWithoutSendingControlOrExecuting() {
        val owner = JsExecutionTestSupport.newExecutionId("ambiguous")
        val intercept = ClaimContext { throw RemoteException("lost native claim reply") }
        val result = JsExecutionClient(intercept).execute(JsExecuteParams(owner, "return 1", nativeAccess = true))
        assertEquals(JsExecutionStatus.UNKNOWN, result.status)
        assertEquals(1, intercept.claims)
        assertEquals(listOf(JsProtocol.CODE_CLAIM_NATIVE), intercept.transactions)
        assertEquals(1, intercept.unbinds)
    }

    /** Inject after the remote transaction returns, before the owning client can consume its reply. */
    private inner class ClaimContext(
        private val afterClaim: () -> Unit,
    ) : ContextWrapper(context) {
        private lateinit var wrapped: ServiceConnection
        lateinit var original: IBinder
        val transactions = mutableListOf<Int>()
        var claims = 0
        var unbinds = 0

        override fun bindService(
            service: Intent,
            flags: Int,
            executor: Executor,
            connection: ServiceConnection,
        ): Boolean {
            wrapped =
                object : ServiceConnection by connection {
                    override fun onServiceConnected(
                        name: ComponentName,
                        service: IBinder,
                    ) {
                        if (!::original.isInitialized) original = service
                        val proxy =
                            object : IBinder by service {
                                override fun transact(
                                    code: Int,
                                    data: Parcel,
                                    reply: Parcel?,
                                    flags: Int,
                                ): Boolean {
                                    transactions += code
                                    val delivered = service.transact(code, data, reply, flags)
                                    if (delivered && code == JsProtocol.CODE_CLAIM_NATIVE) {
                                        claims++
                                        afterClaim()
                                    }
                                    return delivered
                                }
                            }
                        connection.onServiceConnected(name, proxy)
                    }
                }
            return super.bindService(service, flags, executor, wrapped)
        }

        override fun unbindService(connection: ServiceConnection) {
            super.unbindService(wrapped)
            unbinds++
        }
    }
}
