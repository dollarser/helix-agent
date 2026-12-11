package com.hilex.app

import androidx.annotation.StringRes
import com.hilex.feature.conversation.R as ConversationR

/**
 * Shell destinations. The session-scoped Git route is reached from conversation actions, not
 * the global drawer. Secondary setup/settings pages have their own routes. [route] is the stable,
 * locale-independent navigation key. The UI resolves [titleRes] in the active app language.
 */
enum class ShellDestination(
    val route: String,
    @StringRes val titleRes: Int,
) {
    Sessions(
        route = "sessions",
        titleRes = R.string.nav_sessions,
    ),
    Knowledge(
        route = "knowledge",
        titleRes = R.string.nav_knowledge,
    ),
    Reminders(
        route = "reminders",
        titleRes = R.string.reminder_title,
    ),
    Tasks(
        route = "tasks",
        titleRes = R.string.nav_tasks,
    ),
    Artifacts(
        route = "artifacts",
        titleRes = R.string.nav_artifacts,
    ),
    Git(
        route = "git",
        titleRes = ConversationR.string.nav_git,
    ),
    Files(
        route = "files",
        titleRes = R.string.nav_files,
    ),
    Browser(
        route = "browser",
        titleRes = R.string.nav_browser,
    ),
    Models(
        route = "models",
        titleRes = R.string.nav_models,
    ),
    Extensions(
        route = "extensions",
        titleRes = R.string.nav_extensions,
    ),
    Setup(
        route = "setup",
        titleRes = R.string.nav_setup,
    ),
    Settings(
        route = "settings",
        titleRes = R.string.settings_general_title,
    ),
    Terminal(
        route = "terminal",
        titleRes = R.string.nav_terminal,
    ),
}
