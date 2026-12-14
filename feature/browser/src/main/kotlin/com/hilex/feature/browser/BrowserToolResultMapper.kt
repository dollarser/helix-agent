package com.hilex.feature.browser

import com.hilex.feature.browser.snapshot.SnapshotNode
import com.hilex.tools.browser.ActionOutcome
import com.hilex.tools.browser.ActionStatus
import com.hilex.tools.browser.BrowserNodeView
import com.hilex.tools.browser.ScrollOutcome
import com.hilex.tools.browser.ScrollStatus
import com.hilex.tools.browser.SensitiveFieldClassifier
import com.hilex.tools.browser.SnapshotOutcome
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

internal object BrowserToolResultMapper {
    private val actionJson = Json { ignoreUnknownKeys = true }

    // A click can start loading before its own callback. Only the dispatch receipt survives,
    // never a claim about the destination. A retired owner/host supplies no live tab.
    fun fixedResult(
        raw: String?,
        original: BrowserTab,
        live: BrowserTab?,
        clickTarget: SnapshotNode?,
    ): EvalFixedOutcome.Result {
        val samePage = live?.id == original.id && live.navigationGeneration == original.navigationGeneration
        val accepted =
            when {
                !samePage -> false
                !live.isLoading -> true
                clickTarget == null || raw == null || live.error != null || live.stopped -> false
                else -> performedClick(raw, clickTarget)
            }
        return EvalFixedOutcome.Result(raw.takeIf { accepted })
    }

    private fun performedClick(
        raw: String,
        target: SnapshotNode,
    ): Boolean {
        val obj = parseActionRaw(raw) ?: return false
        val expected =
            mapOf(
                "v" to JsonPrimitive(1),
                "nodeIndex" to JsonPrimitive(target.index),
                "tag" to JsonPrimitive(target.tag),
                "role" to JsonPrimitive(target.role),
                "status" to JsonPrimitive("performed"),
                "reason" to JsonPrimitive(""),
            )
        val fields = listOf("type", "autocomplete", "nameId", "placeholder")
        return expected.all { (key, value) -> obj[key] == value } &&
            fields.all { (obj[it] as? JsonPrimitive)?.isString == true } &&
            mapAction(raw, target.index).status == ActionStatus.PERFORMED
    }

    fun successSnapshot(s: com.hilex.feature.browser.snapshot.BrowserSnapshot): SnapshotOutcome =
        SnapshotOutcome(
            ok = true,
            tabId = s.tabId,
            url = s.url.text,
            title = s.title.text,
            origin = s.origin,
            navigationGeneration = s.navigationGeneration,
            fingerprint = s.fingerprint,
            truncated = s.truncated,
            nodeCount = s.nodeCount,
            nodes =
                s.nodes.map { n ->
                    BrowserNodeView(
                        index = n.index,
                        role = n.role,
                        text = n.text.text,
                        value = n.value?.text.orEmpty(),
                        href = n.href?.text.orEmpty(),
                        name = n.name?.text.orEmpty(),
                        token = n.token,
                    )
                },
            message = "",
            observedAtMillis = s.mintedAtMillis,
            text = s.text.text,
            textTruncated = s.textTruncated,
        )

    fun failedSnapshot(
        tabId: String,
        message: String,
    ): SnapshotOutcome =
        SnapshotOutcome(
            ok = false,
            tabId = tabId,
            url = "",
            title = "",
            origin = "",
            navigationGeneration = 0,
            fingerprint = "",
            truncated = false,
            nodeCount = 0,
            nodes = emptyList(),
            message = message,
        )

    /**
     * Maps a fixed action script's raw JSON result to an [ActionOutcome], applying the host
     * sensitive-field re-validation (authoritative, fail-closed over the script's own gate).
     */
    @Suppress("ReturnCount")
    fun mapAction(
        raw: String?,
        nodeIndex: Int,
    ): ActionOutcome {
        if (raw == null) return ActionOutcome(ActionStatus.UNKNOWN, nodeIndex, "", "", "effect-uncertain")
        val obj = parseActionRaw(raw) ?: return ActionOutcome(ActionStatus.ERROR, nodeIndex, "", "", "bad result")
        val tag = obj.str("tag")
        val role = obj.str("role")
        val status = obj.str("status")
        val verdict =
            SensitiveFieldClassifier.classify(
                tag = tag,
                type = obj.str("type"),
                autocomplete = obj.str("autocomplete"),
                nameId = obj.str("nameId"),
                placeholder = obj.str("placeholder"),
            )
        if (verdict is SensitiveFieldClassifier.Verdict.Sensitive) {
            return ActionOutcome(ActionStatus.REFUSED, nodeIndex, tag, role, SensitiveFieldClassifier.reasonOf(verdict))
        }
        return when (status) {
            "performed" -> {
                ActionOutcome(ActionStatus.PERFORMED, nodeIndex, tag, role, "")
            }

            "refused" -> {
                ActionOutcome(
                    ActionStatus.REFUSED,
                    nodeIndex,
                    tag,
                    role,
                    obj.str("reason").ifEmpty { "sensitive-field" },
                )
            }

            "not-a-field" -> {
                ActionOutcome(ActionStatus.REFUSED, nodeIndex, tag, role, "not-a-field")
            }

            "stale-target", "not-found" -> {
                ActionOutcome(ActionStatus.STALE_TOKEN, nodeIndex, tag, role, status)
            }

            "" -> {
                ActionOutcome(ActionStatus.ERROR, nodeIndex, tag, role, "bad result")
            }

            else -> {
                ActionOutcome(ActionStatus.ERROR, nodeIndex, tag, role, status)
            }
        }
    }

    @Suppress("ReturnCount")
    fun mapScroll(
        raw: String?,
        dx: Int,
        dy: Int,
    ): ScrollOutcome {
        if (raw == null) return ScrollOutcome(ScrollStatus.TIMED_OUT, dx, dy, "")
        val obj = parseActionRaw(raw) ?: return ScrollOutcome(ScrollStatus.ERROR, dx, dy, "bad result")
        return if (obj.bool("ok")) {
            ScrollOutcome(ScrollStatus.SCROLLED, dx, dy, "")
        } else {
            ScrollOutcome(ScrollStatus.ERROR, dx, dy, "scroll failed")
        }
    }

    @Suppress("SwallowedException")
    private fun parseActionRaw(raw: String): JsonObject? =
        try {
            actionJson.parseToJsonElement(raw) as? JsonObject
        } catch (e: SerializationException) {
            null
        }

    private fun JsonObject.str(key: String): String =
        this[key]
            ?.jsonPrimitive
            ?.takeIf { it.isString }
            ?.content
            .orEmpty()

    private fun JsonObject.bool(key: String): Boolean = this[key]?.jsonPrimitive?.booleanOrNull ?: false
}
