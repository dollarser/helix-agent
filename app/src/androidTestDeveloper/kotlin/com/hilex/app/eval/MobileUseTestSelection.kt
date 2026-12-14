package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.core.model.SessionPermissionMode
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter

private val evaluations = mutableMapOf<String, MobileUseEvaluationSelection>()

internal fun selectMobileUseForTest(
    session: String,
    packages: Set<String>,
    wholePhone: Boolean,
): Boolean =
    evaluations
        .getOrPut(session) { MobileUseEvaluationSelection(ApplicationProvider.getApplicationContext()) }
        .select(session, packages, wholePhone)

internal fun deselectMobileUseForTest(session: String) {
    evaluations.remove(session)?.close()
}

internal fun requireWholePhoneForMobileModel(session: String) {
    val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    val mode =
        app.appContainer.storage.sessionPermissionConfigs
            .forSession(session)
            ?.mode
    check(mode == SessionPermissionMode.FULL_ACCESS) {
        "Mobile Use fixture is not ready: selected session lacks Full Access"
    }
    val center = AutomationPermissionCenter(app)
    check(center.conversationGrant(session)?.scope?.allApplications == true) {
        "Mobile Use fixture is not ready: selected session lacks Whole phone access"
    }
}
