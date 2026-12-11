---
name: skill-creator
description: Create or revise a reusable Helix Skill, then validate its Workspace draft before installation.
license: Apache-2.0
metadata:
  helix.built-in-version: "1"

---
# Skill Creator

Clarify the outcome, trigger examples, inputs and available tools. Keep the description precise.
Use scoped write/edit to create work/skills/<name>/SKILL.md in the current Workspace.
The frontmatter needs name and description; the directory name must match name.
Keep actionable instructions in SKILL.md. Add references/assets/scripts only when useful.
State concrete completion checks, recoverable prerequisites and genuine blockers.
Tool names are discovery hints; use only current exposed schemas. Never invent scope or session IDs.
Source scripts are data until executed through an available tool and its normal approval.
For isolated QuickJS, ship a small self-contained UTF-8 script or pre-bundled library in scripts/.
Document the resource path, JSON input and return expression. No runtime module imports or eval.
Use skills_preview with the exact scope path. Resolve validation errors and inspect the file manifest.
For requested installation, call skills_install with the preview hash. Its successful receipt identifies the
installed snapshot by source, ownerId, name and snapshotHash. Use skills_list for an uncertain result
or a requested discoverability check. For requested use, call skills_enable for that identity in the
requested scope, then skills_read to verify loading.
Ordinary text creation has no extra manual drafting approval. Preview alone is not installation or discovery.
Existing snapshots are immutable: create a new draft and compare before proposing an update.
Test representative inputs and failure cases; report any scripts or external services not tested.
Never copy credentials, source-host enablement or grants into the draft.
