package com.hilex.extensions.plugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.apache.commons.compress.archivers.zip.ZipFile
import java.net.URI
import java.nio.file.Path
import java.security.MessageDigest

/** Portable data only. Foreign manifests never supply executable hooks or authority. */
data class PluginEndpoint(
    val name: String,
    val url: String,
    val needsCredential: Boolean,
    val authBindingHash: String? = null,
)

/** Retain the reviewed bytes; neither the import source nor a preview reader owns this copy. */
class PluginSkill(
    val directory: String,
    files: Map<String, ByteArray>,
) {
    private val prepared = files.mapValues { it.value.copyOf() }
    val files: Map<String, ByteArray> get() = prepared.mapValues { it.value.copyOf() }
}

data class PluginPackage(
    val name: String,
    val source: String,
    val contentHash: String,
    val endpoints: List<PluginEndpoint>,
    val skills: List<PluginSkill>,
    val diagnostics: List<String>,
    val versionLabel: String? = null,
    val releaseNotes: String? = null,
) {
    val componentDiagnostics: List<PluginDiagnostic>
        get() = PluginDiagnostics.components(endpoints, skills.map { it.directory }, diagnostics)
}

/** Reads a bounded archive without extracting any foreign paths or running setup code. */
@Suppress("TooManyFunctions", "MagicNumber")
class PluginPackageReader {
    fun readZip(path: Path): PluginPackage = parse(readArchiveFiles(path))

    @Suppress("NestedBlockDepth") // archive/resource scopes enclose per-entry bounds
    fun readArchiveFiles(path: Path): Map<String, ByteArray> {
        require(
            java.nio.file.Files
                .size(path) <= MAX_BYTES,
        ) { "CONNECTOR_TOO_LARGE" }
        val files = linkedMapOf<String, ByteArray>()
        var total = 0
        var count = 0
        ZipFile.builder().setPath(path).get().use { zip ->
            val entries = zip.entries
            val seen = mutableSetOf<String>()
            while (entries.hasMoreElements()) {
                require(++count <= 1024) { "CONNECTOR_TOO_MANY_FILES" }
                val entry = entries.nextElement()
                val name = safePath(entry.name.removeSuffix("/"))
                require(seen.add(name)) { "CONNECTOR_DUPLICATE_PATH" }
                val type = entry.unixMode and 0xF000
                require(type == 0 || type == 0x8000 || type == 0x4000) { "CONNECTOR_SPECIAL_FILE" }
                if (!entry.isDirectory) {
                    // These optional codecs were never shipped for ZIP import. Reject their
                    // entries before Commons Compress can resolve an unavailable class.
                    require(entry.method !in setOf(20, 93, 95)) { "CONNECTOR_UNSUPPORTED_COMPRESSION" }
                    val bytes = zip.getInputStream(entry).use { readBounded(it, MAX_FILE_BYTES) }
                    total += bytes.size
                    require(total <= MAX_BYTES) { "CONNECTOR_TOO_LARGE" }
                    require(bytes.size.toLong() <= entry.compressedSize.coerceAtLeast(1) * 100) {
                        "CONNECTOR_COMPRESSION_RATIO"
                    }
                    files[name] = bytes
                }
            }
        }
        return unwrap(files)
    }

    fun readJson(bytes: ByteArray): PluginPackage {
        require(bytes.size <= MAX_FILE_BYTES) { "CONNECTOR_TOO_LARGE" }
        return parse(mapOf("mcp.json" to bytes))
    }

    /** Reads a private captured directory. Workspace containment/copying precedes this parser. */
    fun readDirectory(
        root: Path,
        cancelled: () -> Boolean = { false },
    ): PluginPackage {
        val files = PluginDirectorySnapshot.read(root, cancelled)
        val result = parse(files)
        return if (java.nio.file.Files
                .isDirectory(root.resolve("mcp.json"))
        ) {
            result.copy(diagnostics = (result.diagnostics + "PLUGIN_MCP_NOT_FILE").distinct())
        } else {
            result
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod") // explicit foreign-format branches, each independently diagnosed
    fun parse(files: Map<String, ByteArray>): PluginPackage {
        validateFiles(files)
        val manifests = MANIFESTS.filter { it in files }
        require(manifests.isNotEmpty() || PluginMarketplaceReader.INDEX_PATHS.none { it in files }) {
            "PLUGIN_MARKETPLACE_NOT_PLUGIN"
        }
        // The standard root is authoritative; foreign overlays cannot replace it or grant behavior.
        if (AGENT_PLUGIN_MANIFEST in manifests) return portable(files)
        require(manifests.size <= 1) { "CONNECTOR_AMBIGUOUS_MANIFEST" }
        val manifestPath = manifests.singleOrNull()
        val manifest = manifestPath?.let { json(files.getValue(it)) } ?: JsonObject(emptyMap())
        val source =
            when (manifestPath) {
                AGENT_PLUGIN_MANIFEST -> "AGENT_PLUGINS_V1"
                null -> "MCP_SKILLS_EXPORT"
                else -> manifestPath.substringBefore('/')
            }
        val name = manifest.string("name") ?: "imported-connector"
        require(NAME.matches(name)) { "CONNECTOR_INVALID_NAME" }
        val diagnostics = mutableListOf<String>()
        PluginComponentAudit.declarations(files, manifest, diagnostics)
        if (files.keys.any { it.endsWith(".toml") }) diagnostics += "TOML_REQUIRES_MCP_JSON_EXPORT"
        val configs = linkedMapOf<String, JsonObject>()
        val defaults =
            files.keys.filter {
                it in setOf(".mcp.json", "mcp.json", "qwenwork-mcp.json") ||
                    ('/' !in it && it.startsWith("qwenwork-mcp-") && it.endsWith(".json"))
            }
        defaults.forEach { configs[it] = json(files.getValue(it)) }
        ForeignPluginPaths.mcpConfigs(manifest["mcpServers"], files, configs, diagnostics, ::json)
        files.keys.filter { '/' !in it && it.endsWith(".json") && "mcp" in it.lowercase() && it !in configs }.forEach {
            diagnostics += "UNRECOGNIZED_MCP_CONFIG:$it"
        }
        val servers = linkedMapOf<String, JsonObject>()
        configs.values.forEach { config ->
            val wrapped = serverMap(config, diagnostics)
            wrapped.forEach { (id, value) ->
                require(NAME.matches(id) && value is JsonObject) { "CONNECTOR_INVALID_SERVER" }
                // Claude/compatible manifests explicitly merge in order; later declarations win.
                require(id !in servers || servers[id] == value || manifest["mcpServers"] != null) {
                    "CONNECTOR_DUPLICATE_SERVER"
                }
                servers[id] = value
            }
        }
        require(servers.size <= 32) { "CONNECTOR_TOO_MANY_SERVERS" }
        val endpoints = servers.mapNotNull { (id, config) -> endpoint(id, config, diagnostics) }
        val credentialConfigs = configs.keys.intersect(files.keys) + manifests
        val skills = skillFiles(files, manifest, diagnostics, credentialConfigs)
        require(endpoints.isNotEmpty() || skills.isNotEmpty() || diagnostics.isNotEmpty()) { "CONNECTOR_EMPTY" }
        return PluginPackage(
            name,
            source,
            digest(files),
            endpoints,
            skills,
            diagnostics.distinct(),
            manifest.string("version")?.take(128),
            (manifest.string("releaseNotes") ?: files["CHANGELOG.md"]?.toString(Charsets.UTF_8))?.take(2048),
        )
    }

    /** Standard component locations never inherit foreign-client manifest overrides. */
    private fun portable(files: Map<String, ByteArray>): PluginPackage {
        val manifest = PluginManifestReader.parse(files.getValue(AGENT_PLUGIN_MANIFEST))
        val diagnostics = manifest.diagnostics.toMutableList()
        PluginComponentAudit.declarations(files, json(files.getValue(AGENT_PLUGIN_MANIFEST)), diagnostics)
        val endpoints =
            PortablePluginComponents.servers(files, diagnostics).mapNotNull { (name, config) ->
                endpoint(name, config, diagnostics)
            }
        val skills = PortablePluginComponents.skills(files, diagnostics)
        if (manifest.helixRuntimeId != null) diagnostics += "HOST_NATIVE_COMPONENT_NOT_IMPORTED"
        if (endpoints.isEmpty() && skills.isEmpty()) diagnostics += "PLUGIN_NO_SUPPORTED_COMPONENTS"
        return PluginPackage(
            manifest.name,
            "AGENT_PLUGINS_V1",
            digest(files),
            endpoints,
            skills,
            diagnostics,
            manifest.version.takeIf { it.isNotEmpty() },
        )
    }

    @Suppress("ReturnCount") // unsupported transports and endpoints are distinct migration outcomes
    private fun endpoint(
        id: String,
        config: JsonObject,
        diagnostics: MutableList<String>,
    ): PluginEndpoint? {
        val transport = config.string("type") ?: config.string("transport")
        if ("command" in config || transport == "stdio") {
            diagnostics += "STDIO_REQUIRES_ANDROID_RUNTIME:$id"
            return null
        }
        if (transport != null && transport !in setOf("http", "streamable-http", "streamable_http", "streamableHttp")) {
            diagnostics += "UNSUPPORTED_TRANSPORT:$id"
            return null
        }
        val url = config.string("url")
        if (url == null || !portableUrl(url)) {
            diagnostics += "ENDPOINT_REQUIRES_CONFIGURATION:$id"
            return null
        }
        val auth = config.keys.any { it in AUTH_FIELDS }
        if (auth) diagnostics += "AUTH_REQUIRES_CONFIGURATION:$id"
        if (config.keys.any { it !in SERVER_FIELDS }) diagnostics += "UNSUPPORTED_SERVER_OPTIONS:$id"
        // Foreign auth is never imported as a credential. A fingerprint only prevents unsafe reuse on update.
        val binding = config.filterKeys { it in AUTH_FIELDS }.mapValues { (_, value) -> value.toString().toByteArray() }
        return PluginEndpoint(id, url, auth, if (auth) digest(binding) else null)
    }

    private fun skillFiles(
        files: Map<String, ByteArray>,
        manifest: JsonObject,
        diagnostics: MutableList<String>,
        credentialConfigs: Set<String>,
    ): List<PluginSkill> {
        val roots = ForeignPluginPaths.skillRoots(manifest["skills"], diagnostics)
        val skillRoots =
            (
                files.keys
                    .filter { it.endsWith("/SKILL.md") }
                    .map { it.removeSuffix("/SKILL.md") }
                    .filter { path ->
                        roots.any { it.isEmpty() || path == it || path.startsWith("$it/") } ||
                            manifest.isEmpty()
                    } +
                    if ("" in roots && "SKILL.md" in files) listOf("") else emptyList()
            ).distinct()
        require(skillRoots.size <= 64) { "CONNECTOR_TOO_MANY_SKILLS" }
        val names = mutableSetOf<String>()
        return skillRoots.map { root ->
            require(skillRoots.none { it != root && (root.isEmpty() || it.startsWith("$root/")) }) {
                "CONNECTOR_NESTED_SKILL"
            }
            val name = if (root.isEmpty()) manifest.string("name") ?: "skill" else root.substringAfterLast('/')
            val content =
                ForeignPluginPaths.skillContent(files, root, credentialConfigs, diagnostics, name)
            val adapted = PluginSkillMetadataAdapter.adapt(content, diagnostics, name)
            val declaredName =
                com.hilex.extensions.skills
                    .SkillLoader()
                    .importFrontmatter(adapted.getValue("SKILL.md"))
                    .first["name"] as? String
            val directory = declaredName ?: name
            require('/' !in safePath(directory)) { "CONNECTOR_INVALID_SKILL_NAME" }
            require(names.add(directory)) { "CONNECTOR_DUPLICATE_SKILL_NAME" }
            val document =
                com.hilex.extensions.skills
                    .SkillLoader()
                    .validatePackageMember(adapted.getValue("SKILL.md"), directory)
            PluginComponentAudit.skill(document, diagnostics)
            return@map PluginSkill(directory, adapted)
        }
    }

    @Suppress("ReturnCount") // unknown versions and known envelopes have distinct import outcomes
    private fun serverMap(
        config: JsonObject,
        diagnostics: MutableList<String>,
    ): JsonObject {
        if ("schemaVersion" in config) {
            if (config.string("schemaVersion") != "qwenwork.mcp/v1") {
                diagnostics += "UNSUPPORTED_MCP_SCHEMA"
                return JsonObject(emptyMap())
            }
            val dynamic = config["dynamic"] as? JsonObject
            require(dynamic != null) { "CONNECTOR_INVALID_QWENWORK_CONFIG" }
            diagnostics += "QWENWORK_CONFIG_SNAPSHOT"
            return dynamic["servers"] as? JsonObject ?: error("CONNECTOR_INVALID_QWENWORK_SERVERS")
        }
        return (config["mcpServers"] ?: config["mcp_servers"] ?: config) as? JsonObject
            ?: error("CONNECTOR_INVALID_MCP_CONFIG")
    }

    private fun portableUrl(value: String): Boolean =
        runCatching {
            val uri = URI(value)
            val transport =
                uri.scheme == "https" ||
                    (uri.scheme == "http" && uri.host?.let(PortablePluginComponents::loopback) == true)
            value.length <= 2048 && transport && !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                '$' !in value && '{' !in value && '}' !in value
        }.getOrDefault(false)

    private fun unwrap(files: Map<String, ByteArray>): Map<String, ByteArray> {
        if (MANIFESTS.any { it in files } || files.keys.any { '/' !in it }) return files
        val roots = files.keys.map { it.substringBefore('/') }.distinct()
        return if (roots.size == 1) files.mapKeys { it.key.substringAfter('/') } else files
    }

    private fun json(bytes: ByteArray): JsonObject {
        require(bytes.size <= 256 * 1024) { "CONNECTOR_CONFIG_TOO_LARGE" }
        return try {
            val text =
                Charsets.UTF_8
                    .newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(bytes))
                    .toString()
            requireJsonDepth(text)
            Json.parseToJsonElement(text) as? JsonObject
                ?: error("CONNECTOR_INVALID_JSON")
        } catch (_: IllegalArgumentException) {
            error("CONNECTOR_INVALID_JSON")
        }
    }

    private fun requireJsonDepth(text: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        text.forEach { char ->
            when {
                escaped -> {
                    escaped = false
                }

                quoted && char == '\\' -> {
                    escaped = true
                }

                char == '"' -> {
                    quoted = !quoted
                }

                !quoted && (char == '{' || char == '[') -> {
                    depth++
                    require(depth <= 32) { "CONNECTOR_JSON_DEPTH" }
                }

                !quoted && (char == '}' || char == ']') -> {
                    depth--
                }
            }
        }
    }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

    companion object {
        const val MAX_BYTES = 16 * 1024 * 1024
        const val MAX_FILE_BYTES = 4 * 1024 * 1024
        private val MANIFESTS =
            listOf(
                AGENT_PLUGIN_MANIFEST,
                ".codex-plugin/plugin.json",
                ".claude-plugin/plugin.json",
                ".codebuddy-plugin/plugin.json",
                ".workbuddy-plugin/plugin.json",
                "connector.json",
            )
        private const val AGENT_PLUGIN_MANIFEST = "plugin.json"
        private val NAME = Regex("[a-zA-Z0-9][a-zA-Z0-9_.:-]{0,127}")
        private val AUTH_FIELDS =
            setOf(
                "headers",
                "staticHeaders",
                "http_headers",
                "env_http_headers",
                "bearer_token_env_var",
                "oauth",
                "auth",
            )
        private val SERVER_FIELDS =
            AUTH_FIELDS + setOf("url", "type", "transport", "disabled", "enabled", "timeout", "defer_loading")

        internal fun validateFiles(files: Map<String, ByteArray>) {
            require(
                files.size <= 1024 && files.values.sumOf { it.size.toLong() } <= MAX_BYTES,
            ) { "CONNECTOR_TOO_LARGE" }
            files.forEach { (path, bytes) ->
                safePath(path)
                require(bytes.size <= MAX_FILE_BYTES) { "CONNECTOR_TOO_LARGE" }
                val segments = path.split('/')
                require((1 until segments.size).none { segments.take(it).joinToString("/") in files }) {
                    "CONNECTOR_FILE_DIRECTORY_COLLISION"
                }
            }
        }

        fun safePath(path: String): String {
            require(
                path.length in 1..512 && '\\' !in path && ':' !in path &&
                    path.none {
                        it.code < 32
                    },
            ) { "CONNECTOR_INVALID_PATH" }
            require(path.split('/').none { it.isEmpty() || it == "." || it == ".." }) { "CONNECTOR_PATH_TRAVERSAL" }
            return path
        }

        fun readBounded(
            input: java.io.InputStream,
            limit: Int,
        ): ByteArray {
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val count = input.read(buffer)
                if (count < 0) return output.toByteArray()
                require(output.size() + count <= limit) { "CONNECTOR_TOO_LARGE" }
                output.write(buffer, 0, count)
            }
        }

        fun digest(files: Map<String, ByteArray>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            files.toSortedMap().forEach { (name, bytes) ->
                digest.update(name.toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
                digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
                digest.update(bytes)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
