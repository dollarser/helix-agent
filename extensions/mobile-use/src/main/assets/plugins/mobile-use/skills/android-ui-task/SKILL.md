---
name: android-ui-task
description: Operate authorized Android apps, recall relevant routes, and maintain reusable Markdown notes after verified tasks.
---
# Android UI task

Load applicable references with skills_read using the android-ui-task Skill selector from the current request; do not read every reference before starting.

Sessions using Mobile Use can read and maintain all workflow notes. Before acting, match Skills by app, entry point or shared steps. Reuse steps visible in chat or load a match with `skills_read`. Verify on screen. On miss or denial, explore the live UI within the grant.

1. Observe the authorized target on the selected display before input on each new objective. Keep its task position. If no usable window and the task needs the authorized app, launch once unless already dispatched. Discover unknown package names with mobile_apps(query="observed label"); a missing launcher entry is not proof of absence. Leave backend selection automatic. Never switch displays/backends to bypass refusal. This guide does not grant permission; Linux/PRoot is not Android ADB/root.
2. Use the latest observed `ref` or an exact `selector` for the intended node. On ambiguity inspect candidates and use row context or `within`. On STALE_REF or TARGET_CHANGED, observe again.
   Match the user's full filename and folder before opening a row.
3. Replace an editable field with `mobile_set_text` and verify its value. Use `mobile_type` to enter text at the current focus. Submission takes a separate `mobile_ime_action` on an eligible field or a click on the visible button. Use `mobile_scroll` to turn a page or find a named row with `until`.
4. Use `after="snapshot"` on supported actions when the next step needs fresh semantic state. Inspect the returned observation and its completeness. After launch, `mobile_wait` with `condition="present"` and `package` confirms the app window. Add a selector to check an expected control.
5. Read `dispatch`, `effect` and any `evidence` before acting again. A sent input can have an unknown effect. Inspect the actual record or page before reporting completion. Run dependent actions in order. Stop on takeover or cancellation and await manual replies without polling.
6. After verification, including post-answer review, edit a related note you read to add verified steps or success checks, or correct changed steps. Preserve the rest. Write distinct routes separately. Delete only verified obsolete notes.
7. Report only verified requested names, numbers and units. On both main and background displays, leave the current screen in place after verifying the result and reply in the conversation. Do not navigate or launch Helix just to finish.

## Read only the applicable detail

- references/workflow-memory.md: note lookup and maintenance.
- references/android-ui-reference.md: installs, files, records, selection, placeholders, scrolling, overlap, truncation and recovery.
- references/vision-and-gestures.md: screenshot mapping, direct screen coordinates, protected UI and video sampling.
- references/completion-and-display.md: completion, display ownership and launch transitions.
