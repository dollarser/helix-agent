package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.VisualArtifact
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationScreenshot
import com.hilex.extensions.mobileuse.automation.AutomationStroke
import com.hilex.tools.framework.ExecutableToolCall

/** Geometry of the attached single image. The device port still validates the frame at dispatch. */
internal class ScreenshotGestureMapping private constructor(
    private val frame: String,
    private val session: String,
    private val turn: String,
    private val scope: String,
    private val bounds: AutomationNodeBounds,
    private val width: Int,
    private val height: Int,
) {
    fun resolve(
        call: ExecutableToolCall,
        token: String,
        strokes: List<AutomationStroke>,
    ): List<AutomationStroke>? {
        val sameCall = call.sessionId == session && call.turnId == turn && call.authorizationScopeRef == scope
        if (token != frame || !sameCall) return null
        return strokes.map { stroke -> stroke.copy(points = stroke.points.map(::physicalPoint)) }
    }

    private fun physicalPoint(point: AutomationPoint): AutomationPoint =
        AutomationPoint(
            physicalAxis(point.x, width, bounds.left, bounds.right),
            physicalAxis(point.y, height, bounds.top, bounds.bottom),
        )

    private fun physicalAxis(
        pixel: Float,
        size: Int,
        start: Int,
        end: Int,
    ): Float {
        require(pixel >= 0 && pixel < size)
        val mapped = (start + pixel.toDouble() * (end.toDouble() - start) / size).toFloat()
        require(mapped >= start && mapped < end)
        return mapped
    }

    companion object {
        @Suppress("ReturnCount") // Missing trusted capture or authorization facts must never create a mapping.
        fun from(
            call: ExecutableToolCall,
            capture: AutomationScreenshot,
            visual: VisualArtifact?,
            count: Int,
        ): ScreenshotGestureMapping? {
            if (count != 1 || visual == null || capture.acquisitionScopeRef != call.authorizationScopeRef) return null
            val bounds = capture.screenBounds?.takeIf { it.right > it.left && it.bottom > it.top } ?: return null
            return ScreenshotGestureMapping(
                capture.frame ?: return null,
                call.sessionId ?: return null,
                call.turnId ?: return null,
                call.authorizationScopeRef ?: return null,
                bounds,
                visual.width,
                visual.height,
            )
        }
    }
}
