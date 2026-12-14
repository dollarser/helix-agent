# Task completion and display ownership

On both main and background displays, leave the current screen in place after verifying the result and reply in the conversation. Do not navigate or launch Helix just to finish.

After a dispatched launch, the first observation may still show the previous app. Use a fresh mobile_screen(view=summary) observation for the target package or a bounded mobile_wait for an expected control. If the transition remains unconfirmed, report the observation without repeating the launch.

Report the verified task result. When maintaining a route, follow references/workflow-memory.md and distinguish the file operation’s outcome from the phone task. Leave a pending manual step visible and await the user. Stop on takeover or cancellation.

## User-selected execution display

The user selects main or background display in Mobile Use settings. In background mode, mobile_launch,
mobile_screen/mobile_find/mobile_click, text/scroll, screenshot and gesture all use the owned display
of the original conversation/Turn. mobile_screen(view=summary) reports the configured executionDisplay when known. An observed frame also supplies displayId and independentFocus.
An independent focus report comes from actual display flags, not merely the Android version.
Older systems/OEMs may share focus; Android 12 is the minimum for this shell backend. Shizuku manages
shell startup/pairing and its authorization; capability discovery never creates trust or grants it.
A disconnected or unsupported background display never falls back to the main display. Missing
background nodes are not permission to inspect or operate the main screen. An app can refuse the
secondary display or open another screen on the main display: observe the owned display and report
that concrete condition. Do not chase it onto the main screen automatically.

MAIN_DISPLAY_IN_USE means launch was refused before input because the app is visible on the main
screen and the user has not enabled moving it. The user can explicitly enable that choice in display
settings. This is the same installed app and account, not an isolated clone. Releasing the display
removes that display; Android may move its existing tasks to the main display. Helix attempts to
preserve task identity and restore the previous main-screen focus, but retention can remain
unconfirmed. Release does not roll back external effects or delete app data. Display identity
and task ownership cannot be transferred by copying a screenshot or node ref. Re-observe after display
replacement. Authentication, secure surfaces and lock-screen protections remain in force.
