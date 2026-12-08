package com.hilex.app.approval

import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolAvailabilityScope
import com.hilex.core.model.ToolAvailabilityState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.repository.AuthorizationChange
import com.hilex.core.storage.repository.SessionPermissionConfigRepository
import com.hilex.core.storage.repository.SessionPermissionDraft
import com.hilex.core.storage.repository.ToolAvailabilityRepository
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Writes user permission settings under the same Room transaction as their revision. The
 * dispatcher and PRoot start gate read that state when execution starts. Approval waits hold
 * no write lock. Nested edits register a JSONL observation with the outer transaction owner.
 * A failed or conflicting write propagates to the caller and publishes no committed change.
 */
@Suppress("TooManyFunctions") // One transactional entry per user permission command plus read projections.
class SessionPermissionEditService(
    private val configs: SessionPermissionConfigRepository,
    private val availability: ToolAvailabilityRepository,
    private val observeChange: (AuthorizationChange) -> Unit,
    private val afterCommit: (() -> Unit) -> Unit,
    private val transaction: (() -> Unit) -> Unit = { it() },
) {
    /**
     * Saves (or updates) the ACTIVE config for one session; returns the new revision. The
     * repository enforces that a preset carries exactly its own rule table (a preset with any
     * other table throws — copy it into a CUSTOM snapshot to edit individual rules), so the
     * UI cannot smuggle an edited table under a preset. Storage failures propagate.
     */
    fun saveSessionConfig(
        sessionId: String,
        config: SessionPermissionConfig,
        nowEpochMillis: Long,
    ): Long =
        atomic {
            val revision = configs.setForSession(sessionId, config, nowEpochMillis)
            record(
                Change(
                    binding = sessionId,
                    action = ACTION_SESSION_CONFIG,
                    changedAt = nowEpochMillis,
                    mode = config.mode.name,
                    configVersion = config.configVersion,
                    revision = revision,
                ).event(),
            )
            return@atomic revision
        }

    /**
     * "Back to the app default" stores a fixed snapshot of the current default.
     * The audit records the mode the session now resolves to (the app default). Storage
     * failures propagate.
     */
    fun resetSessionToDefault(
        sessionId: String,
        nowEpochMillis: Long,
    ) = atomic {
        configs.resetToDefault(sessionId, nowEpochMillis)
        record(
            Change(
                binding = sessionId,
                action = ACTION_RESET,
                changedAt = nowEpochMillis,
                mode = configs.appDefault().mode.name,
                configVersion = configs.appDefault().configVersion,
            ).event(),
        )
    }

    /**
     * Sets the NEW-SESSION DEFAULT mode (the default a fresh/copy/imported session adopts);
     * returns the new revision. The default is a PRESET only — CUSTOM needs an explicit
     * per-session snapshot, so the repository rejects a CUSTOM default. A default change
     * affects ONLY sessions created after it, never existing sessions (section 4).
     */
    fun setNewSessionDefault(
        mode: SessionPermissionMode,
        nowEpochMillis: Long,
    ): Long =
        atomic {
            val revision = configs.setAppDefault(mode, nowEpochMillis)
            record(
                Change(
                    binding = APP_DEFAULT_CORRELATION,
                    action = ACTION_APP_DEFAULT,
                    changedAt = nowEpochMillis,
                    mode = mode.name,
                    configVersion = configs.appDefault().configVersion,
                    revision = revision,
                ).event(),
            )
            return@atomic revision
        }

    /**
     * Enables or disables ONE tool identity in ONE scope; returns whether the stored state
     * actually changed (the UI uses this to show "saved"). The two-state model: DISABLED is
     * a stored row, ENABLED is its ABSENCE (a delete) — there is no ASK to restore, so
     * re-enabling only returns availability and never revives a per-tool approval floor
     * (sections 1.1 + 2: 重新启用仅改变可用性，不恢复 ASK/ALLOW). A no-op enable (no row to
     * remove) returns false and writes nothing. Storage failures propagate.
     */
    fun setToolAvailability(
        sourceRef: String,
        toolName: String,
        scope: ToolAvailabilityScope,
        scopeRef: String,
        disabled: Boolean,
        nowEpochMillis: Long,
    ): Boolean =
        atomic {
            val revision =
                if (disabled) {
                    availability.set(
                        sourceRef,
                        toolName,
                        scope,
                        scopeRef,
                        ToolAvailabilityState.DISABLED,
                        nowEpochMillis,
                    )
                } else {
                    val rows = availability.byTool(sourceRef, toolName)
                    if (rows.none { it.scopeKind == scope.name && it.scopeRef == scopeRef }) return@atomic false
                    availability.remove(sourceRef, toolName, scope, scopeRef)
                    null
                }
            record(
                Change(
                    binding = scopeRef.ifBlank { GLOBAL_CORRELATION },
                    action = ACTION_TOOL_AVAILABILITY,
                    changedAt = nowEpochMillis,
                    toolName = toolName,
                    toolState = (if (disabled) ToolAvailabilityState.DISABLED else ToolAvailabilityState.ENABLED).name,
                    scope = scope.name,
                    revision = revision,
                ).event(),
            )
            return@atomic true
        }

    /**
     * The stored CUSTOM draft for one session, or null when it has none yet — the read seam the
     * settings editor uses to repopulate the snapshot. A pure read: it emits no change event
     * (section 5 — a change is audited, a read is not).
     */
    fun customDraftFor(sessionId: String): SessionPermissionDraft? = configs.customDraftFor(sessionId)

    /**
     * The NEW-SESSION DEFAULT the settings picker shows and edits (section 4 — a preset only;
     * the write path [setNewSessionDefault] refuses a CUSTOM default). Reading emits no change event.
     */
    fun appDefault(): SessionPermissionConfig = configs.appDefault()

    /**
     * The stored ACTIVE config for one session, or null when it has no row and so resolves to the
     * app default — the read seam the settings picker uses to show the session's REAL mode. A
     * null means "using default", which the UI renders as such rather than a stored mode.
     */
    fun activeConfigFor(sessionId: String): SessionPermissionConfig? = configs.forSession(sessionId)

    /**
     * Whether one tool identity is disabled in the GLOBAL scope — the toggle state of the app-wide
     * tool list. The two-state model stores DISABLED as a row and ENABLED as its absence, so a
     * present GLOBAL row means disabled.
     */
    fun globalToolDisabled(
        sourceRef: String,
        toolName: String,
    ): Boolean =
        availability
            .byTool(sourceRef, toolName)
            .any { it.scopeKind == ToolAvailabilityScope.GLOBAL.name }

    /**
     * Saves one session's CUSTOM draft — the copied-from preset plus the copied-then-edited rule
     * snapshot (section 4). Persisting the draft does NOT by itself change what the session
     * executes: if the session's active mode is already CUSTOM the active config is synced to the
     * new draft (so the draft and the active rules never drift); otherwise the draft stays INERT
     * (re-select CUSTOM to apply it). A user change, so it produces an independent
     * `permission.changed` event (action `custom_draft`). Storage failures propagate.
     */
    fun saveCustomDraft(
        sessionId: String,
        sourcePreset: SessionPermissionMode,
        rules: Map<OperationEffect, OperationRule>,
        nowEpochMillis: Long,
    ) = atomic {
        configs.setCustomDraft(sessionId, sourcePreset, rules, nowEpochMillis)
        val active = configs.forSession(sessionId) ?: configs.appDefault()
        if (active.mode == SessionPermissionMode.CUSTOM) {
            configs.setForSession(sessionId, SessionPermissionConfig.custom(rules), nowEpochMillis)
        }
        record(
            Change(
                binding = sessionId,
                action = ACTION_CUSTOM_DRAFT,
                changedAt = nowEpochMillis,
                mode = active.mode.name,
                configVersion = SessionPermissionConfig.CURRENT_CONFIG_VERSION,
                sourcePreset = sourcePreset.name,
            ).event(),
        )
    }

    /**
     * Re-selects CUSTOM for one session: applies the stored draft as the ACTIVE config
     * (section 4 — "re-selecting CUSTOM restores it"). Returns true when a draft existed and was
     * applied; false when the session has no custom snapshot yet (the UI keeps the editor open to
     * copy a preset first). When it applies, it goes through [saveSessionConfig], so it is
     * audited as a `session_config` change and linearized against execution starts like any mode
     * switch.
     */
    fun activateCustomDraft(
        sessionId: String,
        nowEpochMillis: Long,
    ): Boolean =
        atomic {
            val draft = configs.customDraftFor(sessionId) ?: return@atomic false
            saveSessionConfig(sessionId, SessionPermissionConfig.custom(draft.rules), nowEpochMillis)
            return@atomic true
        }

    /** Applies one rule against the latest durable draft, in the same transaction as the active config update. */
    fun setCustomRule(
        sessionId: String,
        effect: OperationEffect,
        rule: OperationRule,
        nowEpochMillis: Long,
    ) = atomic {
        val draft = requireNotNull(configs.customDraftFor(sessionId)) { "custom draft missing" }
        saveCustomDraft(sessionId, draft.sourcePreset, draft.rules + (effect to rule), nowEpochMillis)
    }

    private fun record(change: AuthorizationChange) = afterCommit { observeChange(change) }

    private fun <T> atomic(block: () -> T): T {
        var result: Result<T>? = null
        transaction { result = Result.success(block()) }
        return checkNotNull(result).getOrThrow()
    }

    private data class Change(
        val binding: String,
        val action: String,
        val changedAt: Long,
        val mode: String? = null,
        val configVersion: Int? = null,
        val revision: Long? = null,
        val toolName: String? = null,
        val toolState: String? = null,
        val scope: String? = null,
        val sourcePreset: String? = null,
    ) {
        fun event() =
            AuthorizationChange(
                TYPE,
                binding.takeIf {
                    action != ACTION_APP_DEFAULT && (scope == null || scope == ToolAvailabilityScope.SESSION.name)
                },
                changedAt,
                buildJsonObject {
                    put("actor", ACTOR)
                    put("binding", binding)
                    put("version", VERSION)
                    put("action", action)
                    put("changedAt", changedAt)
                    put("mode", mode?.let(::JsonPrimitive) ?: JsonNull)
                    put("configVersion", configVersion?.let(::JsonPrimitive) ?: JsonNull)
                    put("revision", revision?.let(::JsonPrimitive) ?: JsonNull)
                    put("toolName", toolName?.let(::JsonPrimitive) ?: JsonNull)
                    put("toolState", toolState?.let(::JsonPrimitive) ?: JsonNull)
                    put("scope", scope?.let(::JsonPrimitive) ?: JsonNull)
                    put("sourcePreset", sourcePreset?.let(::JsonPrimitive) ?: JsonNull)
                },
            )

        private companion object {
            const val VERSION = 1
        }
    }

    companion object {
        /** The retained event for a committed permission configuration write. */
        const val TYPE = "permission.changed"

        /** The actor of every change — the user, via the settings UI (section 4). */
        const val ACTOR = "user"

        const val ACTION_SESSION_CONFIG = "session_config"

        const val ACTION_CUSTOM_DRAFT = "custom_draft"

        const val ACTION_RESET = "reset_to_default"

        const val ACTION_APP_DEFAULT = "app_default"

        const val ACTION_TOOL_AVAILABILITY = "tool_availability"

        /** App-default changes belong to no single session — a stable correlation of their own. */
        private const val APP_DEFAULT_CORRELATION = "session-permission-defaults"

        /** A GLOBAL tool-availability row has an empty scopeRef — a stable correlation. */
        private const val GLOBAL_CORRELATION = "session-permission-tools"
    }
}
