package com.hilex.provider.api

import com.hilex.core.model.ModelRequest
import com.hilex.provider.api.wire.WireRequest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Per exchange; [record] receives the final encoded projection, never infers server/model consumption. */
public class ToolDeliveryObservation(
    public val record: suspend (Int, Boolean, ModelRequest) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    public companion object Key : CoroutineContext.Key<ToolDeliveryObservation>
}

/** Only the final matching transport may mark this. Account refreshes run in the same coroutine. */
internal class BodyWriteReceipt(
    request: WireRequest,
) : AbstractCoroutineContextElement(Key) {
    private val method = request.method
    private val url = request.url

    @Volatile var written = false
        private set

    fun mark(actual: WireRequest) {
        if (actual.method == method && actual.url == url) written = true
    }

    companion object Key : CoroutineContext.Key<BodyWriteReceipt>
}
