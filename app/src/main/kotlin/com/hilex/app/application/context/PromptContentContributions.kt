package com.hilex.app.application.context

import com.hilex.app.application.tools.SkillReadArguments
import com.hilex.app.application.tools.qualifiedSelector
import com.hilex.app.mcp.ToolSourceCatalogSnapshot
import com.hilex.app.plugin.PluginReadinessContext
import com.hilex.app.plugin.requestSummary
import com.hilex.core.agent.PromptContentIdentity
import com.hilex.core.agent.PromptContentOwner
import com.hilex.core.agent.PromptContentReadReference
import com.hilex.core.agent.PromptContentRetention
import com.hilex.core.agent.PromptScope
import com.hilex.core.agent.PromptSection
import com.hilex.core.agent.PromptSource
import com.hilex.extensions.plugin.NativePluginState
import com.hilex.extensions.plugin.PluginContentContribution
import com.hilex.extensions.skills.SkillKey
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest

/** App maps extension facts to the single Core prompt registry; no extension imports Core orchestration. */
internal object PromptContentContributions {
    fun sections(
        contributions: List<PluginContentContribution>,
        catalog: ToolSourceCatalogSnapshot?,
        readiness: PluginReadinessContext?,
        availableTools: Set<String>,
        selectors: Map<String, SkillKey> =
            SkillReadArguments.selectors(
                contributions.mapNotNull {
                    when (it) {
                        is PluginContentContribution.SkillCatalog -> it.key
                        is PluginContentContribution.ActivatedSkill -> it.key
                        is PluginContentContribution.RequiredInstructions -> null
                    }
                },
                contributions.filterIsInstance<PluginContentContribution.ActivatedSkill>().map { it.key }.toSet(),
            ),
    ): List<PromptSection> =
        buildList {
            val names = selectors.entries.associate { (name, key) -> key to name }
            val catalogs =
                contributions
                    .filterIsInstance<PluginContentContribution.SkillCatalog>()
                    .filter { it.key in names }
                    .groupBy { it.key to it.description }
            contributions.forEach { item ->
                when (item) {
                    is PluginContentContribution.RequiredInstructions -> {
                        add(requiredInstructions(item))
                    }

                    is PluginContentContribution.ActivatedSkill -> {
                        add(activatedSkill(item, availableTools, names[item.key]))
                    }

                    is PluginContentContribution.SkillCatalog -> {
                        Unit
                    }
                }
            }
            catalogs.values.forEach { equivalent ->
                val item = equivalent.first()
                val owners = equivalent.mapNotNull { it.owner }.distinct()
                add(skillCatalog(item, names.getValue(item.key), availableTools, owners))
            }
            catalog?.let { addAll(catalogSections(it, availableTools)) }
            readiness?.let { addAll(readinessSections(it)) }
        }

    private fun requiredInstructions(item: PluginContentContribution.RequiredInstructions): PromptSection {
        val owner = item.owner
        return section(
            kind = "plugin.required",
            order = -1750,
            key = owner.pluginId,
            content = "[PLUGIN GUIDANCE ${owner.pluginId}]\n${item.text}\n[/PLUGIN GUIDANCE]",
            identity =
                PromptContentIdentity(
                    owner = owner.pluginId,
                    revision = item.contentHash,
                    owners = listOf(owner.identity()),
                ),
        )
    }

    private fun skillCatalog(
        item: PluginContentContribution.SkillCatalog,
        selector: String,
        availableTools: Set<String>,
        owners: List<NativePluginState>,
    ): PromptSection {
        val key = item.key
        val payload =
            buildJsonObject {
                put("name", selector)
                put("description", item.description)
            }
        return section(
            "skill.catalog",
            -1749,
            key.qualifiedSelector() + ":" + hash(item.description),
            "[SKILL CATALOG]\n$payload\n[/SKILL CATALOG]",
            PromptContentIdentity(
                "skills:${key.source}",
                "unversioned",
                key.qualifiedSelector(),
                owners.map { it.identity() },
            ),
            priority = 100,
            readReference = readReference(availableTools, selector),
        )
    }

    private fun activatedSkill(
        item: PluginContentContribution.ActivatedSkill,
        availableTools: Set<String>,
        selector: String?,
    ): PromptSection {
        val key = item.key
        val content =
            "[SKILL ${selector ?: key.qualifiedSelector()}]\n${item.body}\n" +
                "[USER SKILL ARGUMENTS]\n${item.acceptedArguments}\n[/USER SKILL ARGUMENTS]\n[/SKILL]"
        return section(
            "skill.activation",
            -1748,
            key.qualifiedSelector() + ":" + hash(item.acceptedArguments),
            content,
            PromptContentIdentity(
                "skills:${key.source}",
                "unversioned",
                key.qualifiedSelector(),
                item.owners.map { it.identity() },
            ),
            readReference = readReference(availableTools, selector),
        )
    }

    private fun catalogSections(
        snapshot: ToolSourceCatalogSnapshot,
        availableTools: Set<String>,
    ): List<PromptSection> =
        buildList {
            snapshot.entries.forEach { entry ->
                add(
                    section(
                        "tool.catalog",
                        -1747,
                        entry.source,
                        "[TOOL SOURCES: metadata only, not authorization]\n${entry.facts()}\n" +
                            (
                                if (snapshot.omittedAtAcquisition == 0 && entry == snapshot.entries.first()) {
                                    catalogReadHint(availableTools)
                                } else {
                                    ""
                                }
                            ) + "[/TOOL SOURCES]",
                        PromptContentIdentity(entry.source, entry.revision),
                        priority =
                            if (snapshot.omittedAtAcquisition == 0 &&
                                entry == snapshot.entries.first()
                            ) {
                                101
                            } else {
                                100
                            },
                    ),
                )
            }
            if (snapshot.omittedAtAcquisition > 0) {
                add(
                    section(
                        "tool.catalog.omissions",
                        -1747,
                        "acquisition",
                        "Tool source acquisition omitted ${snapshot.omittedAtAcquisition} rows. " +
                            catalogReadHint(availableTools),
                        PromptContentIdentity("tool-directory", "bounded-acquisition"),
                        priority = 101,
                    ),
                )
            }
        }

    private fun readinessSections(snapshot: PluginReadinessContext): List<PromptSection> =
        buildList {
            add(
                section(
                    "plugin.readiness.summary",
                    -1746,
                    "acquisition",
                    snapshot.acquisitionSummary().toString(),
                    PromptContentIdentity("plugin-readiness", "acquisition"),
                    priority = 70,
                ),
            )
            snapshot.plugins.forEach { plugin ->
                add(
                    section(
                        "plugin.readiness",
                        -1746,
                        plugin.pluginId,
                        "[PLUGIN READINESS]\n${plugin.requestSummary()}\n[/PLUGIN READINESS]",
                        PromptContentIdentity(plugin.pluginId, plugin.revision.toString()),
                        priority = if (plugin.selected) 80 else 20,
                    ),
                )
            }
        }

    private fun catalogReadHint(tools: Set<String>): String =
        if ("tools_search" in tools) {
            "Use tools_search for callable schemas when relevant; results remain subject to policy.\n"
        } else {
            "Only the current request's callable schemas are available.\n"
        }

    private fun section(
        kind: String,
        order: Int,
        key: String,
        content: String,
        identity: PromptContentIdentity,
        priority: Int? = null,
        readReference: PromptContentReadReference? = null,
    ): PromptSection =
        PromptSection(
            name = "$kind.${hash(key).take(24)}",
            order = order,
            scope = PromptScope.SKILL,
            source = PromptSource.EXTERNAL_CONTENT,
            retention = if (priority != null) PromptContentRetention.OPTIONAL else PromptContentRetention.REQUIRED,
            priority = priority ?: 0,
            identity = identity,
            readReference = readReference,
        ) { content }

    private fun hash(value: String): String =
        MessageDigest
            .getInstance(
                "SHA-256",
            ).digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

private fun NativePluginState.identity() = PromptContentOwner(pluginId, runtimeId, version, revision, fingerprint)

private fun readReference(
    tools: Set<String>,
    selector: String?,
): PromptContentReadReference? =
    if ("skills_read" in tools && selector != null) {
        PromptContentReadReference("skills_read", buildJsonObject { put("skill", selector) }.toString())
    } else {
        null
    }
