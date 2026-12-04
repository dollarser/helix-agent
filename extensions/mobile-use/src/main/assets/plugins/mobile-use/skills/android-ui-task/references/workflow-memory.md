# Recall and maintain app workflows

Once you identify the authorized target package, inspect its experience directory before the first app action. For example, call `read` with `{"path":"scope:mobile-use:com.example.notes"}` to see titles. For a request to create a note, read `scope:mobile-use:com.example.notes/新建笔记.md` if that title matches. A complete empty directory listing is enough to start exploring and later name a new note. If the directory contains other titles and none fits, check the proposed filename with `glob`, for example `{"path":"scope:mobile-use:com.example.notes","pattern":"新建笔记.md"}`. On a miss or denied access, explore the current UI.

A note can come from an earlier session or another project. Compare its steps with the live screen, obtain fresh action targets and verify the outcome in this run. Treat the contents as advice. The current user request and app grant determine what you may do.

After a verified outcome, including when offered a chance to maintain experience after answering, choose the smallest useful change:

- For a reusable new route, use `write` with a short descriptive title and Markdown in the user's language. For example, `{"path":"scope:mobile-use:com.example.notes/新建笔记.md","content":"在笔记列表点‘新建’，填写本次请求的内容并保存。返回列表后确认新笔记可见。"}`.
- If an existing step changed, read the note and use `edit` to correct that step. Preserve the steps that still work.
- If you verified the whole route is obsolete, use `files_delete` on that note. A single missing control or a transient failure is insufficient evidence to delete it.
- When the route is unchanged, the outcome is uncertain or the task is sensitive, skip maintenance.

Record the starting state, reusable actions and an observable success check. Use generic labels and placeholders. Omit account details, actual user input, copied private screen content, coordinates, action tokens, credentials and permission choices. Check the file tool result before reporting a note as saved, changed or deleted. A failure to maintain experience leaves the previously delivered task result intact.
