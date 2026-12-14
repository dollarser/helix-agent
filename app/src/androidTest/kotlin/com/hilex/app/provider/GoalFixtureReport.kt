package com.hilex.app.provider

import org.json.JSONObject

/** Scripted providers use the goal_get receipt actually delivered to the model. */
internal fun goalFixtureReport(
    request: String,
    action: String,
    summary: String,
): String {
    val messages = JSONObject(request).getJSONArray("messages")
    val last = messages.getJSONObject(messages.length() - 1)
    check(last.getString("role") == "tool")
    val content = last.getString("content")
    check(content.startsWith("[SUCCEEDED] "))
    val goal =
        JSONObject(
            content.removePrefix("[SUCCEEDED] ").substringBefore("\nDelivery facts:"),
        ).getJSONObject("goal")
    return JSONObject()
        .put("goal_id", goal.getString("id"))
        .put("revision", goal.getLong("revision"))
        .put("action", action)
        .put("summary", summary)
        .toString()
}
