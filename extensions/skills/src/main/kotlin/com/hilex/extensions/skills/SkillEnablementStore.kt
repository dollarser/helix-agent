package com.hilex.extensions.skills

import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** Durable user selections. Callers serialize all access with the repository metadata lock. */
internal class SkillEnablementStore(
    private val stateFile: Path,
    private val isInstalled: (SkillKey) -> Boolean,
) {
    private val globalOverrides = linkedMapOf<SkillKey, Boolean>()
    private val sessionOverrides = linkedMapOf<String, MutableMap<SkillKey, Boolean>>()

    fun global(key: SkillKey): Boolean? = globalOverrides[key]

    fun session(
        sessionId: String,
        key: SkillKey,
    ): Boolean? = sessionOverrides[sessionId]?.get(key)

    fun forget(key: SkillKey) {
        globalOverrides.remove(key)
        sessionOverrides.values.forEach { it.remove(key) }
        persistState()
    }

    fun set(
        key: SkillKey,
        enabled: Boolean,
        scope: SkillEnablementScope,
        sessionId: String?,
    ) {
        when (scope) {
            SkillEnablementScope.GLOBAL -> {
                globalOverrides[key] = enabled
            }

            SkillEnablementScope.SESSION -> {
                require(!sessionId.isNullOrBlank()) { "sessionId is required for session enablement" }
                require(sessionId.none { it == '|' || it == '\n' || it == '\r' }) { "Invalid sessionId" }
                sessionOverrides.getOrPut(sessionId) { linkedMapOf() }[key] = enabled
            }
        }
        persistState()
    }

    fun load() {
        if (!Files.isRegularFile(stateFile, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(stateFile)) return
        Files.readAllLines(stateFile, StandardCharsets.UTF_8).forEach { line ->
            val fields = line.split('|')
            when (fields.firstOrNull()) {
                GLOBAL_SCOPE_MARKER -> loadGlobalState(fields)
                SESSION_SCOPE_MARKER -> loadSessionState(fields)
            }
        }
    }

    private fun loadGlobalState(fields: List<String>) {
        if (fields.size == GLOBAL_STATE_FIELD_COUNT) {
            val enabled = fields[1].toEnabledOrNull()
            val source = runCatching { SkillSource.valueOf(fields[2]) }.getOrNull()
            if (enabled != null && source != null) {
                val key = SkillKey(source, fields[3], fields[4])
                if (isInstalled(key)) globalOverrides[key] = enabled
            }
        }
    }

    private fun loadSessionState(fields: List<String>) {
        if (fields.size == SESSION_STATE_FIELD_COUNT) {
            val sessionId = fields[1].takeIf { it.isNotBlank() }
            val enabled = fields[2].toEnabledOrNull()
            val source = runCatching { SkillSource.valueOf(fields[3]) }.getOrNull()
            if (sessionId != null && enabled != null && source != null) {
                val key = SkillKey(source, fields[4], fields[5])
                if (isInstalled(key)) {
                    sessionOverrides.getOrPut(sessionId) { linkedMapOf() }[key] = enabled
                }
            }
        }
    }

    private fun persistState() {
        Files.createDirectories(stateFile.parent)
        val temporary = Files.createTempFile(stateFile.parent, ".skill-state-", ".tmp")
        val globalLines =
            globalOverrides.entries
                .sortedWith(compareBy({ it.key.name }, { it.key.source.name }, { it.key.ownerId }))
                .map { (key, enabled) ->
                    listOf(
                        GLOBAL_SCOPE_MARKER,
                        if (enabled) ENABLED_MARKER else DISABLED_MARKER,
                        key.source.name,
                        key.name,
                        key.ownerId,
                    ).joinToString("|")
                }
        val sessionLines =
            sessionOverrides.entries
                .sortedBy { it.key }
                .flatMap { (sessionId, overrides) ->
                    overrides.entries
                        .sortedWith(compareBy({ it.key.name }, { it.key.source.name }, { it.key.ownerId }))
                        .map { (key, enabled) ->
                            listOf(
                                SESSION_SCOPE_MARKER,
                                sessionId,
                                if (enabled) ENABLED_MARKER else DISABLED_MARKER,
                                key.source.name,
                                key.name,
                                key.ownerId,
                            ).joinToString("|")
                        }
                }
        val lines = globalLines + sessionLines
        val content = lines.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n")
        Files.write(
            temporary,
            content.toByteArray(StandardCharsets.UTF_8),
            StandardOpenOption.TRUNCATE_EXISTING,
        )
        moveSkillFile(temporary, stateFile, replace = true)
    }

    private fun String.toEnabledOrNull(): Boolean? =
        when (this) {
            ENABLED_MARKER -> true
            DISABLED_MARKER -> false
            else -> null
        }

    private companion object {
        private const val GLOBAL_STATE_FIELD_COUNT = 5
        private const val SESSION_STATE_FIELD_COUNT = 6
        private const val GLOBAL_SCOPE_MARKER = "G"
        private const val SESSION_SCOPE_MARKER = "S"
        private const val ENABLED_MARKER = "+"
        private const val DISABLED_MARKER = "-"
    }
}

internal fun moveSkillFile(
    source: Path,
    target: Path,
    replace: Boolean = false,
) {
    try {
        if (replace) {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } else {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        }
    } catch (_: AtomicMoveNotSupportedException) {
        if (replace) Files.move(source, target, StandardCopyOption.REPLACE_EXISTING) else Files.move(source, target)
    }
}
