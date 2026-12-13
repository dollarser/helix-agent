package com.hilex.extensions.mobileuse.automation

import android.view.accessibility.AccessibilityNodeInfo
import com.hilex.core.policy.AutomationSessionScope
import java.time.Instant

/** Called only by the shell/root adapter. Reuses the ordinary semantic redaction/action contract. */
class PrivilegedSemanticEngine(
    packageName: String,
    wholePhone: Boolean,
    permissionControllerPackage: String? = null,
    installerPackage: String? = null,
) {
    private val permissionController = permissionControllerPackage?.takeIf { wholePhone && it == packageName }
    private val installer = installerPackage?.takeIf { wholePhone && it == packageName }
    private var sequence = 0
    private val registry = NodeTokenRegistry { privilegedSemanticToken(++sequence) }
    private val session =
        ActiveAutomationSession(
            "privileged-observation",
            Instant.now(),
            AutomationSessionScope(
                if (wholePhone) emptySet() else setOf(packageName),
                emptySet(),
                0,
                Instant.MAX,
                wholePhone,
            ),
        )

    fun capture(root: AccessibilityNodeInfo?): AutomationSnapshotResult {
        sequence = 0
        return AutomationSnapshotEngine(registry).capture(
            root?.let {
                AndroidSnapshotNode(it, permissionController, installer)
            },
            session,
            0,
        )
    }

    fun action(
        root: AccessibilityNodeInfo?,
        request: AutomationNodeActionRequest,
        allowed: () -> Boolean,
    ): AutomationActionResult =
        AutomationNodeActionExecutor(registry, dispatchAllowed = allowed).execute(
            root?.let { AndroidSnapshotNode(it, permissionController, installer) },
            session,
            0,
            request,
        )
}

internal fun privilegedSemanticToken(ordinal: Int): ByteArray {
    require(ordinal in 1..NodeTokenRegistry.MAX_TOKENS)
    return java.nio.ByteBuffer
        .allocate(16)
        .putInt(ordinal)
        .array()
}
