package com.hilex.extensions.mobileuse.automation

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.hilex.extensions.mobileuse.R

internal class AutomationNodeActionExecutor(
    private val tokenRegistry: NodeTokenRegistry,
    private val sensitiveTargetPolicy: SensitiveAutomationTargetPolicy = SensitiveAutomationTargetPolicy,
    private val sensitiveSemanticPolicy: SensitiveAutomationSemanticPolicy =
        SensitiveAutomationSemanticPolicy,
    private val dispatchAllowed: () -> Boolean = { true },
) {
    @Suppress("ReturnCount")
    fun execute(
        root: SnapshotNode?,
        session: ActiveAutomationSession,
        generation: Long,
        request: AutomationNodeActionRequest,
        stillCurrent: () -> Boolean = { true },
    ): AutomationActionResult {
        if (request.token.length != TOKEN_HEX_LENGTH) {
            root?.recycleSafely()
            return result(AutomationActionStatus.TOKEN_UNKNOWN)
        }
        val lookup = tokenRegistry.lookup(request.token)
        if (lookup.status != NodeTokenLookupStatus.VALID) {
            root?.recycleSafely()
            return result(
                if (lookup.status == NodeTokenLookupStatus.RETIRED) {
                    AutomationActionStatus.STALE_TOKEN
                } else {
                    AutomationActionStatus.TOKEN_UNKNOWN
                },
            )
        }
        val binding = checkNotNull(lookup.binding)
        if (root == null) return result(AutomationActionStatus.UNSUPPORTED_UI)

        val targetNode =
            root.walkOwned(binding.path)
                ?: return result(AutomationActionStatus.STALE_TOKEN)
        return try {
            val observed = targetNode.observe()
            validateObservedTarget(observed, session, generation, binding)?.let(::result)
                ?: executeValidated(targetNode, observed, request) {
                    stillCurrent() && tokenRegistry.lookup(request.token).binding == binding
                }
        } catch (_: RuntimeException) {
            result(AutomationActionStatus.UNSUPPORTED_UI)
        } finally {
            targetNode.recycleSafely()
        }
    }

    private fun validateObservedTarget(
        observed: ObservedSnapshotNode,
        session: ActiveAutomationSession,
        generation: Long,
        binding: NodeTokenBinding,
    ): AutomationActionStatus? =
        when {
            observed.packageName != binding.packageName || observed.windowId != binding.windowId -> {
                AutomationActionStatus.TARGET_CHANGED
            }

            !session.scope.permitsPackage(binding.packageName) -> {
                AutomationActionStatus.TARGET_NOT_ALLOWLISTED
            }

            (
                !session.scope.allApplications &&
                    sensitiveTargetPolicy.isDeniedPackage(binding.packageName, session.allowSystemSettings)
            ) ||
                observed.password ||
                observed.accessibilityDataSensitive -> {
                AutomationActionStatus.SENSITIVE_UI
            }

            generation != binding.generation -> {
                AutomationActionStatus.STALE_TOKEN
            }

            observed.fingerprint(binding.packageName, binding.windowId, binding.path) !=
                binding.fingerprint -> {
                AutomationActionStatus.STALE_TOKEN
            }

            else -> {
                null
            }
        }

    @Suppress("ReturnCount")
    private fun executeValidated(
        node: SnapshotNode,
        observed: ObservedSnapshotNode,
        request: AutomationNodeActionRequest,
        stillCurrent: () -> Boolean,
    ): AutomationActionResult {
        if (!observed.visibleToUser) return result(AutomationActionStatus.ACTION_NOT_SUPPORTED)
        argumentFailure(observed, request)?.let { return result(it) }
        if (sensitiveSemanticPolicy.isDenied(observed, request.action)) {
            return result(AutomationActionStatus.SENSITIVE_UI)
        }
        val needsIme = request.action == AutomationNodeAction.IME_ENTER
        observed.imeFailure(needsIme, stillCurrent)?.let { return result(it) }
        val actionAndArguments =
            if (request.action == AutomationNodeAction.IME_ENTER) {
                null
            } else {
                actionAndArguments(observed, request)
                    ?: return result(AutomationActionStatus.ACTION_NOT_SUPPORTED)
            }
        if (!stillCurrent()) return result(AutomationActionStatus.STALE_TOKEN)
        return try {
            val receipt =
                performPlatformAutomationAction(dispatchAllowed) {
                    if (needsIme) node.imeEnter() else dispatchNodeAction(node, request, actionAndArguments)
                }
            if (receipt.status == AutomationActionStatus.ACTION_FAILED && request.action in fieldActions) {
                result(AutomationActionStatus.PLATFORM_REJECTED)
            } else if (receipt.status == AutomationActionStatus.SUCCEEDED && request.action in readbackActions) {
                readback(receipt, node, observed, request, stillCurrent)
            } else {
                receipt
            }
        } finally {
            // Every attempted action requires a new observation, including lost acknowledgements.
            tokenRegistry.invalidate()
        }
    }

    // Keep a known dispatch even if the target disappears or its value becomes unreadable.
    private fun readback(
        receipt: AutomationActionResult,
        node: SnapshotNode,
        original: ObservedSnapshotNode,
        request: AutomationNodeActionRequest,
        stillCurrent: () -> Boolean,
    ): AutomationActionResult =
        try {
            if (!stillCurrent() || !dispatchAllowed() || !node.canReadBack(original)) {
                receipt
            } else {
                val read = node.fieldReceipt(request, receipt)
                if (stillCurrent() && dispatchAllowed()) read else receipt
            }
        } catch (_: RuntimeException) {
            receipt
        }

    private fun argumentFailure(
        observed: ObservedSnapshotNode,
        request: AutomationNodeActionRequest,
    ): AutomationActionStatus? =
        when (request.action) {
            AutomationNodeAction.SET_TEXT -> {
                when {
                    request.text == null || request.text.length > MAX_SET_TEXT -> {
                        AutomationActionStatus.INVALID_ARGUMENT
                    }

                    !observed.enabled || !observed.editable -> {
                        AutomationActionStatus.NOT_EDITABLE
                    }

                    else -> {
                        null
                    }
                }
            }

            AutomationNodeAction.SET_PROGRESS -> {
                observed.progressFailure(request.progress)
            }

            else -> {
                null
            }
        }

    private fun dispatchNodeAction(
        node: SnapshotNode,
        request: AutomationNodeActionRequest,
        actionAndArguments: Pair<Int, Bundle?>?,
    ): Boolean =
        when (request.action) {
            AutomationNodeAction.SET_PROGRESS -> {
                node.setProgress(requireNotNull(request.progress).toFloat())
            }

            AutomationNodeAction.SET_TEXT -> {
                node.setText(requireNotNull(request.text))
            }

            else -> {
                val platformAction = checkNotNull(actionAndArguments)
                node.performAction(platformAction.first, platformAction.second)
            }
        }

    @Suppress("CyclomaticComplexMethod", "ComplexCondition")
    private fun actionAndArguments(
        observed: ObservedSnapshotNode,
        request: AutomationNodeActionRequest,
    ): Pair<Int, Bundle?>? =
        when (request.action) {
            AutomationNodeAction.CLICK -> {
                AccessibilityNodeInfo.ACTION_CLICK.takeIf { observed.enabled && observed.clickable }?.to(null)
            }

            AutomationNodeAction.LONG_CLICK -> {
                AccessibilityNodeInfo.ACTION_LONG_CLICK
                    .takeIf { observed.enabled && observed.longClickable }
                    ?.to(null)
            }

            AutomationNodeAction.SET_TEXT -> {
                val text = request.text
                if (observed.enabled && observed.editable && text != null && text.length <= MAX_SET_TEXT) {
                    AccessibilityNodeInfo.ACTION_SET_TEXT to null
                } else {
                    null
                }
            }

            AutomationNodeAction.IME_ENTER -> {
                null
            }

            AutomationNodeAction.SET_PROGRESS -> {
                val progress = request.progress
                if (observed.enabled && observed.canSetProgress && progress != null &&
                    observed.range?.accepts(progress) == true
                ) {
                    android.R.id.accessibilityActionSetProgress to null
                } else {
                    null
                }
            }

            AutomationNodeAction.SCROLL_FORWARD, AutomationNodeAction.SCROLL_BACKWARD,
            AutomationNodeAction.SCROLL_UP, AutomationNodeAction.SCROLL_DOWN,
            AutomationNodeAction.SCROLL_LEFT, AutomationNodeAction.SCROLL_RIGHT,
            -> {
                request.action.scrollDirection
                    ?.takeIf { it in observed.availableScrollDirections }
                    ?.platformAction
                    ?.to(null)
            }
        }

    @Suppress("ReturnCount")
    private fun SnapshotNode.walkOwned(path: List<Int>): SnapshotNode? {
        var current: SnapshotNode? = this
        for (index in path) {
            val parent = current ?: return null
            val child =
                try {
                    parent.childAt(index)
                } catch (_: RuntimeException) {
                    null
                }
            parent.recycleSafely()
            current = child
            if (current == null) return null
        }
        return current
    }

    private fun SnapshotNode.recycleSafely() {
        try {
            recycle()
        } catch (_: RuntimeException) {
            // A platform recycle failure never upgrades an action to success.
        }
    }

    private fun result(status: AutomationActionStatus) = AutomationActionResult(status)

    companion object {
        private const val TOKEN_HEX_LENGTH = 32

        // UTF-16 text plus Bundle overhead remains well below Android Binder transaction limits.
        const val MAX_SET_TEXT = AUTOMATION_MAX_SET_TEXT
    }
}

private val fieldActions =
    setOf(AutomationNodeAction.SET_TEXT, AutomationNodeAction.SET_PROGRESS, AutomationNodeAction.IME_ENTER)

private val readbackActions = setOf(AutomationNodeAction.SET_TEXT, AutomationNodeAction.SET_PROGRESS)

private fun ObservedSnapshotNode.imeFailure(
    needsIme: Boolean,
    stillCurrent: () -> Boolean,
): AutomationActionStatus? =
    when {
        !needsIme -> null
        enabled && editable && canImeEnter -> null
        stillCurrent() -> AutomationActionStatus.IME_ACTION_UNAVAILABLE
        else -> AutomationActionStatus.STALE_TOKEN
    }

private fun SnapshotNode.canReadBack(original: ObservedSnapshotNode): Boolean {
    val readable = refresh() && !password && !accessibilityDataSensitive
    if (!readable || !visibleToUser) return false
    val sameWindow = windowId == original.windowId && packageName == original.packageName
    return sameWindow && className == original.className && viewId == original.viewId
}

private fun SnapshotNode.fieldReceipt(
    request: AutomationNodeActionRequest,
    receipt: AutomationActionResult,
): AutomationActionResult =
    when (request.action) {
        AutomationNodeAction.SET_TEXT -> {
            val currentText = if (isShowingHintText == true) "" else text
            receipt.copy(valueMatches = currentText?.let { it == request.text })
        }

        else -> {
            receipt.copy(observedRange = range?.takeIf { it.accepts(it.current.toDouble()) })
        }
    }

private fun ObservedSnapshotNode.progressFailure(progress: Double?): AutomationActionStatus? =
    when {
        !enabled || !canSetProgress || range == null -> AutomationActionStatus.NOT_ADJUSTABLE
        progress == null || !progress.isFinite() -> AutomationActionStatus.INVALID_ARGUMENT
        !range.accepts(progress) -> AutomationActionStatus.VALUE_OUT_OF_RANGE
        else -> null
    }
