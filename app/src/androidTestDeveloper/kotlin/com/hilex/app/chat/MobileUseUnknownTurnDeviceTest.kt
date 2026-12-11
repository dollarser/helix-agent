package com.hilex.app.chat

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.eval.MobileUseEvaluationSelection
import com.hilex.app.eval.OwnedAccessibilityBackend

class MobileUseUnknownTurnDeviceTest : MobileUseUnknownTurnContract() {
    override suspend fun withMobileUse(
        session: String,
        block: suspend () -> Unit,
    ) {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val service = app.appContainer.pluginService
        val record = service.list().single { it.native?.pluginId == "mobile-use" }
        OwnedAccessibilityBackend(app).use { backend ->
            backend.connectAccessibilityOnly()
            try {
                service.setEnabled(record.id, true)
                MobileUseEvaluationSelection(app).use { selection ->
                    selection.useMainDisplay()
                    check(selection.select(session, setOf(app.packageName), wholePhone = false))
                    check(service.catalog.selectionId(session, "mobile-use") != null)
                    block()
                }
            } finally {
                if (!record.enabled) service.setEnabled(record.id, false)
            }
        }
    }
}
