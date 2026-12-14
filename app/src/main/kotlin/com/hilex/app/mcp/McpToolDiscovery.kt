package com.hilex.app.mcp

import com.hilex.app.application.tools.SkillReadArguments
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.extensions.skills.SkillKey
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonNumbers
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.seconds

/** Exposure cache only: discovery cannot register remote tools or authorize their execution. */
internal class McpToolDiscovery(
    private val registry: ToolRegistry,
    /**
     * HXA-209 B3: the shared disabled-tool predicate (ADR section 1.1) — the SAME instance the
     * model schema and the execution entry use, so a disable is removed from search and the
     * loaded window at the same moment it is refused at the dispatcher.
     */
    private val availability: (String) -> (ToolDescriptor) -> Boolean,
    private val endpointAliases: () -> Map<String, Set<String>> = { emptyMap() },
) {
    constructor(
        registry: ToolRegistry,
        available: (String, ToolDescriptor) -> Boolean = { _, _ -> true },
    ) : this(registry, { session: String -> { descriptor -> available(session, descriptor) } })

    private data class Window(
        val tools: Set<ToolDescriptor>,
        val skillCosts: Map<ToolDescriptor, Long>,
    )

    private data class Loaded(
        val tools: List<ToolDescriptor>,
        val matches: List<ToolDescriptor>,
    )

    private val admittedWindows = LinkedHashMap<String, Window>(16, 0.75f, true)
    private val loaded = LinkedHashMap<String, Loaded>(16, 0.75f, true)

    private data class SearchTerm(
        val text: String,
        val pattern: Regex,
    )

    private data class SearchCandidate(
        val descriptor: ToolDescriptor,
        val exactName: Boolean,
        val allTerms: Boolean,
        val wholeNameHits: Int,
        val wholeTermHits: Int,
        val phraseInName: Boolean,
        val nameHits: Int,
        val matchedTerms: Int,
        val phraseInDescription: Boolean,
        val descriptionHits: Int,
    )

    @Synchronized
    fun search(
        sessionId: String,
        query: String,
        limit: Int,
        source: String? = null,
        category: String? = null,
    ): List<ToolDescriptor> {
        require(query.isNotBlank() && query.length <= 200)
        require(limit in 1..WINDOW)
        require(source == null || (source.isNotBlank() && source.length <= 200))
        require(category == null || (category.isNotBlank() && category.length <= 200))
        val normalizedQuery = query.trim().lowercase()
        val admitted = admittedWindows[sessionId]?.tools
        val catalog = latest().filter { admitted != null || !SkillReadArguments.handles(it) }
        val exact =
            catalog.filter { it.name.value.equals(normalizedQuery, ignoreCase = true) }
        val available = availability(sessionId)
        val matches =
            if (exact.isEmpty() && normalizedQuery.startsWith("mcp__")) {
                qualifiedSearch(query.trim(), catalog, limit) {
                    admitted?.contains(it) != false && ToolDiscoveryMetadata.of(it).matches(source, category) &&
                        available(it)
                }
            } else {
                val eligible = exact.ifEmpty { catalog }.filter { admitted?.contains(it) != false }
                val ranked = rank(normalizedQuery, eligible, source, category)
                selectAvailable(available, ranked, limit)
            }
        updateWorkset(sessionId, matches, available)
        while (loaded.size > MAX_SESSIONS) loaded.remove(loaded.keys.first())
        return matches
    }

    private fun rank(
        normalizedQuery: String,
        catalog: List<ToolDescriptor>,
        source: String?,
        category: String?,
    ): List<SearchCandidate> {
        val terms =
            normalizedQuery
                .split(Regex("[\\s,;]+"))
                .filter { it.isNotBlank() }
                .distinct()
                .map { term ->
                    val pattern =
                        if (term.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }) {
                            Regex("(?<![a-z0-9])${Regex.escape(term)}(?![a-z0-9])")
                        } else {
                            Regex(Regex.escape(term))
                        }
                    SearchTerm(term, pattern)
                }
        return catalog
            .filterNot { it.name.value == "tools_search" }
            .mapNotNull { tool ->
                val metadata = ToolDiscoveryMetadata.of(tool)
                if (metadata.matches(source, category)) candidate(tool, metadata, normalizedQuery, terms) else null
            }.sortedWith(
                compareByDescending<SearchCandidate> { it.exactName }
                    .thenByDescending { it.allTerms }
                    .thenByDescending { it.wholeNameHits }
                    .thenByDescending { it.wholeTermHits }
                    .thenByDescending { it.phraseInName }
                    .thenByDescending { it.nameHits }
                    .thenByDescending { it.matchedTerms }
                    .thenByDescending { it.phraseInDescription }
                    .thenByDescending { it.descriptionHits }
                    .thenBy { it.descriptor.name.value },
            )
    }

    private fun selectAvailable(
        available: (ToolDescriptor) -> Boolean,
        ranked: List<SearchCandidate>,
        limit: Int,
    ): List<ToolDescriptor> {
        // Whole-keyword matches rank first; complementary or inflected matches stay reachable.
        // Availability may read durable policy, so stop once the result window is full.
        return ranked
            .asSequence()
            .map { it.descriptor }
            .filter(available)
            .take(limit)
            .toList()
    }

    private fun updateWorkset(
        sessionId: String,
        matches: List<ToolDescriptor>,
        isAvailable: (ToolDescriptor) -> Boolean,
    ) {
        val window = admittedWindows[sessionId]
        val current = latest().filter { window?.tools?.contains(it) ?: !SkillReadArguments.handles(it) }
        val previous =
            loaded[sessionId]?.tools.orEmpty().filter {
                it !in matches && it in current && isAvailable(it)
            }
        val available =
            ToolDiscoveryWorkset.complete(matches + previous, current).filter {
                it in matches || it in previous || isAvailable(it)
            }
        loaded[sessionId] =
            if (matches.isEmpty()) {
                Loaded(previous, loaded[sessionId]?.matches.orEmpty().filter { it in previous })
            } else {
                val costs = admittedWindows[sessionId]?.skillCosts.orEmpty()
                Loaded(
                    ToolDiscoveryWorkset.retain(matches, previous, available) {
                        costs[it]
                            ?: ToolDiscoveryWorkset.bytes(it)
                    },
                    matches,
                )
            }
    }

    private fun qualifiedSearch(
        query: String,
        catalog: List<ToolDescriptor>,
        limit: Int,
        visible: (ToolDescriptor) -> Boolean,
    ): List<ToolDescriptor> {
        val aliases = endpointAliases()
        // A foreign spelling is a search hint, not a unique binding or a Dispatcher alias.
        return catalog
            .filter { tool ->
                val id = (tool.origin as? ToolOrigin.McpOrigin)?.serverId ?: return@filter false
                (aliases[id].orEmpty() + id).any { owner ->
                    tool.discovery.keywords.any { action -> query.equals("mcp__${owner}__$action", ignoreCase = true) }
                }
            }.sortedBy { it.name.value }
            .asSequence()
            .filter(visible)
            .take(limit)
            .toList()
    }

    private fun candidate(
        descriptor: ToolDescriptor,
        metadata: ToolDiscoveryMetadata,
        query: String,
        terms: List<SearchTerm>,
    ): SearchCandidate? {
        val name = descriptor.name.value.lowercase()
        val description = descriptor.description.lowercase() + " " + metadata.searchText
        val nameHits = terms.count { it.text in name }
        val descriptionHits =
            terms.count { term ->
                term.text !in name &&
                    (term.text in description || metadata.fieldNames.any { term.text in it })
            }
        val matchedTerms = nameHits + descriptionHits
        if (matchedTerms == 0) return null
        val wholeTermHits =
            terms.count { term ->
                term.pattern.containsMatchIn(name) || term.pattern.containsMatchIn(description) ||
                    metadata.fieldNames.any { term.text in it }
            }
        return SearchCandidate(
            descriptor,
            name == query,
            wholeTermHits == terms.size,
            terms.count { it.pattern.containsMatchIn(name) },
            wholeTermHits,
            query in name,
            nameHits,
            matchedTerms,
            query in description,
            descriptionHits,
        )
    }

    fun visible(
        sessionId: String,
        admitted: List<ToolDescriptor>,
        defaultNames: Set<String> = emptySet(),
        skillSelectors: Map<String, SkillKey> = emptyMap(),
    ): List<ToolDescriptor> {
        // One availability read per candidate, outside the shared discovery-window lock.
        // Execution still performs its independent live authorization check.
        val available =
            admitted
                .filter {
                    skillSelectors.isNotEmpty() || !SkillReadArguments.handles(it)
                }.filter(availability(sessionId))
        val skillCosts =
            available.filter(SkillReadArguments::handles).associateWith {
                ToolDiscoveryWorkset.bytes(it, skillSelectors)
            }
        val selected =
            synchronized(this) {
                val old = admittedWindows.put(sessionId, Window(available.toSet(), skillCosts))
                while (admittedWindows.size > MAX_SESSIONS) admittedWindows.remove(admittedWindows.keys.first())
                loaded[sessionId]
                    ?.let { recent ->
                        val current = recent.tools.filter { it in available }
                        val matches = recent.matches.filter { it in current }
                        val retained =
                            if (old?.skillCosts == skillCosts) {
                                current
                            } else {
                                ToolDiscoveryWorkset.retain(matches, current, current) {
                                    skillCosts[it]
                                        ?: ToolDiscoveryWorkset.bytes(it)
                                }
                            }
                        loaded[sessionId] = Loaded(retained, matches)
                        retained
                    }.orEmpty()
            }
        // A disable that landed while a tool was in the session window removes it here too —
        // the window replacement re-reads the same shared predicate (ADR section 1.1).
        val mcp = ToolDiscoveryWorkset.eagerMcp(available.filter { it.origin is ToolOrigin.McpOrigin })
        val local =
            available.filter {
                it.origin !is ToolOrigin.McpOrigin &&
                    (it.name.value == "tools_search" || it.name.value in defaultNames)
            }
        val discovery = local.filter { it.name.value == "tools_search" }
        // Preserve every current match and complete group; final request admission enforces capacity.
        return (discovery + selected + local + mcp)
            .distinctBy { it.name }
    }

    private fun latest(): List<ToolDescriptor> =
        registry
            .all()
            .groupBy { it.name }
            .values
            .map { it.maxBy { version -> version.version.value } }

    /** Same admitted snapshot as the schemas; capture facts before the App prompt projection. */
    fun catalog(sessionId: String): ToolSourceCatalogSnapshot? {
        val admitted = synchronized(this) { admittedWindows[sessionId]?.tools?.toList().orEmpty() }
        val groups =
            admitted
                .filter(availability(sessionId))
                .groupBy { ToolDiscoveryMetadata.of(it).source }
                .toSortedMap()
        if (groups.isEmpty()) return null
        val included = mutableListOf<ToolSourceCatalogEntry>()
        var bytes = 0
        for ((source, descriptors) in groups) {
            val versions =
                descriptors.sortedBy { it.name.value }.joinToString(
                    "\n",
                ) {
                    JsonArray(
                        listOf(
                            it.name.value,
                            it.version.value.toString(),
                            it.description,
                            it.schemaHash.hex,
                            ToolDiscoveryMetadata.of(it).category,
                            it.discovery.keywords
                                .sorted()
                                .joinToString("\n"),
                        ).map(::JsonPrimitive),
                    ).toString()
                }
            val revision =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(versions.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
            val row =
                ToolSourceCatalogEntry(
                    source,
                    descriptors.map { ToolDiscoveryMetadata.of(it).category }.distinct().sorted(),
                    revision,
                    descriptors
                        .flatMap {
                            com.hilex.app.plugin
                                .nativePluginName(it.origin)
                                ?.aliases
                                .orEmpty()
                        }.distinct(),
                )
            val size =
                row
                    .facts()
                    .toString()
                    .toByteArray(Charsets.UTF_8)
                    .size + 1
            if (bytes + size > CATALOG_BYTES) break
            included += row
            bytes += size
        }
        return ToolSourceCatalogSnapshot(included.toList(), groups.size - included.size)
    }

    fun register(
        registry: ToolRegistry,
        metadata: (ToolExecutor) -> ToolExecutor = { it },
    ) {
        val descriptor =
            ToolDescriptor(
                name = ToolName("tools_search"),
                version = ToolVersion(1),
                description =
                    "Find a missing tool by purpose (e.g. {\"query\":\"create issue\"}) or exact registered name. " +
                        "Results are ranked matches, not a catalog listing; narrow the query for a missing tool. " +
                        "Keep any requested service in the query. Choose a matching source and use its returned name " +
                        "with the schema exposed in the next model request.",
                inputSchema = Json.parseToJsonElement(INPUT).jsonObject,
                outputSchema = Json.parseToJsonElement(OUTPUT).jsonObject,
                operationClass = ToolOperationClass.READ_ONLY,
                timeout = 5.seconds,
                maxOutputBytes = 16 * 1024L,
                requiredCapabilities = emptySet(),
                idempotency = Idempotency.IDEMPOTENT,
                executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                origin = ToolOrigin.BuiltInOrigin,
                discovery = ToolDiscoveryHints(category = "tools"),
            ).withModelInputShape("additionalProperties", "limit.minimum", fieldDescriptions = true)

        registry.register(
            descriptor,
            metadata(
                object : ToolExecutor {
                    @Suppress("ReturnCount") // Cancellation and missing local context are distinct terminal results.
                    override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                        if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                        val session =
                            call.sessionId ?: return ToolExecutorResult.Failed("MCP_DISCOVERY_SESSION_REQUIRED")
                        val query =
                            call.args
                                .getValue("query")
                                .jsonPrimitive.content
                        val limit =
                            if ("limit" !in call.args) {
                                8
                            } else {
                                ToolJsonNumbers.positiveWindowOrNull(call.args["limit"], WINDOW)
                                    ?: return ToolExecutorResult.Failed(
                                        "MCP_DISCOVERY_LIMIT_INVALID",
                                        sideEffectFree = true,
                                    )
                            }
                        if (query.isBlank()) return ToolExecutorResult.Failed("MCP_DISCOVERY_QUERY_REQUIRED")
                        val matches =
                            search(
                                session,
                                query,
                                limit,
                                call.args["source"]?.jsonPrimitive?.content,
                                call.args["category"]?.jsonPrimitive?.content,
                            )
                        return ToolExecutorResult.Completed(
                            buildJsonObject {
                                put("schemaAvailability", JsonPrimitive("next_request"))
                                put("status", JsonPrimitive(if (matches.isEmpty()) "no_matches" else "matched"))
                                if (matches.isEmpty()) {
                                    put("retryHint", JsonPrimitive(noMatchHint(call)))
                                }
                                put(
                                    "tools",
                                    JsonArray(
                                        matches.map { tool ->
                                            buildJsonObject {
                                                put("name", JsonPrimitive(tool.name.value))
                                                put("description", JsonPrimitive(tool.description.take(240)))
                                                val metadata = ToolDiscoveryMetadata.of(tool)
                                                put("source", JsonPrimitive(metadata.source))
                                                put("category", JsonPrimitive(metadata.category))
                                            }
                                        },
                                    ),
                                )
                            },
                        )
                    }
                },
            ),
        )
    }

    companion object {
        const val WINDOW = 16
        private const val MAX_SESSIONS = 128
        private const val CATALOG_BYTES = 4096

        @Suppress("ktlint:standard:max-line-length", "MaxLineLength")
        private const val INPUT = """{"type":"object","properties":{"query":{"type":"string","minLength":1,"maxLength":200,"description":"Exact tool name or action and object keywords in English or Chinese. Separate terms with spaces."},"limit":{"type":"integer","minimum":1,"description":"Requested result count (default 8); at most $WINDOW matches are returned."},"source":{"type":"string","minLength":1,"maxLength":200,"description":"Exact catalog owner filter (e.g. mcp:<id>). Omit unless known. For saved/live job logs, search by the returned logReadTool name without this filter."},"category":{"type":"string","minLength":1,"maxLength":200,"description":"Exact category copied from the tool catalog. Omit to search all categories."}},"required":["query"],"additionalProperties":false}"""

        @Suppress("ktlint:standard:max-line-length", "MaxLineLength")
        private const val OUTPUT = """{"type":"object","properties":{"schemaAvailability":{"type":"string","enum":["next_request"]},"status":{"type":"string","enum":["matched","no_matches"]},"retryHint":{"type":"string","maxLength":512},"tools":{"type":"array","items":{"type":"object","properties":{"name":{"type":"string"},"description":{"type":"string"},"source":{"type":"string"},"category":{"type":"string"}},"required":["name","description","source","category"],"additionalProperties":false}}},"required":["schemaAvailability","status","tools"],"additionalProperties":false}"""
    }
}

private fun ToolDiscoveryMetadata.matches(
    source: String?,
    category: String?,
): Boolean {
    val sourceMatches = source == null || this.source == source.trim()
    val categoryMatches = category == null || this.category.equals(category.trim(), ignoreCase = true)
    return sourceMatches && categoryMatches
}

private fun noMatchHint(call: ExecutableToolCall): String =
    if (call.args
            .getValue("query")
            .jsonPrimitive.content
            .trim()
            .startsWith("mcp__", ignoreCase = true)
    ) {
        "No visible tool matched this qualified name and its filters. Check the spelling. " +
            "Keep the requested service when retrying; omit category if it was only a search aid."
    } else if ("source" in call.args) {
        "Check the source against the catalog. Keep the requested source and try another action keyword " +
            "or omit an optional category."
    } else if ("category" in call.args) {
        "Check the category against the catalog. If it was only a search aid, retry without category " +
            "and keep any requested service in the query."
    } else {
        "Try a shorter purpose, parameter or exact tool name. Keep any service the user specified."
    }
