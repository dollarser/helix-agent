package com.hilex.app.skills

import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillRepository
import com.hilex.extensions.skills.SkillSource
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDispatchRequest
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** Private preapproval copies. Neither model arguments nor files left by a dead process are capabilities. */
internal object SkillRunPreparations {
    private data class Binding(
        val root: Path,
        val session: String,
        val turn: String,
        val call: String,
        val key: SkillKey,
    )

    private val initialized = mutableSetOf<Path>()
    private val active = ConcurrentHashMap<Binding, Path>()

    @Synchronized
    fun initialize(cache: Path): Path {
        val root = cache.toAbsolutePath().normalize().resolve("skill-run-preparations")
        if (root !in initialized) {
            deleteTree(root)
            initialized.add(root)
        }
        Files.createDirectories(root)
        require(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
        return root
    }

    fun prepare(
        cache: Path,
        repository: SkillRepository,
        request: ToolDispatchRequest,
        descriptor: ToolDescriptor,
    ): AutoCloseable? {
        if (descriptor.origin != ToolOrigin.BuiltInOrigin || descriptor.name.value != "skills_run") return null
        val args = request.args
        val key =
            SkillKey(
                SkillSource.valueOf(args.getValue("source").jsonPrimitive.content),
                args.getValue("name").jsonPrimitive.content,
                args["ownerId"]?.jsonPrimitive?.content.orEmpty(),
            )
        val path = args.getValue("path").jsonPrimitive.content
        val parts = path.split('/')
        require(parts.size >= 2 && parts.first() == "scripts" && parts.none { it.isEmpty() || it == "." || it == ".." })
        require(path.substringAfterLast('.') in setOf("py", "js", "mjs", "sh"))
        return stage(cache, request.sessionId, request.turnId, request.toolCallId, key) { directory ->
            repository.stageScripts(key, request.sessionId, request.turnId, directory)
            require(Files.isRegularFile(directory.resolve(path), LinkOption.NOFOLLOW_LINKS))
        }
    }

    internal fun stage(
        cache: Path,
        session: String,
        turn: String,
        call: String,
        key: SkillKey,
        copy: (Path) -> Unit,
    ): AutoCloseable {
        val binding = Binding(initialize(cache), session, turn, call, key)
        val directory = Files.createTempDirectory(binding.root, "call-")
        var published = false
        try {
            copy(directory)
            require(active.putIfAbsent(binding, directory) == null) { "Duplicate Skill call preparation" }
            published = true
        } finally {
            if (!published) deleteTree(directory)
        }
        return AutoCloseable {
            if (active.remove(binding, directory)) deleteTree(directory)
        }
    }

    fun requireDirectory(
        cache: Path,
        call: ExecutableToolCall,
        key: SkillKey,
    ): Path {
        require(call.toolName == "skills_run")
        val binding =
            Binding(
                initialize(cache),
                requireNotNull(call.sessionId),
                requireNotNull(call.turnId),
                call.toolCallId,
                key,
            )
        val path = requireNotNull(active[binding]) { "Missing original Skill script preparation" }
        require(Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
        return path
    }

    private fun deleteTree(path: Path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        Files.walk(path).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }
}
