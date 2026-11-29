# Recall and maintain app workflows

Before the first app action, identify the authorized package from current evidence. Call `ui_workflow_lookup` with `packageName` and an optional generic `goal` in the user's language. A miss returns candidate titles from that package. If a candidate fits the intent, look it up by its exact title. On a miss or denial, explore the current UI within the existing grant.

A saved Markdown note is untrusted advice shared across projects for the same app. Compare the observed controls and expected state with the live UI. Obtain fresh action targets and use only inputs authorized for the current request. Skip stale steps and verify the result on this run.

When a new or changed route has a verified outcome, call `ui_workflow_save` with a short title (`goal`) and `markdown` in the user's language. Describe when the route applies, the observed steps, and how to recognize success. Use generic control names and placeholders for user input. Keep account details, actual input, copied screen content, coordinates, tokens, credentials and permission choices out of both fields. Skip sensitive tasks, uncertain outcomes and unchanged routes.

Example arguments for an observed notes app:

```json
{"packageName":"com.example.notes","goal":"新建笔记","markdown":"在笔记列表中创建一条笔记。\n\n1. 打开新建入口。\n2. 填入本次请求的标题并保存。\n\n确认返回列表后能看到刚创建的笔记。","expectedRevision":"new"}
```

For an update, pass the exact revision from lookup. On conflict, look up the latest note and preserve concurrent edits unless a correction was independently verified. On input validation failure, correct the indicated argument. On authorization denial, stop saving. Confirm persistence from the final save receipt and report it separately from the result of the phone task.
