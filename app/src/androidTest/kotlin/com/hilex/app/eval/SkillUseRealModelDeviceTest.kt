package com.hilex.app.eval

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.account.isBuiltInCatalogUrl
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.input.InputSkillActivation
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Owner opt-in. Only bundled help and a synthetic session; no scripts, files or account mutations. */
class SkillUseRealModelDeviceTest {
    @Test fun explicitSkillReachesRealModelAndItsReferenceIsActuallyRead() =
        runBlocking {
            val optIn = InstrumentationRegistry.getArguments().getString("helixRealModel")
            assumeTrue(optIn != null)
            require(optIn == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            app.account.restore()
            check(app.account.signedIn.value)
            val c = app.awaitAppContainer()
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty(),
            )
            check(c.providerService.storedConfig(BuiltInModel.PROVIDER_ID).model == BuiltInModel.MODEL_ID)
            c.providerService.refreshModelCatalog(BuiltInModel.PROVIDER_ID)
            runCase(app, c, BuiltInModel.PROVIDER_ID)
        }

    private suspend fun runCase(
        app: HelixApplication,
        c: AppContainer,
        provider: String,
    ) {
        val previous = c.chatService.screen.value.openSessionId
        val trial = "skill-use-${UUID.randomUUID()}"
        val session = c.chatService.createSession("Synthetic skill consumption", provider, BuiltInModel.MODEL_ID)
        val probe = SkillConsumptionProbe(app, c, trial)
        val evidence = JSONObject().put("status", "failed").put("trial", trial)
        val start = SystemClock.elapsedRealtime()
        try {
            configureOwnedModelSession(c.storage, c.chatService, session, AgentMode.ACT)
            c.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            submitGuideQuestion(c, session, trial)
            verifyGuideAnswer(c, session, probe, evidence)
            evidence.put("status", "passed")
        } finally {
            finishOwnedCase(c.storage, c.chatService, session, probe::close, {
                evidence
                    .put("firstRequestConsumedSkill", probe.consumed)
                    .put("generationRequests", probe.requests)
                    .put("guideResultInFollowup", probe.guideResultInFollowup)
                    .put("elapsedMs", SystemClock.elapsedRealtime() - start)
                File(app.cacheDir, "skill-use-real-model.json").writeText(evidence.toString())
            }, { stopped ->
                if (stopped) {
                    probe.restore()
                    if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
                    c.storage.deleteSessionPermanently(session)
                }
            })
        }
    }

    private suspend fun submitGuideQuestion(
        c: AppContainer,
        session: String,
        trial: String,
    ) {
        val skill = c.skillRepository.list(session).single { it.key.name == "hilex-docs" }
        val activation =
            InputSkillActivation(
                skill.key.source.name,
                skill.key.name,
                trial,
                skill.key.ownerId,
            )
        val prompt =
            "Case $trial。仅查阅 Hilex 内置帮助：安装技能会不会自动执行附带脚本？" +
                "请读取本次技能的 references/zh-CN/index.md，再按索引读取技能与连接器的中文章节，引用安装行为的原文和来源文件名。" +
                "不要联网查询，不安装或执行任何内容，不修改设置。"
        val request = ChatSubmission(session, 0, trial, prompt, skillActivations = listOf(activation))
        val first =
            c.chatService
                .sendSubmission(request)
                .await()
                .outcome
        val outcome =
            if (first == ChatSubmissionOutcome.PendingConfirmation) {
                val disclosure = requireNotNull(c.chatService.screen.value.pendingDisclosure)
                check(disclosure.providerId == BuiltInModel.PROVIDER_ID && disclosure.attachments.isEmpty())
                check(!disclosure.hasHighSensitive)
                c.chatService
                    .confirmSubmission(request)
                    .await()
                    .outcome
            } else {
                first
            }
        check(outcome is ChatSubmissionOutcome.Accepted || outcome is ChatSubmissionOutcome.Enqueued) {
            "Synthetic input admission: $outcome"
        }
    }

    private suspend fun verifyGuideAnswer(
        c: AppContainer,
        session: String,
        probe: SkillConsumptionProbe,
        evidence: JSONObject,
    ) {
        val turnId =
            withTimeout(10_000) {
                while (c.storage.turns
                        .listBySession(session)
                        .isEmpty()
                ) {
                    delay(50)
                }
                c.storage.turns
                    .listBySession(session)
                    .single()
                    .id
            }
        val turn = awaitModelTurnOutcome(c.storage, turnId)
        val calls = c.storage.toolCalls.listByTurn(turn.id)
        val answer =
            c.storage.messages
                .listBySession(session)
                .filter { it.role == "ASSISTANT" && it.kind == "TEXT" }
                .mapNotNull { c.storage.messages.readContent(it) }
                .joinToString("\n")
        val reads =
            calls.filter {
                it.name == "skills_read" && it.state == "COMPLETED" &&
                    guideResourcePath(JSONObject(it.argsJson)).startsWith("references/")
            }
        evidence
            .put("turnState", turn.state)
            .put("toolCalls", calls.size)
            .put("referenceReads", reads.size)
            .put("failedTools", calls.count { it.state == "FAILED" })
            .put("answerCitesGuide", GUIDE_PASSAGE in answer && "skills-connectors.md" in answer)
        val code = turn.errorCode?.takeIf { it.matches(Regex("[A-Z0-9_]{1,80}")) }
        check(turn.state == "COMPLETED") { "Turn ${turn.state}, code=$code, steps=${turn.stepCount}" }
        check(probe.consumed) { "First request lacked the activated Skill" }
        check(reads.any { guideResourcePath(JSONObject(it.argsJson)) == "references/zh-CN/index.md" }) {
            "No completed resource read selected the Chinese guide index"
        }
        check(
            reads.any { call ->
                val result = c.storage.toolResults.byToolCall(call.id)
                guideResourcePath(JSONObject(call.argsJson)) == GUIDE_PATH && result?.verified == true &&
                    GUIDE_PASSAGE in
                    c.storage.toolResults
                        .readContent(result)
                        .orEmpty()
            },
        ) { "No verified chapter read persisted the guide passage" }
        check(probe.guideResultInFollowup) { "No subsequent tool result contained the guide passage" }
        val mutations = setOf("skills_install", "skills_enable", "skills_run", "write", "edit", "bash")
        check(calls.none { it.name in mutations })
        check(GUIDE_PASSAGE in answer && "skills-connectors.md" in answer)
    }
}

/** Captures only booleans/counts from the submitted request; headers and request bodies are never logged. */
private class SkillConsumptionProbe(
    app: HelixApplication,
    c: AppContainer,
    trial: String,
) {
    private val gate =
        OwnedModelRequestGate(
            File(app.filesDir, "closed-loop-eval/$trial.budget"),
            trial,
            createNew = true,
            bounded = false,
        )
    private val factory =
        c.providerService.javaClass
            .getDeclaredField("factory")
            .apply { isAccessible = true }
            .get(c.providerService)
    private val field = factory.javaClass.getDeclaredField("builtInWire").apply { isAccessible = true }
    private val original = field.get(factory) as com.hilex.app.account.BuiltInAccountWire

    @Volatile var consumed = false
        private set

    @Volatile var guideResultInFollowup = false
        private set

    @Volatile var requests = 0
        private set

    init {
        val delegate = original.newInvocation()
        field.set(
            factory,
            object : WireClient {
                override suspend fun open(request: WireRequest): WireResponse {
                    if (request.method == "GET" && request.body == null && isBuiltInCatalogUrl(request.url)) {
                        return delegate.open(request)
                    }
                    gate.admit(request)
                    requests++
                    val body = requireNotNull(request.body).toString(Charsets.UTF_8)
                    if (requests == 1) {
                        consumed = "# Hilex user guide" in body && "[USER SKILL ARGUMENTS]" in body && trial in body
                    } else {
                        guideResultInFollowup = guideResultInFollowup || containsGuideBackfill(JSONObject(body))
                    }
                    return delegate.open(request)
                }
            },
        )
    }

    fun close() = gate.close()

    fun restore() {
        field.set(factory, original)
    }
}

private const val GUIDE_PATH = "references/zh-CN/skills-connectors.md"
private const val GUIDE_PASSAGE = "安装不执行脚本"

private fun guideResourcePath(args: JSONObject): String =
    if (args.optString("source") == "BUILT_IN" && args.optString("name") == "hilex-docs" &&
        args.optString("ownerId").isEmpty()
    ) {
        args.optString("path")
    } else {
        ""
    }

private fun containsGuideBackfill(body: JSONObject): Boolean {
    val input = body.getJSONArray("input")
    val guideCalls = mutableSetOf<String>()
    for (index in 0 until input.length()) {
        val item = input.getJSONObject(index)
        val id = item.optString("call_id")
        if (id.isEmpty()) continue
        when (item.optString("type")) {
            "function_call" -> {
                if (item.optString("name") == "skills_read" &&
                    wireGuidePath(item) == GUIDE_PATH
                ) {
                    guideCalls.add(id)
                }
            }

            "function_call_output" -> {
                if (id in guideCalls && GUIDE_PASSAGE in item.optString("output")) return true
            }
        }
    }
    return false
}

// A malformed earlier model call is not evidence and must not prevent the retry from reaching the provider.
private fun wireGuidePath(item: JSONObject): String =
    try {
        guideResourcePath(JSONObject(item.optString("arguments")))
    } catch (_: org.json.JSONException) {
        ""
    }
