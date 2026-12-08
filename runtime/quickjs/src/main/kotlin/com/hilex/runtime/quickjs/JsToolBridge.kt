@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER") // Same pinned channel as JsNativeHost.

package com.hilex.runtime.quickjs

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import app.cash.zipline.QuickJs
import app.cash.zipline.internal.bridge.CallChannel
import com.hilex.tools.framework.HostToolBridge

/** Per-execution callback, never a permanent native bridge or a source of task authority. */
internal object JsToolBridge {
    private const val DESCRIPTOR = "com.hilex.quickjs.tasktools"
    private const val CALL = IBinder.FIRST_CALL_TRANSACTION
    private const val MAX_BYTES = 256 * 1024
    private const val PREFIX = "helix-tool:"

    private const val UNAVAILABLE =
        """{"status":"REFUSED","code":"HOST_TOOL_BRIDGE_UNAVAILABLE","sideEffectFree":true,""" +
            """"detail":"Requires script tool delegation in Settings → Permissions & safety """ +
            """and the original active task."}"""

    fun hostBinder(host: HostToolBridge): IBinder =
        object : Binder() {
            override fun onTransact(
                code: Int,
                data: Parcel,
                reply: Parcel?,
                flags: Int,
            ): Boolean {
                if (code != CALL || reply == null) return super.onTransact(code, data, reply, flags)
                data.enforceInterface(DESCRIPTOR)
                val result =
                    if (host.acceptsPeer(getCallingPid(), getCallingUid())) {
                        require(data.dataAvail() <= MAX_BYTES * 2 + 16) { "BRIDGE_REQUEST_TOO_LARGE" }
                        val body = requireNotNull(data.readString())
                        require(body.toByteArray(Charsets.UTF_8).size <= MAX_BYTES && data.dataAvail() == 0)
                        host.request(body)
                    } else {
                        UNAVAILABLE
                    }
                reply.writeNoException()
                reply.writeString(result)
                return true
            }
        }

    private const val ASYNC = "helix-tool-async:"

    private const val TAKE = "helix-tool-delivery"
    private const val TOO_LARGE =
        """{"status":"REFUSED","code":"BRIDGE_REQUEST_TOO_LARGE","sideEffectFree":true,""" +
            """"detail":"Request exceeds 256 KiB including JSON. Send smaller chunks."}"""

    fun isRequest(text: String): Boolean = text.startsWith(PREFIX) || text.startsWith(ASYNC) || text == TAKE

    private fun transact(
        peer: IBinder,
        body: String,
    ): String {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeString(body)
            check(peer.transact(CALL, data, reply, 0)) { "BRIDGE_DISCONNECTED_RESULT_UNKNOWN" }
            reply.readException()
            return requireNotNull(reply.readString())
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    class Session(
        private val peer: IBinder?,
    ) : AutoCloseable {
        private val calls = JsAsyncToolCalls { body -> transact(requireNotNull(peer), body) }

        private var delivery: JsAsyncToolCalls.Delivery? = null

        val hasPending: Boolean get() = calls.hasPending

        fun request(text: String): String {
            require(isRequest(text))
            if (text == TAKE) {
                return delivery?.let { current ->
                    delivery = null
                    "[${current.ticket},${current.reply}]"
                } ?: "null"
            }
            return submit(text, if (text.startsWith(PREFIX)) PREFIX else ASYNC)
        }

        private fun submit(
            text: String,
            prefix: String,
        ): String {
            if (text.length - prefix.length > MAX_BYTES) return TOO_LARGE
            val body = text.substring(prefix.length)
            return when {
                body.toByteArray(Charsets.UTF_8).size > MAX_BYTES -> TOO_LARGE
                peer == null -> UNAVAILABLE
                prefix == PREFIX -> transact(peer, body)
                else -> calls.submit(body).toString()
            }
        }

        fun install(
            js: QuickJs,
            ownsChannel: Boolean,
        ) {
            if (peer == null) {
                js.evaluate(
                    "globalThis.helix = Object.freeze({call() {return $UNAVAILABLE;}," +
                        "async callAsync() {return $UNAVAILABLE;}});",
                    "helix-task-tools.js",
                )
                return
            }
            if (ownsChannel) {
                js.initOutboundChannel(
                    object : CallChannel {
                        override fun call(callJson: String): String = request(callJson)

                        override fun disconnect(instanceName: String): Boolean = false
                    },
                )
            }
            js.evaluate(BOOTSTRAP, "helix-task-tools.js")
        }

        fun deliverNext(
            js: QuickJs,
            waitMillis: Long,
        ): Boolean {
            delivery = calls.next(waitMillis) ?: return false
            try {
                js.evaluate("__helixDeliverTool();", "helix-tool-delivery.js")
            } finally {
                delivery = null
            }
            return true
        }

        override fun close() = calls.close()
    }

    private val BOOTSTRAP =
        """
        globalThis.helix = (() => {
          let sequence = 0;
          const bridge = app_cash_zipline_outboundChannel;
          const rpc = frame => JSON.parse(bridge.call('helix-tool:' + JSON.stringify(frame)));
          const makeFrame = (tool,args) => ({id:'js_' + (++sequence),tool,args});
          function received(reply) {
            if (reply.receipt) { rpc({received:reply.receipt}); delete reply.receipt; }
            return reply;
          }
          const waiting = [];
          const active = new Map();
          function start() {
            while (waiting.length && active.size < ${JsAsyncToolCalls.CAPACITY}) {
              const item = waiting.shift();
              try {
                const ticket = JSON.parse(bridge.call('helix-tool-async:' + item.body));
                if (typeof ticket === 'object') { item.resolve(ticket); continue; }
                if (!ticket) throw Error('BRIDGE_BUSY');
                active.set(ticket,item);
              } catch (error) { item.reject(error); }
            }
          }
          Object.defineProperty(globalThis,'__helixDeliverTool',{value() {
            const message = JSON.parse(bridge.call('helix-tool-delivery'));
            if (!message) return;
            const [ticket,body] = message;
            const item = active.get(ticket);
            if (!item) return;
            active.delete(ticket);
            try {
              if (body === null) throw Error('BRIDGE_DISCONNECTED_RESULT_UNKNOWN');
              item.resolve(received(body));
            } catch (error) { item.reject(error); }
            start();
          }});
          return Object.freeze({
            call(tool,args={}) { return received(rpc(makeFrame(tool,args))); },
            callAsync(tool,args={}) {
              return new Promise((resolve,reject) => {
                waiting.push({body:JSON.stringify(makeFrame(tool,args)),resolve,reject});
                start();
              });
            }
          });
        })();
        """.trimIndent()
}
