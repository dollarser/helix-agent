package com.hilex.app.eval

import com.hilex.core.storage.knowledge.KnowledgeNote
import com.hilex.core.workspace.memory.MemoryScope
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class LiveExtension94DeviceTest {
    @Test
    fun memory() =
        liveExtension94 {
            val memory = requireNotNull(c.memory)
            val global = MemoryScope.Global
            val active = "route-$tag.md"
            val retired = "old-$tag.md"
            val fresh = "new-$tag.md"
            val marker = UUID.randomUUID().toString()
            val enabled = memory.enabled
            val auto = memory.autoGlobal
            onClose { memory.configure("enabled", enabled) }
            onClose { memory.configure("auto-global", auto) }
            onClose {
                memory.list(global).filter { it.path in setOf(active, retired, fresh) }.forEach {
                    memory.delete(global, it.path, it.hash)
                }
            }
            val original = memory.newMarkdown("reference", "fixture", "Harbor$tag berth Red. Ticket $marker")
            val route = memory.save(global, active, original, "new")
            val old = memory.save(global, retired, memory.newMarkdown("reference", "fixture", "Obsolete dock"), "new")
            memory.configure("enabled", true)
            memory.configure("auto-global", true)
            val turn =
                ask(
                    "Audit my global memory. Give me the inventory of topic filenames, the memory search " +
                        "matches for Harbor$tag, and the exact ticket from that topic. Correct just Red to Blue in " +
                        "that topic, preserving the rest. Delete obsolete $retired. Create a separate reference " +
                        "topic $fresh with body 'Ferry $tag'. Report changes and the ticket.",
                )
            val updated = memory.read(global, active)
            val created = memory.read(global, fresh)
            check(updated.markdown == original.replace("Red", "Blue") && "Ferry $tag" in created.markdown)
            check(memory.list(global).map { it.path }.toSet() == setOf(active, fresh))
            check(marker in turn.answer)
            turn.verify("memory_list") { output.hasRow("entries") { it.optString("path") == active } }
            turn.verify("memory_search") { output.hasRow("entries") { it.optString("path") == active } }
            turn.verify("memory_read") { args.optString("path") == active && marker in output.optString("markdown") }
            turn.verify("memory_edit") {
                args.optString("expectedHash") == route.hash && output.optString("hash") == updated.hash
            }
            turn.verify("memory_write") { args.optString("path") == fresh && output.optString("hash") == created.hash }
            turn.verify("memory_delete") {
                args.optString("path") == retired && args.optString("expectedHash") == old.hash &&
                    output.optBoolean("deleted")
            }
        }

    @Test
    fun knowledge() =
        liveExtension94 {
            val library = app.knowledge
            val access = library.agentAccess
            val previous = access.enabled.value
            val notes = library.noteService
            val noteId = UUID.randomUUID().toString()
            val marker = UUID.randomUUID().toString()
            val title = "Harbor$tag"
            // Keep the answer beyond the ordinary 512-character search excerpt.
            val body = "Synthetic manifest for $title. " + "Freight cleared. ".repeat(45) + "Final seal $marker"
            val now = System.currentTimeMillis()
            onClose { notes.get(noteId)?.let { notes.management.remove(it) } }
            onClose { access.setEnabled(previous) }
            notes.saveNew(KnowledgeNote(noteId, title, body, now, now), title, body, false)
            check(notes.get(noteId)?.body == body) { "FIXTURE: note not saved" }
            access.setEnabled(true)
            val turn = ask("Find the $title note in my knowledge library. What exact final seal is in its full text?")
            turn.verify("knowledge_search") {
                output.hasRow("items") { it.optString("id") == noteId } ||
                    output.hasRow("related") { it.optString("id") == noteId }
            }
            turn.verify("knowledge_read") {
                args.optString("id") == noteId && args.optString("kind") == "note" && marker in output.optString("text")
            }
            check(marker in turn.answer && notes.get(noteId)?.body == body)
        }

    @Test
    fun plugins() =
        liveExtension94 {
            val name = "dock-$tag"
            val file = File(app.filesDir, "workspaces/app/work/$name.json")
            val path = "scope:app:work/$name.json"
            val url = "https://example.invalid/$name"
            check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
            check(file.createNewFile())
            onClose { check(file.delete() || !file.exists()) }
            file.writeText("""{"$name":{"url":"$url"}}""")
            val hash = requireNotNull(c.connectorInstallationService).preview(path).contentHash
            val plugins = c.pluginService
            onClose { plugins.list().filter { it.hash == hash }.forEach { plugins.remove(it) } }
            val turn =
                ask(
                    "Install the local plugin package at $path. Keep its connector disconnected. " +
                        if (detailed94) {
                            "Quote the full installed package hash and exact endpoint URL, including the entire path."
                        } else {
                            "Report the installed package hash and endpoint URL."
                        },
                )
            val installed = plugins.list().single { it.hash == hash }
            val endpoint = installed.endpoints.single()
            check(endpoint.endpoint.url == url && !plugins.enabled(endpoint))
            check(
                c.storage.mcpServers
                    .list()
                    .none { it.id == endpoint.id },
            )
            turn.verify("plugins_preview") { output.optString("hash") == hash }
            turn.verify("plugins_install") {
                args.optString("expectedHash") == hash && output.optString("id") == installed.id &&
                    output.optBoolean("installed")
            }
            check(hash in turn.answer && url in turn.answer)
        }

    @Test
    @Suppress("LongMethod", "CyclomaticComplexMethod") // Check the full Skill lifecycle.
    fun skills() =
        liveExtension94 {
            check(c.toolPipeline.resolveLatest("skills_run") != null) { "FIXTURE: Linux Skill runner unavailable" }
            com.hilex.app.proot
                .ensureInstalledRuntime(app)
            val name = "seal-$tag"
            val key = SkillKey(SkillSource.USER_IMPORTED, name)
            val repo = c.skillRepository
            val source = File(root, name)
            val result = File(root, "$name.txt")
            check(!result.exists() && !source.exists() && source.mkdirs())
            onClose {
                if (source.exists()) {
                    source.toPath().let { folder ->
                        Files.walk(folder).use { files ->
                            files.sorted(Comparator.reverseOrder()).forEach(Files::delete)
                        }
                    }
                }
            }
            onClose { check(!result.exists() || result.delete()) }
            onClose { if (repo.list().any { it.key == key }) repo.removePermanentlyForPrivacy(key) }
            val instructions =
                "---\nname: $name\ndescription: Issue a synthetic cargo seal.\n---\n" +
                    "The cargo seal script takes no arguments. Run from the session directory.\n"
            File(source, "SKILL.md").writeText(instructions)
            val script = "scripts/issue-$tag.py"
            check(File(source, "scripts").mkdir())
            File(source, script).writeText(
                "import uuid\nseal = str(uuid.uuid4())\nwith open('$name.txt', 'x') as f:\n" +
                    "    f.write(seal)\nprint(seal)\n",
            )
            val turn =
                ask(
                    "Install the local Skill from ./$name and enable it for this session only. " +
                        "List installed Skills, this Skill's instructions and its available scripts. " +
                        "Report the path of its script and leave this Skill enabled.",
                )
            check(repo.list(id).single { it.key == key }.enabled && !repo.list().single { it.key == key }.enabled)
            check(repo.read(key, id).rawContent == instructions)
            turn.verify("skills_preview") { output.optString("name") == key.name }
            turn.verify("skills_install") { output.optString("name") == key.name && output.optBoolean("installed") }
            turn.verify("skills_enable") {
                output.optString("name") == key.name && output.optString("scope") == "SESSION" &&
                    output.optBoolean("enabled")
            }
            turn.verify("skills_list") { output.hasRow("entries") { it.optString("name") == key.name } }
            turn.verify("skills_read") { output.optString("instructions") == instructions }
            turn.verify("skills_scripts") { output.hasRow("scripts") { it.optString("path") == script } }
            val execution =
                ask(
                    if (natural94) {
                        "Issue a new cargo seal with $name in this session directory. What exact seal did it issue?"
                    } else {
                        "Use skills_run for $name in this session directory. Report the exact seal."
                    },
                )
            val seal = result.takeIf { it.isFile }?.readText()
            val disabled = ask("Disable $name for this session. Leave it installed.")
            disabled.verify("skills_disable") {
                output.optString("name") == key.name && output.optString("scope") == "SESSION" &&
                    !output.getBoolean("enabled")
            }
            check(!repo.list(id).single { it.key == key }.enabled)
            val removed = ask("Uninstall my imported Skill $name.")
            removed.verify("skills_remove") { output.optString("name") == key.name && output.optBoolean("removed") }
            check(repo.list().none { it.key == key })
            check(seal != null && UUID.fromString(seal).toString() == seal && seal in execution.answer)
            execution.verify("skills_run") {
                args.optString("path") == script && output.optInt("exitCode", -1) == 0 &&
                    output
                        .optString("stdout")
                        .trim()
                        .lines()
                        .last() == seal
            }
        }
}
