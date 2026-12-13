package com.hilex.extensions.mobileuse.automation

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant

enum class AutomationSnapshotStatus {
    SUCCESS,
    SERVICE_NOT_CONNECTED,
    PRIVILEGED_SERVICE_UNAVAILABLE,
    NO_ACTIVE_SESSION,
    TARGET_NOT_ALLOWLISTED,
    TARGET_UNAVAILABLE,
    BACKGROUND_DISPLAY_UNAVAILABLE,
    BACKGROUND_DISPLAY_STALE,
    BACKGROUND_ANDROID_UNSUPPORTED,
    BACKGROUND_BACKEND_UNAVAILABLE,
    TARGET_CHANGED,
    SENSITIVE_UI,
    UNSUPPORTED_UI,
}

data class AutomationNodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

data class AutomationNodeRange(
    val min: Float,
    val max: Float,
    val current: Float,
) {
    fun accepts(value: Double): Boolean =
        min.isFinite() && max.isFinite() && current.isFinite() &&
            min <= max && current in min..max && value.isFinite() && value >= min && value <= max
}

data class AutomationSnapshotNode(
    val token: String,
    val parentToken: String?,
    val depth: Int,
    val className: String?,
    val text: String?,
    val contentDescription: String?,
    val viewId: String?,
    val bounds: AutomationNodeBounds,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val enabled: Boolean,
    val range: AutomationNodeRange? = null,
    val canSetProgress: Boolean = false,
    val redacted: Boolean = false,
    val canImeEnter: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val scrollDirections: Set<AutomationScrollDirection> = emptySet(),
    val visibleToUser: Boolean = true,
    val hintText: String? = null,
    val isShowingHintText: Boolean? = null,
    val selected: Boolean = false,
)

data class AutomationSnapshot(
    val packageName: String,
    val windowId: Int,
    val generation: Long,
    val createdAt: Instant,
    val nodes: List<AutomationSnapshotNode>,
    val truncated: Boolean,
    val truncationReasons: Set<String> = emptySet(),
    /** Previous model-visible token to its proven equivalent in this capture. Not serialized. */
    val refAliases: Map<String, String> = emptyMap(),
)

data class AutomationSnapshotResult(
    val status: AutomationSnapshotStatus,
    val snapshot: AutomationSnapshot? = null,
    val pauseReason: AutomationPauseReason? = null,
    val targetPackage: String? = null,
    val backend: String? = null,
    val targetEvidence: AutomationDisplayIssue? = null,
)

internal data class NodeTokenBinding(
    val packageName: String,
    val windowId: Int,
    val generation: Long,
    val fingerprint: String,
    val path: List<Int>,
)

internal enum class NodeTokenResolutionStatus {
    VALID,
    UNKNOWN,
    PACKAGE_MISMATCH,
    WINDOW_MISMATCH,
    GENERATION_MISMATCH,
    FINGERPRINT_MISMATCH,
}

internal data class NodeTokenResolution(
    val status: NodeTokenResolutionStatus,
    val binding: NodeTokenBinding? = null,
)

internal enum class NodeTokenLookupStatus {
    VALID,
    RETIRED,
    UNKNOWN,
}

internal data class NodeTokenLookup(
    val status: NodeTokenLookupStatus,
    val binding: NodeTokenBinding? = null,
)

/**
 * Opaque, process-local node tokens. The registry never retains AccessibilityNodeInfo instances;
 * actions must reacquire the root and re-walk [NodeTokenBinding.path] before trusting a token.
 */
internal class NodeTokenRegistry(
    private val tokenBytes: () -> ByteArray = { ByteArray(TOKEN_BYTES).also(SecureRandom()::nextBytes) },
) {
    private val entries = LinkedHashMap<String, NodeTokenBinding>()
    private val retained = LinkedHashMap<String, NodeTokenBinding>()
    private val retired = RetiredNodeTokens()

    @Synchronized
    fun beginSnapshot() {
        retained.keys.retainAll(PublishedNodeTokens::contains)
        entries.filterKeys(PublishedNodeTokens::contains).forEach(retained::put)
        retired.remember(entries.keys)
        entries.clear()
    }

    @Synchronized
    fun refAliases(): Map<String, String> {
        val fresh = entries.entries.associate { (token, binding) -> binding to token }
        return retained.mapNotNull { (old, binding) -> fresh[binding]?.let { old to it } }.toMap()
    }

    @Synchronized
    fun issue(binding: NodeTokenBinding): String {
        check(entries.size < MAX_TOKENS) { "snapshot token budget exceeded" }
        val token = tokenBytes().joinToString(separator = "") { "%02x".format(it) }
        check(token.length == TOKEN_BYTES * 2 && token !in entries) { "invalid or duplicate token" }
        entries[token] = binding
        return token
    }

    @Synchronized
    fun lookup(token: String): NodeTokenLookup =
        (
            entries[token] ?: retained[token]?.takeIf {
                PublishedNodeTokens.contains(token)
            }
        )?.let { NodeTokenLookup(NodeTokenLookupStatus.VALID, it) }
            ?: NodeTokenLookup(if (token in retired) NodeTokenLookupStatus.RETIRED else NodeTokenLookupStatus.UNKNOWN)

    @Synchronized
    fun resolve(
        token: String,
        packageName: String,
        windowId: Int,
        generation: Long,
        fingerprint: String,
    ): NodeTokenResolution {
        val binding = lookup(token).binding ?: return NodeTokenResolution(NodeTokenResolutionStatus.UNKNOWN)
        val status =
            when {
                binding.packageName != packageName -> NodeTokenResolutionStatus.PACKAGE_MISMATCH
                binding.windowId != windowId -> NodeTokenResolutionStatus.WINDOW_MISMATCH
                binding.generation != generation -> NodeTokenResolutionStatus.GENERATION_MISMATCH
                binding.fingerprint != fingerprint -> NodeTokenResolutionStatus.FINGERPRINT_MISMATCH
                else -> NodeTokenResolutionStatus.VALID
            }
        return NodeTokenResolution(status, binding.takeIf { status == NodeTokenResolutionStatus.VALID })
    }

    @Synchronized
    fun invalidate() {
        retired.remember(retained.keys)
        retained.clear()
        retired.remember(entries.keys)
        entries.clear()
    }

    companion object {
        private const val TOKEN_BYTES = 16
        const val MAX_TOKENS = 1000
    }
}

internal fun nodeFingerprint(canonicalFields: List<String?>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    canonicalFields.forEach { field ->
        val encoded = field.orEmpty().toByteArray(Charsets.UTF_8)
        digest.update((encoded.size ushr 24).toByte())
        digest.update((encoded.size ushr 16).toByte())
        digest.update((encoded.size ushr 8).toByte())
        digest.update(encoded.size.toByte())
        digest.update(encoded)
    }
    return digest
        .digest()
        .take(16)
        .toByteArray()
        .joinToString(separator = "") { "%02x".format(it) }
}
