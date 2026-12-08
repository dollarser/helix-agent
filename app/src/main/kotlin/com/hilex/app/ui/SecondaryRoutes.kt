package com.hilex.app.ui

import androidx.annotation.StringRes
import com.hilex.app.R
import com.hilex.feature.conversation.R as ConversationR

internal const val SETUP_READINESS_ROUTE = "setup/readiness"
internal const val SETUP_CAPABILITIES_ROUTE = "setup/capabilities"
internal const val CONVERSATION_HISTORY_ROUTE = "conversation/history"
internal const val CONVERSATION_SEARCH_ROUTE = "conversation/search"
internal const val CONVERSATION_SETTINGS_ROUTE = "conversation/settings"
internal const val CONVERSATION_SCHEDULE_ROUTE = "conversation/schedule/{sessionId}"

internal const val EXPERTS_ROUTE = "extensions/experts"
internal const val SETTINGS_DEFAULTS_ROUTE = "settings/defaults"
internal const val SETTINGS_PERMISSIONS_ROUTE = "settings/permissions"
internal const val SETTINGS_SYSTEM_PERMISSIONS_ROUTE = "settings/system-permissions"
internal const val SETTINGS_STORAGE_ROUTE = "settings/storage"
internal const val SETTINGS_AUDIT_ROUTE = "settings/audit"

internal fun conversationScheduleRoute(sessionId: String): String =
    "conversation/schedule/${android.net.Uri.encode(sessionId)}"

internal val conversationListRoutes =
    listOf(CONVERSATION_HISTORY_ROUTE, CONVERSATION_SEARCH_ROUTE)

internal fun isConversationHistoryRoute(route: String): Boolean = route in conversationListRoutes

private val secondaryTitles =
    mapOf(
        MOBILE_USE_SETTINGS_ROUTE to R.string.mobile_use_session_title,
        "file-location" to R.string.nav_files,
        CONVERSATION_HISTORY_ROUTE to R.string.conversation_history_title,
        CONVERSATION_SEARCH_ROUTE to R.string.conversation_search_title,
        CONVERSATION_SCHEDULE_ROUTE to R.string.scheduled_new,
        CONVERSATION_SETTINGS_ROUTE to ConversationR.string.session_settings_title,
        SETUP_READINESS_ROUTE to R.string.nav_readiness,
        SETUP_CAPABILITIES_ROUTE to R.string.nav_capabilities,
        EXPERTS_ROUTE to R.string.expert_library,
        SETTINGS_DEFAULTS_ROUTE to R.string.settings_defaults_title,
        SETTINGS_PERMISSIONS_ROUTE to R.string.settings_permissions_safety_title,
        SETTINGS_SYSTEM_PERMISSIONS_ROUTE to R.string.settings_system_permissions_title,
        SETTINGS_STORAGE_ROUTE to R.string.settings_storage_title,
        SETTINGS_AUDIT_ROUTE to R.string.settings_diagnostics_title,
    )

@StringRes
internal fun secondaryRouteTitle(route: String): Int? = secondaryTitles[route]
