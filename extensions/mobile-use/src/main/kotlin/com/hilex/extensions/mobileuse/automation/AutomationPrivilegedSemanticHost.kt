package com.hilex.extensions.mobileuse.automation

import com.hilex.extensions.mobileuse.config.MobileUseGrant
import com.hilex.tools.framework.ExecutableToolCall
import java.util.UUID

/** Remote ordinals never become model tokens. Each token pins original scope, target and backend. */
internal class AutomationPrivilegedSemanticHost(
    private val grantFor: (ExecutableToolCall) -> MobileUseGrant?,
    private val backendName: () -> String,
) {
    private data class Observation(
        val session: String?,
        val turn: String?,
        val scope: String?,
        val grant: MobileUseGrant,
        val backend: AutomationPrivilegedBackend,
        val target: AutomationDisplayTarget,
        val tokens: Map<String, AutomationSnapshotNode>,
    )

    private var observation: Observation? = null
    private var published: Observation? = null
    private val retired = RetiredNodeTokens()

    fun invalidate() {
        observation?.let { retired.remember(it.tokens.keys) }
        published?.let { retired.remember(it.tokens.keys) }
        published = null
        observation = null
    }

    // Keep admission, bounded remote read, token binding and publication together.
    @Suppress("ReturnCount", "LongMethod")
    fun snapshot(
        call: ExecutableToolCall,
        backend: AutomationPrivilegedBackend,
    ): AutomationSnapshotResult {
        val prior =
            listOfNotNull(observation, published).firstOrNull { batch ->
                batch.tokens.keys.any(PublishedNodeTokens::contains)
            }
        invalidate()
        val grant = grantFor(call) ?: return refused(AutomationSnapshotStatus.NO_ACTIVE_SESSION)
        val allowed = { grantFor(call) == grant }
        val observed =
            backend.device(
                AutomationDeviceRequest(AutomationDeviceOperation.OBSERVE, wholeDisplay = fullDisplayScope(grant)),
                allowed,
            )
        if (!allowed()) return refused(AutomationSnapshotStatus.NO_ACTIVE_SESSION)
        val target = observed.target ?: return missingTarget(observed.status)
        if (!allowed() || !grant.scope.permitsPackage(target.packageName)) {
            return refused(AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED)
        }
        if (!target.semanticAvailable) return refused(AutomationSnapshotStatus.UNSUPPORTED_UI)
        val reply =
            backend.device(
                AutomationDeviceRequest(
                    AutomationDeviceOperation.SNAPSHOT,
                    target,
                    wholeDisplay = fullDisplayScope(grant),
                ),
                allowed,
            )
        if (!allowed()) return refused(AutomationSnapshotStatus.NO_ACTIVE_SESSION)
        val result =
            reply.snapshot ?: return refused(
                if (reply.status == "TARGET_CHANGED") {
                    AutomationSnapshotStatus.TARGET_CHANGED
                } else {
                    missingSemanticTargetStatus(reply.status)
                },
            )
        val snapshot = result.snapshot ?: return result.copy(backend = backendName())
        if (!target.sameWindow(reply.target) || snapshot.packageName != target.packageName ||
            snapshot.windowId != target.windowId
        ) {
            return refused(AutomationSnapshotStatus.TARGET_CHANGED)
        }
        return bindSnapshot(call, backend, grant, target, prior, result, snapshot)
    }

    private fun bindSnapshot(
        call: ExecutableToolCall,
        backend: AutomationPrivilegedBackend,
        grant: MobileUseGrant,
        target: AutomationDisplayTarget,
        prior: Observation?,
        result: AutomationSnapshotResult,
        snapshot: AutomationSnapshot,
    ): AutomationSnapshotResult {
        val issued =
            snapshot.nodes.filter { it.token.isNotEmpty() }.associate { node ->
                node.token to (
                    "p" +
                        UUID
                            .randomUUID()
                            .toString()
                            .replace("-", "")
                            .take(31)
                )
            }
        published =
            prior?.takeIf {
                it.session == call.sessionId && it.turn == call.turnId && it.scope == call.authorizationScopeRef &&
                    it.backend === backend && it.grant == grant && it.target.sameWindow(target)
            }
        val byOrdinal = snapshot.nodes.associateBy { it.token }
        val aliases =
            published
                ?.tokens
                .orEmpty()
                .mapNotNull { (old, node) ->
                    if (PublishedNodeTokens.contains(old) &&
                        byOrdinal[node.token] == node
                    ) {
                        issued[node.token]?.let { old to it }
                    } else {
                        null
                    }
                }.toMap()
        observation =
            Observation(
                call.sessionId,
                call.turnId,
                call.authorizationScopeRef,
                grant,
                backend,
                target,
                snapshot.nodes.filter { it.token.isNotEmpty() }.associate {
                    requireNotNull(issued[it.token]) to it.copy(scrollDirections = it.scrollDirections.toSet())
                },
            )
        return result.copy(
            backend = backendName(),
            snapshot =
                snapshot.copy(
                    refAliases = aliases,
                    nodes =
                        snapshot.nodes.map {
                            it.copy(token = issued[it.token].orEmpty(), parentToken = issued[it.parentToken])
                        },
                ),
        )
    }

    @Suppress("ReturnCount")
    fun action(
        call: ExecutableToolCall,
        request: AutomationNodeActionRequest,
    ): AutomationActionResult {
        val observed =
            published?.takeIf { PublishedNodeTokens.contains(request.token) && request.token in it.tokens }
                ?: observation
                ?: return actionResult(AutomationActionStatus.STALE_TOKEN)
        if (AutomationDeviceOperation.NODE_ACTION !in observed.backend.deviceOperations) {
            return actionResult(AutomationActionStatus.ACTION_NOT_DISPATCHED)
        }
        val node =
            observed.tokens[request.token] ?: return actionResult(
                if (request.token in retired) {
                    AutomationActionStatus.STALE_TOKEN
                } else {
                    AutomationActionStatus.TOKEN_UNKNOWN
                },
            )
        val allowed = {
            call.sessionId == observed.session && call.turnId == observed.turn &&
                call.authorizationScopeRef == observed.scope &&
                grantFor(call) == observed.grant && observed.backend.state() == AutomationBackendState.READY
        }
        if (!allowed()) return actionResult(AutomationActionStatus.NO_ACTIVE_SESSION)
        invalidate()
        val reply =
            observed.backend.device(
                AutomationDeviceRequest(
                    AutomationDeviceOperation.NODE_ACTION,
                    observed.target,
                    wholeDisplay =
                        observed.grant.scope.allApplications &&
                            observed.grant.scope.deniedPackages
                                .isEmpty(),
                    nodeAction = request.copy(token = node.token),
                    nodeFingerprint = node.privilegedFingerprint(),
                    clickFieldDigests =
                        if (request.action ==
                            AutomationNodeAction.CLICK
                        ) {
                            node.privilegedClickFieldDigests()
                        } else {
                            emptyList()
                        },
                ),
                allowed,
            )
        return actionReceipt(reply, allowed)
    }

    private fun actionReceipt(
        reply: AutomationDeviceReply,
        allowed: () -> Boolean,
    ): AutomationActionResult {
        val receipt = reply.action ?: return actionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
        return when (receipt.status) {
            AutomationActionStatus.ACTION_NOT_DISPATCHED, AutomationActionStatus.TEXT_SET_IME_NOT_DISPATCHED -> receipt
            else -> if (allowed()) receipt else actionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
        }
    }

    private fun missingTarget(status: String): AutomationSnapshotResult {
        val evidence = backgroundTargetEvidence(status) ?: return refused(missingSemanticTargetStatus(status))
        return refused(AutomationSnapshotStatus.TARGET_UNAVAILABLE).copy(targetEvidence = evidence)
    }

    private fun refused(status: AutomationSnapshotStatus) = AutomationSnapshotResult(status, backend = backendName())

    private fun actionResult(status: AutomationActionStatus) = AutomationActionResult(status)
}

private fun fullDisplayScope(grant: MobileUseGrant) =
    grant.scope.allApplications && grant.scope.deniedPackages.isEmpty()

private fun missingSemanticTargetStatus(status: String) =
    when (status) {
        "BACKGROUND_DISPLAY_UNAVAILABLE", "BACKGROUND_DISPLAY_STALE",
        "BACKGROUND_ANDROID_UNSUPPORTED", "BACKGROUND_BACKEND_UNAVAILABLE",
        -> AutomationSnapshotStatus.valueOf(status)

        "TARGET_UNAVAILABLE" -> AutomationSnapshotStatus.TARGET_UNAVAILABLE

        "PRIVILEGED_SERVICE_UNAVAILABLE" -> AutomationSnapshotStatus.PRIVILEGED_SERVICE_UNAVAILABLE

        else -> AutomationSnapshotStatus.UNSUPPORTED_UI
    }
