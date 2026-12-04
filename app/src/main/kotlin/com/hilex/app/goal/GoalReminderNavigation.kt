package com.hilex.app.goal

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.NavHostController
import com.hilex.app.ShellDestination
import com.hilex.feature.conversation.application.ChatService

/** Decode only a well-formed Goal route. Stored bindings determine the actual session. */
internal fun goalReminderId(intent: Intent?): String? {
    val uri = intent?.data ?: return null
    val id = uri.pathSegments.singleOrNull()
    return id?.takeIf {
        uri.scheme == "helix" && uri.authority == "goal" &&
            it.isNotBlank() && it == intent.getStringExtra(GoalReminderPayload.KEY_GOAL_ID)
    }
}

@Composable
@Suppress("FunctionName")
internal fun GoalReminderNavigation(
    service: ChatService,
    navController: NavHostController,
    departure: com.hilex.app.ui.NavigationDeparture,
) {
    val reminderGoal by service.reminderGoal.collectAsState()
    com.hilex.app.ui.RequestedPageNavigation(
        reminderGoal,
        ShellDestination.Sessions.route,
        navController,
        departure,
    )
}
