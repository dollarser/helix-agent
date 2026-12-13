package com.hilex.app.plugin

import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillListItem

/** Portable dependency identity, distinct from a local installation UUID or execution grant. */
internal fun expertPluginReference(plugin: InstalledPlugin): String =
    plugin.native?.let { "native:${it.pluginId}" } ?: "package:${plugin.hash}"

internal fun expertSkillReference(key: SkillKey): String = "${key.source.name}/${key.ownerId}/${key.name}"

data class ExpertAbilityChoice(
    val reference: String,
    val name: String,
    val available: Boolean,
    val pluginName: PluginName? = null,
)

fun PluginService.expertPluginChoices(): List<ExpertAbilityChoice> =
    list().groupBy(::expertPluginReference).map { (ref, records) ->
        val record = records.first()
        ExpertAbilityChoice(
            ref,
            record.name,
            records.size == 1 && record.enabled && componentReadiness(record).ready > 0,
            record.pluginName(),
        )
    }

fun PluginService.expertSkillChoices(): List<ExpertAbilityChoice> = expertSkillChoices(expertSkills())

internal fun expertSkillChoices(skills: List<SkillListItem>): List<ExpertAbilityChoice> {
    val counts = skills.groupingBy { it.key.name }.eachCount()
    return skills.map { skill ->
        val key = skill.key
        val name =
            if (counts.getValue(key.name) > 1) {
                "${key.name} (${listOf(key.source.name, key.ownerId).filter(String::isNotEmpty).joinToString(" · ")})"
            } else {
                key.name
            }
        ExpertAbilityChoice(expertSkillReference(key), name, skill.invocation.modelInvocable)
    }
}
