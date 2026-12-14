# Skills, plugins and MCP

Skills provide task instructions and optional resources. Reading or selecting one grants no tool permission. Plugins may provide tools and UI. Select what the conversation needs. Installing an MCP connector, configuring its connection, authorizing an account and selecting its tools are separate steps.

The Browser plugin starts unselected on a new installation. Select it in a conversation for browser automation, or add it to your defaults for new conversations. Manual browsing, configured search services and model-hosted search work independently.

When a tool is missing, try its exact name or describe the action and object, such as “archive conversation” or “compress files”. Search only finds tools available to the conversation. Check the source and requested action before approving.

Create a workspace draft with `name` and `description` in the `SKILL.md` frontmatter. Add references, assets or scripts as needed. Review the directory or ZIP with `skills_preview`, then pass the same path and returned `previewId` to `skills_install`. Enable a first installation with `skills_enable`. Updating the same Skill from the same owner preserves its enabled state. Use `skills_list` to see installations and their callable names. Installation does not execute scripts.

Pure JavaScript can run without Linux. For string counts, use `skills_read` on the enabled `data-transform` Skill to read `scripts/count-values.js`. Review the complete UTF-8 source. Send it to `code_javascript_run` as `code` with `return valueCounts.count(input);` on a new line. Supply the string array separately as `input`. Each call checks permission. Authors can bundle a library as one file. Isolated QuickJS has no module-path loader, Node `require`, npm installation or dynamic `eval`. Run only complete source.

Enter credentials in the native connection form. Keep them out of chat, Skill files and tool arguments. Check the connection and enabled tools before relying on them. Disconnecting affects future calls. Completed remote effects may remain. Local actions suggested by extension output still need normal authorization.

Use `skills_scripts` to list scripts in the enabled Skill and `skills_read` to inspect their contents. In Pro, `skills_run` uses the Linux runtime, files staged for this call and argument array. Script resources are staged under `/tmp/skill`, exposed as `HELIX_SKILL_ROOT`. The working directory is the selected workspace. Script changes in staging do not update the installed files. The runner probes declared dependencies and reports missing ones without installing them. This entry point requires the Pro Linux runtime.

Native JavaScript access defaults to on and can use the app’s file and network permissions. To default to isolated execution, turn native access off in Settings → Permissions & safety.

The script tool-call setting on the same page defaults to on. In a Pro Linux workspace or Skill script, use `import hilex` and `hilex.call(name,args)` in Python. In a Node ES module, use `import {call} from 'hilex'` and `await call(name,args)`. In QuickJS, use `hilex.call(name,args)` synchronously or `await hilex.callAsync(name,args)` asynchronously. `Promise.all` can wait for independent calls. Check each result’s `status` before reading `output`. Every call uses the original conversation’s permissions, approval and audit. Isolated JS retains its isolation. Disabling the setting or stopping the parent task revokes the bridge. Check uncertain effects before submitting another action.
