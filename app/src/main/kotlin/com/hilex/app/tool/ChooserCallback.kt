package com.hilex.app.tool

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.chooser.ChooserResult
import androidx.core.content.IntentCompat
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ChooserReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        ChooserCallback.receive(intent)
    }
}

/** A process restart drops the waiter. A late broadcast must never launch or settle a new call. */
internal class ChooserCallback private constructor(
    private val key: String,
    private val pending: PendingIntent,
) : AutoCloseable {
    private val result = ArrayBlockingQueue<Intent>(1)
    val sender get() = pending.intentSender

    fun await(call: ExecutableToolCall): ToolExecutorResult {
        while (!call.cancel.isCancelled() && Instant.now().isBefore(call.deadline)) {
            val reply =
                try {
                    result.poll(50, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            if (reply != null) return receipt(reply)
        }
        val detail = "Chooser launched. Selection unknown. Check before retrying."
        return if (Instant.now().isBefore(call.deadline)) {
            ToolExecutorResult.CancelledWithEffectTruth(detail, false, true)
        } else {
            ToolExecutorResult.TimedOutWithEffectTruth(detail, false, true)
        }
    }

    override fun close() {
        waiting.remove(key, this)
        pending.cancel()
    }

    companion object {
        private val waiting = ConcurrentHashMap<String, ChooserCallback>()

        fun open(context: Context): ChooserCallback {
            val key = UUID.randomUUID().toString()
            val intent = Intent(context, ChooserReceiver::class.java).setAction(key)
            // The system fills in the selection extras. Pin both the receiver and the unique action.
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_ONE_SHOT or mutable)
            return ChooserCallback(key, pending).also { waiting[key] = it }
        }

        fun receive(intent: Intent) {
            intent.action?.let { waiting.remove(it)?.result?.offer(intent) }
        }

        private fun receipt(intent: Intent): ToolExecutorResult.Completed {
            var component =
                IntentCompat.getParcelableExtra(
                    intent,
                    Intent.EXTRA_CHOSEN_COMPONENT,
                    ComponentName::class.java,
                )
            var status = if (component == null) "unknown-action" else "selected"
            if (Build.VERSION.SDK_INT >= 35) {
                intent.getParcelableExtra(Intent.EXTRA_CHOOSER_RESULT, ChooserResult::class.java)?.let {
                    status =
                        when (it.type) {
                            ChooserResult.CHOOSER_RESULT_COPY -> "copied"
                            ChooserResult.CHOOSER_RESULT_EDIT -> "edited"
                            ChooserResult.CHOOSER_RESULT_SELECTED_COMPONENT -> "selected"
                            else -> "unknown-action"
                        }
                    component = it.selectedComponent ?: component
                }
            }
            return ToolExecutorResult.Completed(
                buildJsonObject {
                    put("status", JsonPrimitive(status))
                    put("dispatch", JsonPrimitive("sent"))
                    if (status == "selected") component?.flattenToString()?.let { put("component", JsonPrimitive(it)) }
                },
            )
        }
    }
}
