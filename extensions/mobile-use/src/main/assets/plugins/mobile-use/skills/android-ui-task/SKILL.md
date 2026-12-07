---
name: android-ui-task
description: Operate authorized Android apps, recall relevant routes, and maintain reusable Markdown notes after verified tasks.
---
# Android UI task

Load applicable references with skills_read_resource using the android-ui-task Skill selector from the current request; do not read every reference before starting.

Before the first app action, identify the authorized package, list its experience directory and read matching Markdown. Verify the route on the live screen. See references/workflow-memory.md.

1. Observe the authorized target on the selected display first; preserve its current task position. Launch only if it is not already open. Discover unknown package names with ui_apps(query="observed label"); a missing launcher entry is not proof of absence. Leave backend selection automatic. Never switch displays/backends to bypass refusal. This guide does not grant permission; Linux/PRoot is not Android ADB/root.
2. Use a unique current node. New semantic observations replace ALL earlier node tokens, even a find with no matches. Every dispatched action attempt invalidates them. Find labels by text without clickable=true. For an intended non-clickable label, pass its nonempty clickTargetToken as ui_click's token, not the label's own token. For a known unique label/viewId without a current token, prefer ui_click_match. Ambiguity, offscreen bounds or truncation require a targeted fresh observation, not a guessed click.
3. Fill a fresh editable token directly with ui_set_text; no preliminary click is needed. Omit submit unless a keyboard action is requested and canImeEnter=true. Verify editableValue; isShowingHintText=true means the hint is not the field's value. For scrolling use a fresh scrollable container token and an advertised scrollDirections value, not an offscreen target's token.
4. Set observeAfter=true on ui_click/ui_click_match when the next step needs semantic state. Read attached observations from clicks, set_text or scroll and reuse their fresh tokens instead of a redundant snapshot. UNSETTLED can still change; missing or truncated evidence needs ui_find/ui_snapshot. Before absence, counts or uniqueness claims check completeness. For loading, use bounded ui_wait for the expected state; include the known packageName when the result must come from that app.
5. DISPATCHED/UNVERIFIED is input acknowledgement, not task success. Verify the actual requested values and persisted result before finishing. TARGET_CHANGED/STALE_TOKEN require fresh state. After a read timeout, observe again. For uncertain actions, including ACTION_FAILED/ACTION_OUTCOME_UNKNOWN, check the sent message, saved record or other expected result before retrying. Ask the user only if progress depends on an unobservable result. Dependent actions are sequential, never concurrent. Stop on takeover/cancellation; await a requested manual reply instead of polling or ending with a promise to act.
6. After verifying the outcome, create a note for a reusable new route, edit changed steps, or delete a confirmed obsolete note. Skip unchanged routes. Use the same file tools when maintaining experience after the answer.
7. Report only verified requested names, numbers and units. On both main and background displays, leave the current screen in place after verifying the result and reply in the conversation. Do not navigate or launch Helix just to finish.

## Read only the applicable detail

- references/android-ui-reference.md: installation/removal, saving or renaming files, creating records, selection, placeholders, scrolling, overlap, truncation and recovery.
- references/vision-and-gestures.md: before screenshot/coordinate gestures, missing-node visual fallback, or video/sampled observations. Coordinates require actual attached pixels and that screenshot's returned frame; never guess from a filename or switch backend to bypass protected UI. A requested screenshot requires pixels, not just node text.
- references/completion-and-display.md: for completion on either display, display ownership and launch transitions.
