package com.hilex.extensions.mobileuse.automation

import java.nio.ByteBuffer
import java.security.MessageDigest

/** Closed platform operations; never accepts shell commands or caller-supplied image paths. */
enum class AutomationDeviceOperation { OBSERVE, SCREENSHOT, GESTURE, SNAPSHOT, NODE_ACTION, LAUNCH, GLOBAL_ACTION }

data class AutomationDeviceRequest(
    val operation: AutomationDeviceOperation,
    val target: AutomationDisplayTarget? = null,
    val strokes: List<AutomationStroke> = emptyList(),
    val wholeDisplay: Boolean = false,
    val nodeAction: AutomationNodeActionRequest? = null,
    val nodeFingerprint: String? = null,
    val launchPackage: String? = null,
    val globalAction: AutomationGlobalAction? = null,
    val background: AutomationBackgroundRoute? = null,
    val clickFieldDigests: List<Long> = emptyList(),
    val navigation: ExternalNavigation? = null,
    val pressScope: com.hilex.core.policy.AutomationSessionScope? = null,
)

data class AutomationDeviceReply(
    val status: String,
    val target: AutomationDisplayTarget? = null,
    val screenshot: AutomationScreenshot? = null,
    val action: AutomationActionResult? = null,
    val snapshot: AutomationSnapshotResult? = null,
    val navigation: ExternalNavigationReceipt? = null,
)

fun AutomationDeviceOperation.hasEffect(): Boolean =
    this in
        setOf(
            AutomationDeviceOperation.GESTURE,
            AutomationDeviceOperation.NODE_ACTION,
            AutomationDeviceOperation.LAUNCH,
            AutomationDeviceOperation.GLOBAL_ACTION,
        )

/** Shared host/remote validation. Restricted gestures cannot cross an unrelated covering window. */
@Suppress("ReturnCount") // Distinct absence, changed frame and whole-display boundaries fail closed.
fun privilegedGesturePermitted(
    request: AutomationDeviceRequest,
    current: AutomationDisplayTarget?,
    windows: List<AutomationWindowRegion>,
): Boolean {
    val target = requireNotNull(request.target)
    validateAutomationGesture(request.strokes, target, request.wholeDisplay, 10, 10_000)
    if (!target.sameWindow(current)) return false
    if (target.isWholeTaskTarget(request.wholeDisplay)) return true
    val active = windows.singleOrNull { it.windowId == target.windowId } ?: return false
    if (request.wholeDisplay) return true
    val points = request.strokes.flatMap { it.points }
    val left = points.minOf { it.x }
    val right = points.maxOf { it.x }
    val top = points.minOf { it.y }
    val bottom = points.maxOf { it.y }
    return windows.none {
        it.windowId != active.windowId && it.layer >= active.layer &&
            it.bounds.left <= right && it.bounds.right > left && it.bounds.top <= bottom && it.bounds.bottom > top
    }
}

// This order and these canonical values define the existing aggregate fingerprint.
private val privilegedFields =
    listOf<Pair<String, AutomationSnapshotNode.() -> String?>>(
        "depth" to { depth.toString() },
        "className" to { className },
        "text" to { text },
        "hintText" to { hintText },
        "isShowingHintText" to { isShowingHintText?.toString() },
        "contentDescription" to { contentDescription },
        "viewId" to { viewId },
        "bounds" to { bounds.toString() },
        "clickable" to { clickable.toString() },
        "longClickable" to { longClickable.toString() },
        "editable" to { editable.toString() },
        "scrollable" to { scrollable.toString() },
        "enabled" to { enabled.toString() },
        "range" to { range.toString() },
        "canSetProgress" to { canSetProgress.toString() },
        "redacted" to { redacted.toString() },
        "canImeEnter" to { canImeEnter.toString() },
        "checkable" to { checkable.toString() },
        "checked" to { checked.toString() },
        "selected" to { selected.toString() },
        "scrollDirections" to { scrollDirections.sortedBy { it.ordinal }.toString() },
    )

internal val privilegedClickFieldNames = privilegedFields.map { it.first }

/** Node actions bind their own semantics and geometry, not unrelated animated page content. */
fun AutomationSnapshotNode.privilegedFingerprint(): String = nodeFingerprint(privilegedFields.map { it.second(this) })

// Diagnostic only: one fixed-width digest per canonical value, never used for admission.
internal fun AutomationSnapshotNode.privilegedClickFieldDigests(): List<Long> {
    val digest = MessageDigest.getInstance("SHA-256")
    return privilegedFields.map { (_, value) -> ByteBuffer.wrap(digest.digest(value().orEmpty().toByteArray())).long }
}

internal fun changedPrivilegedClickFields(
    request: AutomationDeviceRequest,
    node: AutomationSnapshotNode,
): List<String> {
    if (request.operation != AutomationDeviceOperation.NODE_ACTION ||
        request.nodeAction?.action != AutomationNodeAction.CLICK ||
        request.clickFieldDigests.size != privilegedFields.size
    ) {
        return emptyList()
    }
    val current = node.privilegedClickFieldDigests()
    return privilegedClickFieldNames.filterIndexed { index, _ -> current[index] != request.clickFieldDigests[index] }
}

fun AutomationDisplayTarget.sameWindow(other: AutomationDisplayTarget?): Boolean = other != null && this == other

fun privilegedSemanticNodeMatches(
    request: AutomationDeviceRequest,
    current: AutomationDisplayTarget?,
    node: AutomationSnapshotNode,
): Boolean =
    request.operation == AutomationDeviceOperation.NODE_ACTION &&
        request.target?.sameWindow(current) == true && request.nodeAction?.token == node.token &&
        request.nodeFingerprint == node.privilegedFingerprint()

/** Semantic scroll needs a visible part of its container, not necessarily its keyboard-covered centre. */
fun privilegedSemanticAnchorPermitted(
    action: AutomationNodeAction,
    bounds: AutomationNodeBounds,
    target: AutomationDisplayTarget,
    permits: (Int, Int) -> Boolean,
): Boolean {
    if (action.scrollDirection == null) {
        return permits((bounds.left + bounds.right) / 2, (bounds.top + bounds.bottom) / 2)
    }
    val left = maxOf(0, bounds.left, target.bounds.left)
    val top = maxOf(0, bounds.top, target.bounds.top)
    val right = minOf(target.width, bounds.right, target.bounds.right)
    val bottom = minOf(target.height, bounds.bottom, target.bounds.bottom)
    return right > left && bottom > top &&
        listOf(1, 2, 3).any { column ->
            listOf(1, 2, 3).any { row ->
                permits(left + (right - left - 1) * column / 4, top + (bottom - top - 1) * row / 4)
            }
        }
}

/** Windowless coordinates are allowed only for a verified owned task and the full-display grant. */
internal fun AutomationDisplayTarget.isWholeTaskTarget(wholeDisplay: Boolean): Boolean =
    wholeDisplay && !semanticAvailable && windowId == -1 && taskId >= 0 && displayId > 0 && displaySession.isNotBlank()
