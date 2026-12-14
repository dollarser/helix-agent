package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationGesturePatterns
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationStroke
import com.hilex.tools.framework.ToolJsonNumbers
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object AutomationGesturePatternInput {
    private val required =
        mapOf(
            "double_tap" to setOf("center"),
            "drag" to setOf("from", "to", "durationMs"),
            "pinch" to setOf("center", "span", "scale", "durationMs"),
            "rotate" to setOf("center", "span", "degrees", "durationMs"),
            "paths" to setOf("strokes"),
        )
    val point =
        AutomationToolSchemas.obj(
            mapOf("x" to AutomationToolSchemas.number(), "y" to AutomationToolSchemas.number()),
            listOf("x", "y"),
        )

    fun schema(): JsonObject =
        with(AutomationToolSchemas) {
            val stroke =
                obj(
                    mapOf("points" to array(point, 512), "startMs" to integer(0), "durationMs" to integer(1)),
                    listOf("points", "startMs", "durationMs"),
                )
            obj(
                mapOf(
                    "kind" to
                        JsonObject(
                            mapOf(
                                "type" to JsonPrimitive("string"),
                                "enum" to JsonArray(required.keys.map(::JsonPrimitive)),
                            ),
                        ),
                    "from" to point,
                    "to" to point,
                    "center" to point,
                    "durationMs" to integer(1, 10_000),
                    "holdMs" to integer(0, 9999),
                    "span" to number(),
                    "scale" to number(),
                    "degrees" to number(),
                    "strokes" to array(stroke, 20),
                ),
                listOf("kind"),
            )
        }

    fun parse(
        name: String,
        args: JsonObject,
    ): List<AutomationStroke> =
        if (name == AutomationDeviceTools.SWIPE) {
            require((args.keys - "frame") == setOf("from", "to"))
            AutomationGesturePatterns.drag(args.point("from"), args.point("to"), 300)
        } else {
            require((args.keys - "frame") == setOf("gesture"))
            strokes(args.getValue("gesture").jsonObject)
        }

    private fun strokes(gesture: JsonObject): List<AutomationStroke> {
        val kind = requireNotNull(gesture["kind"]).jsonPrimitive.content
        val fields = requireNotNull(required[kind]) + "kind"
        val optional = if (kind == "drag") setOf("holdMs") else emptySet()
        require(gesture.keys.containsAll(fields) && (gesture.keys - fields - optional).isEmpty())
        return when (kind) {
            "paths" -> {
                paths(gesture.getValue("strokes").jsonArray)
            }

            "double_tap" -> {
                AutomationGesturePatterns.doubleTap(gesture.point("center"))
            }

            "drag" -> {
                AutomationGesturePatterns.drag(
                    gesture.point("from"),
                    gesture.point("to"),
                    gesture.time("durationMs"),
                    if ("holdMs" in gesture) gesture.time("holdMs") else 0L,
                )
            }

            "pinch" -> {
                AutomationGesturePatterns.pinch(
                    gesture.point("center"),
                    gesture.gestureNumber("span"),
                    gesture.gestureNumber("scale"),
                    gesture.time("durationMs"),
                )
            }

            else -> {
                AutomationGesturePatterns.rotate(
                    gesture.point("center"),
                    gesture.gestureNumber("span"),
                    gesture.gestureNumber("degrees"),
                    gesture.time("durationMs"),
                )
            }
        }
    }

    private fun paths(strokes: JsonArray): List<AutomationStroke> {
        require(strokes.size in 1..20)
        return strokes.map { value ->
            val stroke = value.jsonObject
            require(stroke.keys == setOf("points", "startMs", "durationMs"))
            val points = stroke.getValue("points").jsonArray
            val start = stroke.time("startMs")
            val duration = stroke.time("durationMs")
            require(points.size in 1..512 && start >= 0 && duration > 0 && start <= Long.MAX_VALUE - duration)
            AutomationStroke(points.map { it.jsonObject.gesturePoint() }, start, duration)
        }
    }

    private fun JsonObject.time(key: String) = requireNotNull(ToolJsonNumbers.longOrNull(this[key]))

    private fun JsonObject.point(key: String) = requireNotNull(this[key]).jsonObject.gesturePoint()
}

internal fun JsonObject.gesturePoint(): AutomationPoint {
    require(keys == setOf("x", "y"))
    return AutomationPoint(gestureNumber("x"), gestureNumber("y"))
}

private fun JsonObject.gestureNumber(key: String): Float =
    requireNotNull(ToolJsonNumbers.decimalOrNull(this[key])).toFloat().also { require(it.isFinite()) }
