---
name: mcp-installer
description: Install local MCP JSON or Connector ZIP, then configure connection and tools.
license: Apache-2.0
metadata:
  helix.built-in-version: "1"

---
# MCP Installer
Identify the service's documented HTTPS MCP endpoint and transport. Do not invent a server URL.
Prepare credential-free MCP JSON with scoped write, or use an existing local Connector ZIP.
Call plugins_preview with the exact Workspace path; inspect endpoints, Skills and diagnostics.
Unsupported stdio or host-specific setup is a compatibility result, not a reason to run bash.
Call plugins_install with path and expectedHash through the normal exact approval flow.
Installation does not connect or enable the server. Record the actual returned id and hash.
Use the installed extension's configuration in Extensions to enter credentials in native fields,
test connection and choose it for the session. Report missing connection or authorization precisely.
Do not request secrets in chat or put credentials into JSON, model arguments, or generated scripts.
After an uncertain outcome, call plugins_preview on the original path. Compare its hash to the original expectedHash.
A matching hash and nonempty installedId identify the currently installed package. If the source changed, is unavailable,
or installedId is empty, report the unresolved outcome. Do not repeat plugins_install on missing confirmation.
