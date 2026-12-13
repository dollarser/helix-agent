package com.hilex.app.scheduled

import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.account.BuiltInAccountWire
import com.hilex.app.chat.MessageRunMetricsReader
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.provider.analysisHash
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Explicit opt-in; fresh isolated DB/context, only synthetic facts and the safe time_now tool. */
class ScheduledAgentLiveModelDeviceTest {
    @Test fun scheduledSyntheticTaskUsesRuntimeToolAndOriginalDestination(): Unit =
        runBlocking {
            val optIn = InstrumentationRegistry.getArguments().getString("helix.scheduledLive")
            org.junit.Assume.assumeTrue("Explicit scheduled live-model opt-in absent", optIn != null)
            require(optIn == "true")
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HelixApplication
            require(app.packageName == "com.hilex.agent.pro")
            val wire = liveWire(app)
            ScheduledRuntimeFixture(
                wire,
                accountIdentity = { app.account.identity },
                catalog =
                    app
                        .awaitAppContainer()
                        .providerService.builtInModels
                        .current(),
            ).use { f ->
                val attempt =
                    f.execute(
                        "这是合成验收任务。合成项目负责人 TEAM_SYNTH_42，预算137，增量42。" +
                            "请用 time_now 获取当前时间，用中文报告负责人、预算加增量之和，" +
                            "并逐字复制工具返回的完整 utcIso 字符串（包括小数秒）。",
                    )
                assertEquals("COMPLETED", attempt.state)
                val calls = f.storage.toolCalls.listByTurn(attempt.turnId)
                val times =
                    calls.filter { it.name == "time_now" }.mapNotNull { call ->
                        val result = f.storage.toolResults.byToolCall(call.id) ?: return@mapNotNull null
                        if (!result.verified || result.status != "SUCCEEDED") return@mapNotNull null
                        JSONObject(requireNotNull(f.storage.toolResults.readContent(result))).getString("utcIso")
                    }
                val answer =
                    f.storage.messages.byTurn(attempt.turnId).last {
                        it.role == "ASSISTANT" && it.kind == "TEXT"
                    }
                val body = requireNotNull(f.storage.messages.readContent(answer))
                assertTrue(body.contains("TEAM_SYNTH_42"))
                assertTrue(body.contains("179"))
                assertTrue("Actual model must consume exact tool output", times.any { it in body })
                assertDestination(f, attempt.turnId)
                recordMetrics(app, f, attempt.turnId, wire.requests)
                android.util.Log.i(
                    "HelixScheduledEvidence",
                    "scheduled-live=${BuiltInModel.MODEL_ID} " +
                        "attempt=COMPLETED plan=true originalSession=true toolVerified=true " +
                        "exactToolConsumption=true " +
                        "answerHash=${analysisHash(body)}",
                )
            }
        }

    private fun assertDestination(
        f: ScheduledRuntimeFixture,
        turnId: String,
    ) {
        assertTrue(
            f.storage.turns
                .listBySession("foreground")
                .isEmpty(),
        )
        assertEquals("foreground", f.chat.screen.value.openSessionId)
        assertEquals(
            "PLAN",
            f.storage.turnRuntimeRecords
                .find(turnId)
                ?.mode,
        )
        assertTrue(
            f.storage.modelCalls
                .listByTurn(turnId)
                .size >= 2,
        )
    }

    private suspend fun liveWire(app: HelixApplication): CountingScheduledLiveWire {
        app.account.restore()
        check(app.account.signedIn.value) { "Existing test account requires sign-in" }
        val discovery = app.awaitAppContainer().providerService.builtInModels
        discovery.refresh(false)
        val catalog = discovery.current()
        require(catalog.failure == null && BuiltInModel.MODEL_ID in catalog.models)
        return CountingScheduledLiveWire(BuiltInAccountWire(app.account))
    }

    private fun recordMetrics(
        app: HelixApplication,
        f: ScheduledRuntimeFixture,
        turnId: String,
        requests: Int,
    ) {
        val answer =
            f.storage.messages.byTurn(turnId).last {
                it.role == "ASSISTANT" &&
                    it.kind == "TEXT"
            }
        val metrics = MessageRunMetricsReader(f.storage).read(answer.id)
        assertEquals(requests, metrics.requests.size)
        assertTrue(metrics.requests.all { requireNotNull(it.observation).durationMs != null })
        File(app.cacheDir, "priority-live-metrics.json").writeText(
            JSONObject()
                .put("model", BuiltInModel.MODEL_ID)
                .put("realProvider", true)
                .put("generationRequests", requests)
                .put("requestsWithReportedTokens", metrics.requests.count { it.outputTokens != null })
                .put("clientTimingsPersisted", true)
                .put("toolBackfillConsumed", true)
                .put(
                    "totalRequestDurationMs",
                    metrics.requests.sumOf { requireNotNull(it.observation?.durationMs) },
                ).toString(),
        )
    }
}

private class CountingScheduledLiveWire(
    private val delegate: WireClient,
) : WireClient {
    var requests = 0
        private set

    override suspend fun open(request: WireRequest): WireResponse {
        require(request.method == "POST" && request.url == BuiltInModel.RESPONSES_URL)
        require(
            org.json.JSONObject(requireNotNull(request.body).toString(Charsets.UTF_8)).getString("model") ==
                BuiltInModel.MODEL_ID,
        )
        requests++
        return delegate.open(request)
    }
}
