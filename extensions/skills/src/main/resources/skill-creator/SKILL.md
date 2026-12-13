---
name: skill-creator
description: Create or revise a reusable Helix Skill, then validate its Workspace draft before installation.
license: Apache-2.0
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
For requested installation, call skills_install with the same path and previewId. Use the returned source, ownerId and name for skills_enable in the requested scope, then skills_read to verify loading.
To revise a Skill, edit a workspace draft and preview it again. Installation updates that owner’s current Skill.
Test representative inputs and failure cases; report any scripts or external services not tested.
Never copy credentials, source-host enablement or grants into the draft.
