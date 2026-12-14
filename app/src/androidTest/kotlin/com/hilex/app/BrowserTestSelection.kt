package com.hilex.app

/** Opt in only for sessions whose task uses browser automation. */
internal fun AppContainer.selectBrowserForTest(session: String) {
    val browser = pluginService.list().single { it.native?.pluginId == "browser" }
    pluginService.selectFromUser(session, browser.id, true)
}
