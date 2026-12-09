package com.hilex.app.mcp

import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.core.agent.ModelInputEstimate
import com.hilex.core.model.ToolName
import com.hilex.extensions.skills.SkillKey
import com.hilex.tools.framework.ToolDescriptor

/** Exposure-only byte budgets. New discoveries remain complete; context admission is authoritative. */
internal object ToolDiscoveryWorkset {
    private const val RECENT_SCHEMA_BYTES = 64 * 1024L
    private const val EAGER_MCP_BYTES = 16 * 1024L

    /** Includes path guidance and presentation metadata through the actual request projection. */
    fun bytes(
        tool: ToolDescriptor,
        skillSelectors: Map<String, SkillKey> = emptyMap(),
    ): Long = ModelInputEstimate.toolBytes(ToolModelSchemaProjection.project(tool, skillSelectors))

    fun retain(
        matches: List<ToolDescriptor>,
        previous: List<ToolDescriptor>,
        available: List<ToolDescriptor>,
        projectedCost: (ToolDescriptor) -> Long = { bytes(it) },
    ): List<ToolDescriptor> {
        val selected = complete(matches, available).toMutableList()
        val costs = mutableMapOf<ToolDescriptor, Long>()

        fun cost(tool: ToolDescriptor): Long = costs.getOrPut(tool) { projectedCost(tool) }
        var used = selected.sumOf(::cost)
        previous.forEach { tool ->
            val group = complete(listOf(tool), available).filter { it !in selected }
            val groupCost = group.sumOf(::cost)
            if (used + groupCost <= RECENT_SCHEMA_BYTES) {
                selected += group
                used += groupCost
            }
        }
        return selected
    }

    fun eagerMcp(tools: List<ToolDescriptor>): List<ToolDescriptor> {
        val selected = mutableListOf<ToolDescriptor>()
        var remaining = EAGER_MCP_BYTES
        tools.groupBy { ToolDiscoveryMetadata.of(it).source }.toSortedMap().values.forEach { group ->
            // Use the same framing estimate as final admission, without projecting oversized catalogs.
            val lowerBound =
                group.sumOf {
                    ModelInputEstimate.toolBytes(it.description, it.modelInputSchema.toString())
                }
            if (lowerBound <= remaining) {
                val cost = group.sumOf(::bytes)
                if (cost <= remaining) {
                    selected += group
                    remaining -= cost
                }
            }
        }
        return selected
    }

    /** Expand only the admitted snapshot. A declaration neither enables nor executes its companions. */
    fun complete(
        matches: List<ToolDescriptor>,
        available: List<ToolDescriptor>,
    ): List<ToolDescriptor> {
        val selected = linkedMapOf<ToolName, ToolDescriptor>()
        val pending = ArrayDeque(matches.filter { it in available })
        while (pending.isNotEmpty()) {
            val tool = pending.removeFirst()
            if (selected.putIfAbsent(tool.name, tool) != null) continue
            pending.addAll(
                available.filter { candidate ->
                    candidate.origin == tool.origin && candidate.name in tool.discoveryCompanions &&
                        candidate.name !in selected
                },
            )
        }
        return selected.values.toList()
    }
}
