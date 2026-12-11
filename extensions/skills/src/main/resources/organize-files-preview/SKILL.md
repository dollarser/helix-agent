---
name: organize-files-preview
description: Preview a bounded file-organization plan without changing or deleting files.
license: Apache-2.0
metadata:
  helix.built-in-version: "1"

---
# Organize files preview

Use this skill when the user wants to organize a workspace but has not approved mutations.

1. Use `read` on a directory for entries, `files_stat` for metadata, and `glob` / `grep` to search
   only the selected scope.
2. Group proposed moves or renames by reason and show source, destination,
   conflicts, and uncertain cases.
3. Do not call write, move, delete, archive, code execution, or external tools
   while producing the preview.
4. Ask the user to review the plan before creating separate mutation ToolCalls
   through normal Policy and approval.
