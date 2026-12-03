package com.helix.core.storage.scheduled

import org.json.JSONObject

object ScheduledRuleSnapshot {
    fun encode(rule: ScheduledAgentRule): String =
        JSONObject()
            .put("id", rule.id)
            .put("title", rule.title)
            .put("prompt", rule.prompt)
            .put("scope", rule.scopeJson)
            .put("scopeHash", rule.scopeHash)
            .put("sessionId", rule.sessionId)
            .put("localTime", rule.localTime)
            .put("zone", rule.zone)
            .put("repeat", rule.repeat)
            .put("revision", rule.revision)
            .put("creator", rule.creator)
            .toString()

    fun decode(value: String): ScheduledAgentRule {
        val rule = JSONObject(value)
        return ScheduledAgentRule(
            rule.getString("id"),
            rule.getString("title"),
            rule.getString("prompt"),
            rule.getString("scope"),
            rule.getString("scopeHash"),
            rule.getString("sessionId"),
            rule.getString("localTime"),
            rule.getString("zone"),
            rule.getString("repeat"),
            revision = rule.getLong("revision"),
            creator = rule.getString("creator"),
        )
    }
}
