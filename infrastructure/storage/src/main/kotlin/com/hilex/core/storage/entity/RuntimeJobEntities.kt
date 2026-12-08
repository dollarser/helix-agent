package com.hilex.core.storage.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Host-side identity and receipts; runtime-owned execution files remain in the private runtime. */
@Entity(
    tableName = "proot_jobs",
    foreignKeys = [
        ForeignKey(
            entity = ToolCallEntity::class,
            parentColumns = ["turnId", "callId"],
            childColumns = ["turnId", "toolCallId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["turnId", "toolCallId"])],
)
data class ProotJobEntity(
    @PrimaryKey val toolCallId: String,
    val turnId: String,
    val binding: String,
    val observedBoot: Int? = null,
    val savedResult: String? = null,
    val terminal: String? = null,
    val settledCommit: String? = null,
    val disposed: String? = null,
    val collectedCommit: String? = null,
)

@Entity(
    tableName = "subscription_jobs",
    foreignKeys = [
        ForeignKey(
            entity = ModelCallEntity::class,
            parentColumns = ["id"],
            childColumns = ["modelCallId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class SubscriptionJobEntity(
    @PrimaryKey val modelCallId: String,
    val binding: String,
)
