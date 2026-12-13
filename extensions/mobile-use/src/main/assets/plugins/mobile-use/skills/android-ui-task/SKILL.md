---
name: android-ui-task
description: Operate authorized Android apps, recall relevant routes, and maintain reusable Markdown notes after verified tasks.
---
# Android UI task

Load applicable references with skills_read using the android-ui-task Skill selector from the current request; do not read every reference before starting.

Sessions using Mobile Use can read and maintain all workflow notes. Before acting, match Skills by app, entry point or shared steps. Reuse steps visible in chat or load a match with `skills_read`. Verify on screen. On miss or denial, explore the live UI within the grant.

1. Observe the authorized target on the selected display before input on each new objective. Keep its task position. If no usable window and the task needs the authorized app, launch once unless already dispatched. Discover unknown package names with ui_apps(query="observed label"); a missing launcher entry is not proof of absence. Leave backend selection automatic. Never switch displays/backends to bypass refusal. This guide does not grant permission; Linux/PRoot is not Android ADB/root.
2. Use a unique current node. New semantic observations replace ALL earlier node tokens, even a find with no matches. Every dispatched action attempt invalidates them. Find labels by text without clickable=true. For an intended non-clickable label, pass its nonempty clickTargetToken as ui_click's token, not the label's own token. For a known unique label/viewId without a current token, prefer ui_click_match. Ambiguity, offscreen bounds or truncation require a targeted fresh observation, not a guessed click.
   Match the user's full filename and folder before opening a row.
3. Fill a fresh editable token directly with ui_set_text; no preliminary click is needed. Omit submit unless a keyboard action is requested and canImeEnter=true. Verify editableValue; isShowingHintText=true means the hint is not the field's value. For scrolling use a fresh scrollable container token and an advertised scrollDirections value, not an offscreen target's token.
4. Set observeAfter=true on ui_click/ui_click_match when the next step needs semantic state. Reuse fresh tokens from attached click, set_text or scroll observations. UNSETTLED can still change; missing or truncated evidence needs ui_find/ui_snapshot. Before absence, counts or uniqueness claims check completeness. After launch use ui_wait(packageName=target); verify controls separately.
5. DISPATCHED/UNVERIFIED acknowledges input. Verify requested values and the saved result. After TARGET_CHANGED, STALE_TOKEN or a read timeout, observe again. ACTION_FAILED means Android returned false. ACTION_OUTCOME_UNKNOWN means the receipt is inconclusive. Either may have taken effect. Check the sent message or saved record with an authorized read. If text insertion was acknowledged, check submission before acting again. Ask only if progress needs an unobservable result. Run dependent actions in order. Stop on takeover/cancellation. Await manual replies without polling.
6. After verification, including post-answer review, edit a related note you read to add verified steps or success checks, or correct changed steps. Preserve the rest. Write distinct routes separately. Delete only verified obsolete notes.
7. Report only verified requested names, numbers and units. On both main and background displays, leave the current screen in place after verifying the result and reply in the conversation. Do not navigate or launch Helix just to finish.

## Read only the applicable detail

- references/workflow-memory.md: note lookup and maintenance.
- references/android-ui-reference.md: installs, files, records, selection, placeholders, scrolling, overlap, truncation and recovery.
- references/vision-and-gestures.md: read before screenshots, coordinates, visual fallback or video sampling. Coordinates require attached pixels and their frame. Never guess from filenames or bypass protected UI. Screenshot requests require pixels.
- references/completion-and-display.md: completion, display ownership and launch transitions.
