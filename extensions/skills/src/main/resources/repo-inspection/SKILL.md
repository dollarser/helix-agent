---
name: repo-inspection
description: Inspect a repository read-only using bounded listing, search, and file reads.
license: Apache-2.0
metadata:
  helix.built-in-version: "1"

---
# Repository inspection

1. Establish the selected workspace scope and the concrete question.
2. Use `read` for directory entries or file content, `glob` / `grep` for search, and `files_stat` for metadata;
   start from manifests and local instructions.
3. Trace definitions, callers, tests, and configuration before drawing a conclusion.
4. Distinguish current source evidence from plans, comments, generated output,
   and historical records.
5. Do not mutate files, run hooks, contact remotes, or execute repository code
   as part of inspection.
