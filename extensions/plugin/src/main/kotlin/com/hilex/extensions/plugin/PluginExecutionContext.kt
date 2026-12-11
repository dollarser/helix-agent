package com.hilex.extensions.plugin

import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.UserScope
import com.hilex.extensions.skills.SkillSource
import com.hilex.tools.framework.ToolDescriptor

/** Trusted native contributions. Actual execution must still pass the normal Dispatcher. */
data class PluginExecutionContext(
    val scope: UserScope?,
    val dataOrigin: DataOrigin,
)

fun PluginRegistry.executionContext(
    descriptor: ToolDescriptor?,
    sessionId: String,
): PluginExecutionContext? =
    descriptor?.let { tool ->
        runtime(tool)
            ?.takeIf {
                it in selectedRuntimes(sessionId)
            }?.let { PluginExecutionContext(it.scopeFor(tool, sessionId), it.dataOrigin) }
    }

/** Immutable external content facts. Required means budget retention, never trust or authority. */
sealed interface PluginContentContribution {
    data class RequiredInstructions(
        val owner: NativePluginState,
        val text: String,
        val contentHash: String,
    ) : PluginContentContribution

    data class SkillCatalog(
        val key: com.hilex.extensions.skills.SkillKey,
        val description: String,
        val owner: NativePluginState? = null,
        val selected: Boolean = owner != null,
    ) : PluginContentContribution

    /** Body and already accepted user arguments must be retained/omitted together. */
    data class ActivatedSkill(
        val key: com.hilex.extensions.skills.SkillKey,
        val body: String,
        val acceptedArguments: String,
        val owners: List<NativePluginState>,
    ) : PluginContentContribution
}

/** Same snapshot eligibility as skills_read; no frontmatter grants ambient discovery. */
fun PluginRegistry.contentContributions(
    repository: com.hilex.extensions.skills.SkillRepository,
    sessionId: String,
    turnId: String? = null,
): List<PluginContentContribution> {
    val eligibleItems =
        repository
            .listForModel(sessionId, turnId)
            .filter { it.enabled }
    val eligible = eligibleItems.map { it.key }.toSet()
    val owners = selectedContentOwners(sessionId)

    fun key(document: com.hilex.extensions.skills.SkillDocument) =
        document.catalogEntry.let {
            com.hilex.extensions.skills
                .SkillKey(it.source, it.name, it.contentHash, it.ownerId)
        }
    return buildList {
        owners.forEach { (owner, plugin) ->
            plugin.requiredInstructions.takeIf { it.isNotBlank() }?.let { text ->
                val hash =
                    java.security.MessageDigest
                        .getInstance("SHA-256")
                        .digest(text.toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it) }
                add(PluginContentContribution.RequiredInstructions(owner, text, hash))
            }
        }
        repository.list(sessionId).filter { it.enabled && it.key in eligible }.forEach { item ->
            val document = repository.inspect(item.key)
            item.catalogContribution(document)?.let(::add)
        }
        owners.forEach { (owner, _) ->
            eligibleItems
                .filter {
                    it.key.source == SkillSource.BUILT_IN &&
                        it.key.ownerId == owner.pluginId
                }.forEach { item ->
                    add(PluginContentContribution.SkillCatalog(item.key, item.description, owner))
                }
        }
        turnId?.let { turn ->
            repository
                .activatedContent(sessionId, turn)
                .distinctBy { it.key to it.arguments }
                .forEach { (skillKey, document, arguments) ->
                    add(
                        PluginContentContribution.ActivatedSkill(
                            skillKey,
                            document.body,
                            arguments,
                            owners
                                .filter { (_, plugin) ->
                                    plugin.scopedSkills().any { key(it) == skillKey }
                                }.map { it.first },
                        ),
                    )
                }
        }
    }
}

fun PluginRegistry.preferredTools(sessionId: String): Set<String> =
    selectedRuntimes(sessionId)
        .flatMap {
            it.preferredTools
        }.toSet()

fun PluginRegistry.imageScopes(sessionId: String): List<UserScope> =
    selectedRuntimes(sessionId).mapNotNull {
        it.imageScope(sessionId)
    }

/** Native contribution evaluated only at a normal final answer with its exact exposed binding. */
interface PluginResponseReview {
    fun reviewInstructions(
        sessionId: String,
        calls: List<PluginReviewCall>,
    ): PluginReviewOffer?
}

data class PluginReviewOffer(
    val instructions: String,
    val documentPath: String,
    val tools: Set<String>,
)

data class PluginReviewCall(
    val name: String,
    val succeeded: Boolean,
    val arguments: String,
    val result: () -> String?,
)

fun PluginRegistry.responseReviews(sessionId: String): List<Pair<String, PluginResponseReview>> =
    selectedRuntimes(sessionId).mapNotNull { plugin ->
        (plugin as? PluginResponseReview)?.takeIf { plugin.configurationError() == null }?.let {
            com.hilex.tools.framework
                .bindingOwner("plugin", plugin.manifest.name) to it
        }
    }
