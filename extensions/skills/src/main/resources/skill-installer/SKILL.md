---
name: skill-installer
description: Install a Skill from an authorized workspace, imported ZIP or user-requested public source.
license: Apache-2.0
---
# Skill Installer
Use the authorized source directory or ZIP in the current workspace; a file picker is optional, not a prerequisite.
For a requested GitHub/public source, resolve its actual revision and use available http_fetch/browser_download tools.
Prefer an immutable commit/release URL; retain the actual download URL and SHA-256 from the tool result.
A single-Skill ZIP may have a repository/commit wrapper. For multi-Skill repositories use files_extract
and select the requested Skill directory; never choose an arbitrary first Skill or execute install scripts.
Call skills_preview with the source path and review the file list, compatibility and declared tools.
Call skills_install with that path and the previewId returned in this session. This installs the reviewed files through normal host approval. Preview an edited draft again to install its changes.
Use the returned source, ownerId and name for management. First installation starts disabled. Updating the same installation preserves its enabled state.
When the user requests use, enable the installation in the requested scope. Call skills_read with its current selector to verify loading.
If the install outcome is uncertain, check the call receipt and skills_list. A matching name alone cannot confirm which files were installed. Report any remaining uncertainty before retrying.
Unknown software/source installation or execution needs its concrete risk review; plain text creation does not.
