package com.hilex.app.session

import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticKind
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.SessionCreationGrantEntity
import com.hilex.core.storage.entity.SessionCreationReceiptEntity
import com.hilex.core.storage.repository.SessionHistoryCaller
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class RoomSessionCreationStore(
    private val storage: HelixStorage,
) : SessionCreationService.Store {
    override fun <T> transaction(action: () -> T): T {
        var value: T? = null
        storage.withTransaction { value = action() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    override fun validateCaller(caller: SessionHistoryCaller) {
        storage.sessionHistory.caller(caller)
    }

    override fun grant(source: String) = storage.sessionCreation.grant(source)

    override fun saveGrant(grant: SessionCreationGrantEntity) = storage.sessionCreation.saveGrant(grant)

    override fun receipt(
        source: String,
        key: String,
    ) = storage.sessionCreation.receipt(source, key)

    override fun insert(receipt: SessionCreationReceiptEntity) = storage.sessionCreation.insert(receipt)

    override fun auditGrant(
        source: String,
        allowed: Boolean,
        revision: Long,
        at: Long,
    ) {
        DiagnosticArchives.record(
            DiagnosticKind.NORMAL,
            "session.creation_grant",
            buildJsonObject {
                put("actor", "user")
                put("allowed", allowed)
                put("revision", revision)
            }.toString(),
            observedAt = at,
            context = DiagnosticContext(sessionId = source),
        )
    }
}
