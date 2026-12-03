package com.hilex.app.backup

import android.content.Context
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Private journal of the stores replaced by a restore, including their device-local keys. */
internal object LocalRollbackPreferences {
    fun capture(context: Context): JsonObject =
        JsonObject(
            PortablePreferences.replacedStores.associateWith { name ->
                val entries = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
                JsonObject(entries.mapValues { (_, value) -> encode(value) })
            },
        )

    private fun encode(value: Any?): JsonArray {
        val (type, data) =
            when (value) {
                is String -> "string" to JsonPrimitive(value)
                is Boolean -> "boolean" to JsonPrimitive(value)
                is Int -> "int" to JsonPrimitive(value)
                is Long -> "long" to JsonPrimitive(value)
                is Float -> "floatBits" to JsonPrimitive(value.toRawBits())
                is Set<*> -> "stringSet" to JsonArray(value.map { JsonPrimitive(it as String) })
                else -> error("ROLLBACK_PREFERENCE_TYPE")
            }
        return JsonArray(listOf(JsonPrimitive(type), data))
    }

    @android.annotation.SuppressLint("UseKtx") // Rollback completes only after synchronous persistence.
    fun restore(
        context: Context,
        snapshot: JsonObject,
    ) {
        require(snapshot.keys == PortablePreferences.replacedStores)
        snapshot.forEach { (name, entries) ->
            val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            (entries as JsonObject).forEach { (key, entry) ->
                val pair = entry as JsonArray
                require(pair.size == 2)
                val data = pair[1]
                when (pair[0].jsonPrimitive.content) {
                    "string" -> {
                        editor.putString(key, data.jsonPrimitive.content)
                    }

                    "boolean" -> {
                        editor.putBoolean(key, data.jsonPrimitive.boolean)
                    }

                    "int" -> {
                        editor.putInt(key, data.jsonPrimitive.int)
                    }

                    "long" -> {
                        editor.putLong(key, data.jsonPrimitive.long)
                    }

                    "floatBits" -> {
                        editor.putFloat(key, Float.fromBits(data.jsonPrimitive.int))
                    }

                    "stringSet" -> {
                        editor.putStringSet(
                            key,
                            (data as JsonArray).map { it.jsonPrimitive.content }.toSet(),
                        )
                    }

                    else -> {
                        error("ROLLBACK_PREFERENCE_TYPE")
                    }
                }
            }
            check(editor.commit()) { "RESTORE_RESTART_REQUIRED" }
        }
    }
}
