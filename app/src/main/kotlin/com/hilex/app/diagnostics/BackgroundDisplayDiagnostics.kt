package com.hilex.app.diagnostics

import com.hilex.app.R
import java.util.UUID

internal const val DISPLAY_EVENT_PREFIX = "display.lifecycle."

internal object BackgroundDisplayDiagnostics {
    private val processInstance = UUID.randomUUID()
    private var sequence = 0L
    internal val labels =
        mapOf(
            "display.CREATING" to R.string.display_event_display_creating,
            "display.ACTIVE" to R.string.display_event_display_active,
            "display.RELEASED" to R.string.display_event_display_released,
            "display.CONNECTION_LOST" to R.string.display_event_display_connection_lost,
            "display.RELEASE_UNKNOWN" to R.string.display_event_display_release_unknown,
            "display.UNAVAILABLE" to R.string.display_event_display_unavailable,
            "display.UNKNOWN" to R.string.display_event_display_unknown,
            "owner_invalid.grant_missing" to R.string.display_event_owner_invalid_grant_missing,
            "owner_invalid.background_disabled" to R.string.display_event_owner_invalid_background_disabled,
            "owner_invalid.grant_changed" to R.string.display_event_owner_invalid_grant_changed,
            "owner_invalid.device_locked" to R.string.display_event_owner_invalid_device_locked,
            "preview.first_frame" to R.string.display_event_preview_first_frame,
            "preview.frames_unavailable" to R.string.background_preview_unavailable,
            "preview.frames_resumed" to R.string.display_event_preview_frames_resumed,
            "preview.host_attached" to R.string.display_event_preview_host_attached,
            "preview.host_detached" to R.string.display_event_preview_host_detached,
            "preview.user_hidden" to R.string.display_event_preview_user_hidden,
            "preview.user_reopened" to R.string.display_event_preview_user_reopened,
            "overlay_closed.screen_off" to R.string.display_event_overlay_closed_screen_off,
            "overlay_closed.user_closed" to R.string.display_event_overlay_closed_user_closed,
            "overlay_closed.window_detached" to R.string.display_event_overlay_closed_window_detached,
            "overlay_closed.eligibility_lost" to R.string.display_event_overlay_closed_eligibility_lost,
            "overlay_closed.display_inactive_or_replaced" to
                R.string.display_event_overlay_closed_display_inactive_or_replaced,
            "overlay_closed.host_closed" to R.string.display_event_overlay_closed_host_closed,
        )

    fun owner(generation: Long): String = "display-$processInstance-$generation"

    @Synchronized
    fun record(
        generation: Long,
        event: String,
    ) {
        if (event !in labels) return
        DiagnosticArchives.record(
            DiagnosticKind.LOG,
            "$DISPLAY_EVENT_PREFIX$event",
            "{}",
            owner(generation),
            System.currentTimeMillis(),
            ++sequence,
        )
    }
}
