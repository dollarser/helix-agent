---
name: skill-installer
description: Install a Skill from an authorized workspace, imported ZIP or user-requested public source.
license: Apache-2.0
metadata:
  helix.built-in-version: "1"

---
# Skill Installer
Use the authorized source directory or ZIP in the current workspace; a file picker is optional, not a prerequisite.
For a requested GitHub/public source, resolve its actual revision and use available http_fetch/browser_download tools.
Prefer an immutable commit/release URL; retain the actual download URL and SHA-256 from the tool result.
A single-Skill ZIP may have a repository/commit wrapper. For multi-Skill repositories use files_extract
and select the requested Skill directory; never choose an arbitrary first Skill or execute install scripts.
Call skills_preview, inspect all files, compatibility and declared tools, and explain the source and hash.
Call skills_install with the exact path and expectedHash. Normal host approval decides the effect.
If content changed, preview again; do not substitute a new hash into an old approval.
Record source, name and snapshotHash from the actual installed result. New snapshots are disabled.
When the user requests it to be usable, call skills_enable with the actual SkillKey and requested scope,
then skills_read to verify discovery and loading. Use the normal authorization path, not a separate manual wizard.
The host supplies the calling session. Select a readable Skill using the skill option in the current tool schema.
For an interrupted result, query skills_list for the exact hash before proposing any retry.
Do not fetch unrelated sources, execute bundled scripts during installation, import credentials or mutate snapshots.
Unknown software/source installation or execution needs its concrete risk review; plain text creation does not.
