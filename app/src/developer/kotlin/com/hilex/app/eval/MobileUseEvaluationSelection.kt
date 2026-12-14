package com.hilex.app.eval

import com.hilex.app.HelixApplication
import com.hilex.app.internal.PrefsLineStore
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore

/** Explicit developer evaluation setup; restores global configuration and only its owned selections. */
class MobileUseEvaluationSelection(
    app: HelixApplication,
) : AutoCloseable {
    private val catalog = app.appContainer.pluginService.catalog
    private val record =
        app.appContainer.pluginService
            .list()
            .single { it.native?.pluginId == "mobile-use" }
    private val lines = PrefsLineStore(app, "helix-mobile-use", synchronous = true)
    private val original = lines.lines(MobileUseGrantStore.CONFIG_KEY)
    private val originalExecution = lines.lines(MobileUseGrantStore.EXECUTION_KEY)
    private val selected = mutableSetOf<String>()
    private val config =
        MobileUseGrantStore(lines::lines, lines::setLines, { session -> catalog.selectionId(session, "mobile-use") })

    fun select(
        session: String,
        packages: Set<String>,
        wholePhone: Boolean,
    ): Boolean {
        val prepared = config.configureGlobal(packages, wholePhone)
        if (record.id !in catalog.selected(session)) selected.add(session)
        catalog.select(session, record.id, true)
        val grant = checkNotNull(config.find(session)) { "Mobile Use is not selected for the evaluation session" }
        check(
            grant.scope.allApplications == wholePhone &&
                grant.scope.allowedPackages == prepared.scope.allowedPackages,
        )
        check(grant.shareScreens && grant.backgroundDisplay == prepared.backgroundDisplay)
        return true
    }

    fun useMainDisplay() = config.configureExecution(background = false, allowMoveFromMain = false)

    override fun close() {
        selected.forEach { catalog.select(it, record.id, false) }
        lines.setLines(MobileUseGrantStore.CONFIG_KEY, original)
        lines.setLines(MobileUseGrantStore.EXECUTION_KEY, originalExecution)
    }
}
