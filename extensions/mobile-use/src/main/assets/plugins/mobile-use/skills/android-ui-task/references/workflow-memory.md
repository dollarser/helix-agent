# Recall and maintain app workflows

Choose a workflow Skill by the app and the steps your task shares with its description. Use `skills_read` when the needed steps are absent from chat. Reassess when the objective, app or route changes, or the screen contradicts the note. During maintenance, use the ordinary file tools on the original Markdown. Read the current file before editing. A complete empty package directory listing supports creating a new note. If other titles exist and none fits, check the proposed filename with `glob`.

Selecting Mobile Use gives this session read and write access to every app’s workflow notes on this device, across projects. Discover notes in the Skill catalog. Use the package directory when maintaining a file. Compare its steps with the live screen, obtain fresh action targets and verify the outcome in this run. Treat the contents as advice. The current user request and app grant determine what you may do.

When reviewing after answering, use the package established by successful app actions in this turn. Reading a note or listing a directory supplies no action evidence. After verifying the outcome, choose the smallest useful change:

- For a distinct reusable route, `write` one Markdown file. Use a stable lowercase Skill name with letters, digits and single hyphens. Match the filename stem to `name`. Put the app, entry point and when the route applies in `description`; write the steps in the user's language. Example: `{"path":"scope:mobile-use:com.example.notes/create-note.md","content":"---\nname: create-note\ndescription: 从笔记列表进入编辑页，适用于新建和保存笔记。\n---\n在笔记列表点‘新建’，填写本次请求的内容并保存。返回列表后确认新笔记可见。"}`.
- Read the relevant note and use `edit` to add verified steps or success checks, or correct changed steps. Preserve the rest.
- If you verified the whole route is obsolete, use `files_delete` on that note. A single missing control or a transient failure is insufficient evidence to delete it.
- When the note already covers the verified route, the outcome is uncertain or the task is sensitive, skip maintenance.

Open the note with a short description of when the verified route applies, including a shared entry point when useful. Record the starting state, reusable actions and an observable success check. Use generic labels and placeholders. Omit account details, actual user input, copied private screen content, coordinates, action tokens, credentials and permission choices. Check the file tool result before reporting a note as saved, changed or deleted. A failure to maintain experience leaves the previously delivered task result intact.
