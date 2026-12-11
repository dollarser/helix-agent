package com.hilex.app

import android.content.Context
import com.hilex.tools.android.AndroidSystemBridgeImpl
import com.hilex.tools.android.AndroidSystemTools
import com.hilex.tools.android.CalendarBridgeImpl
import com.hilex.tools.android.EgressPolicyProvider
import com.hilex.tools.android.HttpFetchBridgeImpl
import com.hilex.tools.android.HttpFetchTools
import com.hilex.tools.android.NotificationsBridgeImpl
import com.hilex.tools.android.NotificationsCalendarTools
import com.hilex.tools.framework.ToolRegistry

internal object AppAndroidTools {
    fun register(
        context: Context,
        toolRegistry: ToolRegistry,
        egressPolicy: EgressPolicyProvider,
        storage: com.hilex.core.storage.HelixStorage,
    ) {
        com.hilex.app.tool.DevicePageTool
            .register(toolRegistry)
        com.hilex.app.tool.DevicePermissionTool
            .register(toolRegistry, context.applicationContext)
        com.hilex.app.tool.DevicePermissionStatusTool
            .register(toolRegistry, context.applicationContext)
        // HXA-064+: Android URI/settings + clipboard/share tools.
        // The production port (AndroidSystemBridgeImpl) is Context-backed: it builds the real
        // Intent / ClipboardManager calls and gates clipboard read/write on visible-foreground.
        // External actions use the ordinary dispatcher/policy path; opening Settings never toggles it itself.
        AndroidSystemTools.registerAll(
            toolRegistry,
            AndroidSystemBridgeImpl(context, navigation = com.hilex.app.automation.AutomationModule.Navigation::route),
        )
        // HXA-065: the device_notifications_query / device_prepare_calendar_event / device_create_calendar_event tools.
        // The production ports are Context-backed: NotificationsBridgeImpl reads the live snapshot
        // held by the (manifest-declared) NotificationListenerService and gates the whole query on the
        // user enabling "Notification access"; CalendarBridgeImpl holds in-memory drafts (prepare
        // never writes) and writes the held draft to the Calendar Provider on commit, gated on
        // WRITE_CALENDAR. Both return a stable 'permission-missing' (never a fake success) when the
        // permission is off (doc 09 §11 / overview.md §11).
        NotificationsCalendarTools.registerAll(
            toolRegistry,
            NotificationsBridgeImpl(context),
            CalendarBridgeImpl(context),
        )
        com.hilex.app.knowledge.KnowledgeReadTools.register(
            toolRegistry,
            com.hilex.app.knowledge.KnowledgeToolBackend(
                storage.sessionHistory,
                storage.sessionInputs::get,
                (context.applicationContext as HelixApplication).knowledge.agentAccess,
                { storage.turns.resolve(it).clientRequestId },
            ),
        )
        val reminders = (context.applicationContext as HelixApplication).reminders
        com.hilex.app.reminder.DeviceReminderTools.register(
            toolRegistry,
            object : com.hilex.app.reminder.DeviceReminderTools.Backend {
                override suspend fun list() = reminders.list()

                override suspend fun save(reminder: com.hilex.core.storage.reminder.LocalReminder) =
                    requireNotNull(reminders.get(reminders.save(reminder)))

                override suspend fun cancel(id: String) = reminders.cancelById(id)
            },
        )
        // HXA-066: the http_fetch tool — a bounded GET/HEAD over the raw-socket transport
        // (HttpFetchBridgeImpl) that enforces the connection-time SSRF / URL-Policy: it resolves
        // every A/AAAA/IPv4-mapped candidate, connects only to the verified set, revalidates the
        // actual peer, keeps the original hostname for TLS Host/SNI/cert, and re-runs the whole
        // origin/DNS/IP/scope decision on every redirect hop. The egress decision (current
        // SafetyProfile + the user's pre-created exact LAN/loopback scopes) is read from the APP's
        // profileStore and explicit user-created scopes, NEVER the model. Scopes are reread
        // at every connection/redirect; Advanced alone never creates one.
        HttpFetchTools.registerAll(
            toolRegistry,
            HttpFetchBridgeImpl(
                egressPolicy,
            ),
        )
        com.hilex.tools.android.WebSearchTool.register(
            toolRegistry,
            egressPolicy,
            com.hilex.app.search.WebSearchSettings
                .create(context, storage.secrets),
        )
        com.hilex.tools.android.WebFetchTool
            .register(toolRegistry, egressPolicy)
    }
}
