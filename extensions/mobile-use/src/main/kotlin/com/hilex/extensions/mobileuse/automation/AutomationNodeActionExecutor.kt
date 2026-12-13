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
        val needsIme = request.requiresIme()
        if (needsIme) {
            if (!observed.enabled || !observed.editable) return result(AutomationActionStatus.ACTION_NOT_SUPPORTED)
            if (!observed.canImeEnter) {
                if (!stillCurrent()) return result(AutomationActionStatus.STALE_TOKEN)
                return result(AutomationActionStatus.IME_ENTER_UNAVAILABLE)
            }
        }
        val actionAndArguments =
            if (request.action == AutomationNodeAction.IME_ENTER) {
                null
            } else {
                actionAndArguments(observed, request)
                    ?: return result(AutomationActionStatus.ACTION_NOT_SUPPORTED)
            }
        if (!stillCurrent()) return result(AutomationActionStatus.STALE_TOKEN)
        return try {
            if (needsIme) {
                dispatchIme(node, request)
            } else {
                performPlatformAutomationAction(dispatchAllowed) {
                    dispatchNodeAction(node, request, actionAndArguments)
                }
            }
        } finally {
            // Every attempted action requires a new observation, including lost acknowledgements.
            tokenRegistry.invalidate()
        }
    }

    private fun dispatchIme(
        node: SnapshotNode,
        request: AutomationNodeActionRequest,
    ): AutomationActionResult {
        val setText = request.action == AutomationNodeAction.SET_TEXT
        if (setText) {
            val text = performPlatformAutomationAction(dispatchAllowed) { node.setText(requireNotNull(request.text)) }
            if (text.status != AutomationActionStatus.SUCCEEDED) return text
        }
        val ime = performPlatformAutomationAction(dispatchAllowed, node::imeEnter)
        return when {
            ime.status == AutomationActionStatus.ACTION_NOT_DISPATCHED && setText -> {
                result(AutomationActionStatus.TEXT_SET_IME_NOT_DISPATCHED)
            }

            ime.status == AutomationActionStatus.ACTION_FAILED && setText -> {
                result(
                    AutomationActionStatus.TEXT_SET_IME_REJECTED,
                )
            }

            ime.status == AutomationActionStatus.ACTION_FAILED -> {
                result(AutomationActionStatus.IME_ENTER_REJECTED)
            }

            ime.status == AutomationActionStatus.ACTION_OUTCOME_UNKNOWN && setText -> {
                result(
                    AutomationActionStatus.TEXT_SET_IME_UNKNOWN,
                )
            }

            else -> {
                ime
            }
        }
    }

    private fun argumentFailure(
        observed: ObservedSnapshotNode,
        request: AutomationNodeActionRequest,
    ): AutomationActionStatus? =
        when {
            request.action == AutomationNodeAction.SET_TEXT &&
                (request.text == null || request.text.length > MAX_SET_TEXT) -> {
                AutomationActionStatus.INVALID_ARGUMENT
            }

            request.action == AutomationNodeAction.SET_PROGRESS &&
                request.progress?.let { it.isFinite() && observed.range?.accepts(it) != false } != true -> {
                AutomationActionStatus.INVALID_ARGUMENT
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

private fun AutomationNodeActionRequest.requiresIme() =
    action == AutomationNodeAction.IME_ENTER || (action == AutomationNodeAction.SET_TEXT && submit)
