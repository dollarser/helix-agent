package com.hilex.core.storage.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Conversation root; normal removal archives, explicit privacy erasure deletes.
 * `providerId` is a foreign key (SET NULL): deleting a provider config (M2, HXA-020) must not
 * orphan sessions, which remain available until explicitly erased.
 */
@Entity(
    tableName = "sessions",
    foreignKeys =
        [
            ForeignKey(
                entity = ProviderConfigEntity::class,
                parentColumns = ["id"],
                childColumns = ["providerId"],
                onDelete = ForeignKey.SET_NULL,
            ),
        ],
    indices = [Index("providerId"), Index(value = ["lastActivityAt", "id"])],
)
data class SessionEntity(
    @PrimaryKey val id: String,
    /** Empty means not yet named; localized placeholders are presentation, never stored titles. */
    val title: String,
    val providerId: String?,
    val modelId: String?,
    val createdAt: Long,
    val archivedAt: Long?,
    val directoryRef: String? = null,
    val lastActivityAt: Long = createdAt,
    val searchTitle: String =
        com.hilex.core.storage.SearchText
            .fold(title),
)

/** architecture doc 9.1: `messages` — timeline row; large content in files via `contentRef`. */
@Entity(
    tableName = "messages",
    foreignKeys =
        [
            ForeignKey(
                entity = SessionEntity::class,
                parentColumns = ["id"],
                childColumns = ["sessionId"],
                onDelete = ForeignKey.CASCADE,
            ),
            ForeignKey(
                entity = TurnEntity::class,
                parentColumns = ["id"],
                childColumns = ["turnId"],
                onDelete = ForeignKey.SET_NULL,
            ),
        ],
    indices = [Index(value = ["sessionId", "sequence"], unique = true), Index("turnId"), Index("contentRef")],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val turnId: String?,
    val role: String,
    val kind: String,
    val contentRef: String?,
    val sequence: Long,
    val supersededBy: String? = null,
    val createdAt: Long = 0,
)

/**
 * architecture doc 9.1 + ADR-0014 (HXA-049): `message_attachments` — the ordered relation from a
 * message to the immutable Artifact snapshot it was bound to. `boundSha256` is the hash captured
 * at bind time; the explicit send, its disclosure confirmation and a retry of the bound turn
 * re-verify the artifact against it and fail closed on any change or a missing file (the persisted
 * inlined snapshot is re-sent verbatim on retry; a plain session re-open does NOT re-verify). The
 * body / binary stays in the file (via the artifact), never in Room. The
 * closed classification is re-derived from the hash-verified bytes at materialization, so it is not
 * a column here; `purpose` is the attachment's role in the message.
 */
@Entity(
    tableName = "message_attachments",
    foreignKeys =
        [
            ForeignKey(
                entity = MessageEntity::class,
                parentColumns = ["id"],
                childColumns = ["messageId"],
                onDelete = ForeignKey.CASCADE,
            ),
            ForeignKey(
                entity = ArtifactEntity::class,
                parentColumns = ["id"],
                childColumns = ["artifactId"],
                onDelete = ForeignKey.CASCADE,
            ),
        ],
    indices = [Index(value = ["messageId", "ordinal"], unique = true), Index("artifactId")],
)
data class MessageAttachmentEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long,
    val messageId: String,
    val artifactId: String,
    val ordinal: Int,
    val purpose: String,
    val boundSha256: String,
)

/** architecture doc 9.1: `turns` — one model/tool step chain. */
@Entity(
    tableName = "turns",
    foreignKeys =
        [
            ForeignKey(
                entity = SessionEntity::class,
                parentColumns = ["id"],
                childColumns = ["sessionId"],
                onDelete = ForeignKey.CASCADE,
            ),
        ],
    indices = [
        Index("sessionId"),
        Index(value = ["clientRequestId"], unique = true),
        Index("recoveryFromTurnId"),
    ],
)
data class TurnEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val state: String,
    val stepCount: Int,
    val startedAt: Long,
    val endedAt: Long?,
    val errorCode: String?,
    val resultCollectedAt: Long? = null,
    val pauseRequestedAt: Long? = null,
    // The persistent submit-dedup receipt (research doc section 34; HX2-01 §2e): the stable
    // [clientRequestId] that started this turn and the [inputFingerprint] of the input it carried.
    // The turn row IS the receipt — created atomically with the turn, it survives restart, and the
    // unique index on [clientRequestId] is the DB-level backstop against a second turn for one id.
    // Nullable only for explicit non-submission operations that do not claim a client request.
    val clientRequestId: String? = null,
    val inputFingerprint: String? = null,
    /** Explicit predecessor for a successor Turn; null for ordinary Turns. */
    val recoveryFromTurnId: String? = null,
    val loopResetOrdinal: Long? = null,
    val recoveryClaimedAt: Long? = null,
    val recoveryEndedReason: String? = null,
    val humanHandoffState: String? = null,
    val humanHandoffAt: Long? = null,
)

/** Model attempt identity, durable order, provider snapshot and accounting. */
@Entity(
    tableName = "model_calls",
    foreignKeys =
        [
            ForeignKey(
                entity = TurnEntity::class,
                parentColumns = ["id"],
                childColumns = ["turnId"],
                onDelete = ForeignKey.CASCADE,
            ),
            ForeignKey(
                entity = MessageEntity::class,
                parentColumns = ["id"],
                childColumns = ["toolMessageId"],
                onDelete = ForeignKey.SET_NULL,
            ),
        ],
    indices = [
        Index(value = ["turnId", "ordinal"], unique = true), Index(value = ["id", "turnId"], unique = true),
        Index("toolMessageId"),
    ],
)
data class ModelCallEntity(
    @PrimaryKey val id: String,
    val turnId: String,
    val providerSnapshot: String,
    val state: String,
    val usage: String?,
    val requestId: String?,
    // The per-request system-prompt record (research doc section 4.4): the fingerprint of the
    // exact prompt bytes sent and the redacted section list (provenance + content hash, never
    // content). Null for calls predating v14 and for compaction summary calls.
    val promptFingerprint: String? = null,
    val promptSections: String? = null,
    // HXA-217 / ADR-AGENT-005: compact request context manifest JSON recording input messages,
    // input IDs, and compaction boundary. Null for calls predating v28 or compaction summary calls.
    val requestManifest: String? = null,
    val ordinal: Long = 0,
    val createdAt: Long = 0,
    val settledAt: Long? = null,
    val toolMessageId: String? = null,
    val summaryRequest: Boolean = false,
    val budgetRequest: String? = null,
    val failureFacts: String? = null,
)

/** architecture doc 9.1: `tool_calls` — canonical argsJson + immutable argsHash. */
@Entity(
    tableName = "tool_calls",
    foreignKeys =
        [
            ForeignKey(
                entity = TurnEntity::class,
                parentColumns = ["id"],
                childColumns = ["turnId"],
                onDelete = ForeignKey.CASCADE,
            ),
            ForeignKey(
                entity = ModelCallEntity::class,
                parentColumns = ["id", "turnId"],
                childColumns = ["modelCallId", "turnId"],
                onDelete = ForeignKey.CASCADE,
            ),
        ],
    indices = [
        Index(value = ["turnId", "callId"], unique = true),
        Index(value = ["turnId", "ordinal"], unique = true),
        Index(value = ["modelCallId", "turnId"]), Index(value = ["modelCallId", "callIndex"], unique = true),
    ],
)
data class ToolCallEntity(
    @PrimaryKey val id: String,
    val turnId: String,
    val callId: String,
    val name: String,
    val version: String,
    val argsJson: String,
    val argsHash: String,
    val state: String,
    val modelIntent: String? = null,
    val modelCallId: String? = null,
    val callIndex: Int? = null,
    val ordinal: Long = 0,
    val createdAt: Long = 0,
    val executionStarted: Boolean? = null,
    val jobObservation: String? = null,
    val correctableRejection: Boolean? = null,
)

/** architecture doc 9.1: `tool_results` — one result per tool call, verified flag. */
@Entity(
    tableName = "tool_results",
    foreignKeys =
        [
            ForeignKey(
                entity = ToolCallEntity::class,
                parentColumns = ["id"],
                childColumns = ["toolCallId"],
                onDelete = ForeignKey.CASCADE,
            ),
        ],
    indices = [Index("toolCallId", unique = true), Index("contentRef")],
)
data class ToolResultEntity(
    @PrimaryKey val id: String,
    val toolCallId: String,
    val status: String,
    val summary: String,
    val contentRef: String?,
    val verified: Boolean,
)

/**
 * architecture doc 9.1: `approvals` — one-time, per ToolCall, with decision audit.
 * `bindingHash` is the full ApprovalBinding hash —
 * tool/version/schema/scope/session/target/UI token/args — not just the argument digest.
 * `expiresAt` bounds the approval window; an expired record cannot authorize execution.
 * Only `APPROVED` records can mint/consume a proof (doc 9.2).
 */
@Entity(
    tableName = "approvals",
    foreignKeys =
        [
            ForeignKey(
                entity = ToolCallEntity::class,
                parentColumns = ["id"],
                childColumns = ["toolCallId"],
                onDelete = ForeignKey.CASCADE,
            ),
        ],
    indices = [Index("toolCallId", unique = true)],
)
data class ApprovalEntity(
    @PrimaryKey val id: String,
    val toolCallId: String,
    val bindingHash: String,
    val decision: String?,
    val decidedAt: Long?,
    val consumedAt: Long?,
    val expiresAt: Long,
    val imageRecipientHash: String? = null,
    val imageArgsHash: String? = null,
    val imageSourceHash: String? = null,
    val imageArtifactId: String? = null,
    val imageArtifactHash: String? = null,
)

/**
 * doc 11 section 4 (roadmap HXA-037): `interaction_receipts` — structured user questions
 * with one-time receipts. A question is bound to session/turn/requestId/version/expiry;
 * the answer is consumed EXACTLY ONCE (state guard in SQL). A receipt is deliberately NOT
 * an approval proof: there is no binding hash here, no mint path, and no receipt operation
 * ever touches the `approvals` table — a user answer can never substitute an Approval
 * Proof (type-level and table-level separation). [questionSummary] is a bounded redacted
 * summary (<=512 chars, no sensitive body); [answerHash] stores the SHA-256 of the answer
 * (the answer BODY is owned by the conversation message, not this table).
 */
@Entity(tableName = "interaction_receipts")
data class InteractionReceiptEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val turnId: String,
    val requestId: String,
    val version: Int,
    val questionSummary: String,
    val state: String,
    val createdAt: Long,
    val expiresAt: Long,
    val answerHash: String?,
    val answeredAt: Long?,
)

/**
 * architecture doc 9.1: `executions` — runtime, limits, exit code / signal. One row per tool
 * call (same per-call convention as `approvals`/`tool_results`): `byToolCall` returns a single
 * row, so duplicates are rejected at the schema level.
 */
@Entity(
    tableName = "executions",
    foreignKeys =
        [
            ForeignKey(
                entity = ToolCallEntity::class,
                parentColumns = ["id"],
                childColumns = ["toolCallId"],
                onDelete = ForeignKey.CASCADE,
            ),
        ],
    indices = [Index("toolCallId", unique = true)],
)
data class ExecutionEntity(
    @PrimaryKey val id: String,
    val toolCallId: String,
    val runtime: String,
    val limitsJson: String,
    val exitCode: Int?,
    val signal: String?,
)

/** architecture doc 9.1: `artifacts` — file + hash first, then this row. */
@Entity(
    tableName = "artifacts",
    foreignKeys =
        [
            ForeignKey(
                entity = SessionEntity::class,
                parentColumns = ["id"],
                childColumns = ["sessionId"],
                onDelete = ForeignKey.CASCADE,
            ),
        ],
    indices = [Index(value = ["sessionId", "relativePath"], unique = true)],
)
data class ArtifactEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    /**
     * The file's FULL `scope:` model reference — e.g. `scope:app:output/a2a/...` — not a
     * bare scope-relative path: the artifact's identity carries its real scope so the unique
     * key, every lookup, open, and invalidation check resolve it against exactly that scope.
     */
    val relativePath: String,
    val mediaType: String,
    val size: Long,
    val sha256: String,
    /**
     * The turn that last wrote this file lets the artifact dashboard show which session/turn
     * produced it. NULL is valid for registrations without turn context (e.g. A2A task artifacts).
     */
    val turnId: String? = null,
    /** Internal observations remain retained but are not user deliverables. */
    @androidx.room.ColumnInfo(defaultValue = "'OUTPUT'") val purpose: String = "OUTPUT",
)
