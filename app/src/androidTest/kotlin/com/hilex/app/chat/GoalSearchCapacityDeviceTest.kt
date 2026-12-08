package com.hilex.app.chat

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.agent.contextCompactionRound
import com.hilex.app.infrastructure.agent.GoalTurnStart
import com.hilex.app.infrastructure.chat.AttachmentStagingSupport
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.test.FixtureGoalRunCoordinator
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.app.tool.ToolPipeline
import com.hilex.core.agent.ContextCapacity
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.TurnContextRequest
import com.hilex.core.model.AgentMode
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SystemClock
import com.hilex.core.model.ToolAvailabilityScope
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.mapping.StoredGoal
import com.hilex.feature.files.AttachmentImporter
import com.hilex.provider.api.ProviderContextSettings
import com.hilex.tools.framework.ToolOrigin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Uses the official route identity for local request construction only; no probe or provider call. */
class GoalSearchCapacityDeviceTest {
    private val container = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
    private val storage = container.storage
    private val providers = container.providerService
    private val session = UUID.randomUUID().toString()
    private val control = RunControlConfig(AgentMode.GOAL, false, TurnBudgets(128))
    private val model = "fixture-search"

    private enum class Search { NATIVE, LOCAL, DISABLED }

    private suspend fun createProvider() =
        providers.create(
            ProviderDraft(
                null,
                "Projection fixture",
                ProviderProtocol.OPENAI_RESPONSES,
                NormalizedEndpoint.parse("https://api.openai.com/v1"),
                model,
                "{}",
                false,
            ),
            null,
        )

    @Test fun previewAndSendAgreeAcrossNativeLocalAndSessionDisabledBoundaries() =
        runBlocking {
            val provider = createProvider()
            storage.sessions.create(session, "Projection fixture", provider, model, 1)
            val goals = FixtureGoalRunCoordinator(storage, SystemClock()) { UUID.randomUUID().toString() }
            val goal = goals.create("Verify the result", listOf("Preserve original evidence"), GoalBudgets())
            try {
                storage.messages.append("history:$session", session, null, "USER", "TEXT", "history ".repeat(1500))
                val cases =
                    Search.entries.associateWith { mode ->
                        configure(mode)
                        assembler(mode)
                    }
                val target = ToolVisualFeedback.Target(session, null, providers.storedConfig(provider), model)
                val previews =
                    cases.mapValues { (mode, assembler) ->
                        configure(mode)
                        assembler.buildGoalPreview(target, control, storage.goals.resolve(goal)).also {
                            checkSearch(mode, it)
                        }
                    }
                val checked = checkPreviews(provider, storage.goals.resolve(goal), cases, previews)
                assertTrue(storage.turns.listBySession(session).isEmpty())
                val start =
                    GoalTurnStart(
                        goal,
                        GoalWakeReason.USER_OPEN,
                        TurnStartSpec(session, "t:$session", "m:$session", "{}", "Verify the result"),
                        control.budgets,
                    )
                val turn = requireNotNull(goals.start(start)).coordinator
                try {
                    cases.forEach { (mode, assembler) ->
                        configure(mode)
                        val sent = assembler.build(session, turn.id, null, control)
                        checkSearch(mode, sent)
                        assertEquals(previews.getValue(mode).messages, sent.messages)
                        assertEquals(previews.getValue(mode).tools, sent.tools)
                        checked.getValue(mode).forEach { (window, fits) ->
                            val round = contextCompactionRound(storage, session, turn.id, settings(window), false)
                            assertEquals("send $mode at $window", fits, round.prepare(sent).request != null)
                        }
                    }
                } finally {
                    turn.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, "USER_STOP"))
                }
            } finally {
                configure(Search.LOCAL)
                storage.sessions.archive(session, System.currentTimeMillis())
                providers.delete(provider)
            }
        }

    private suspend fun checkPreviews(
        provider: String,
        goal: StoredGoal,
        cases: Map<Search, ChatRequestAssembler>,
        previews: Map<Search, TurnContextRequest>,
    ): Map<Search, Map<Long, Boolean>> {
        val boundaries =
            previews.mapValues { (_, request) ->
                val required = ContextCapacity.projectRequest(request, settings(ProviderContextSettings.MIN_WINDOW))
                required.inputTokens() + required.maxOutputTokens
            }
        assertTrue(boundaries.getValue(Search.LOCAL) > boundaries.getValue(Search.NATIVE))
        val windows = boundaries.values.flatMap { listOf(it - 1, it) }.distinct()
        return cases.mapValues { (mode, assembler) ->
            configure(mode)
            windows.associateWith { window ->
                providers.saveContextSettings(provider, model, settings(window))
                assembler.contextFits(session, control, goal).also {
                    assertEquals("preview $mode at $window", window >= boundaries.getValue(mode), it)
                }
            }
        }
    }

    private fun settings(window: Long) = ProviderContextSettings(manualWindow = window, autoCompact = false)

    private fun configure(mode: Search) {
        container.sessionPermissionEdit.setToolAvailability(
            ToolOrigin.BuiltInOrigin.canonicalOf(),
            "web_search",
            ToolAvailabilityScope.SESSION,
            session,
            mode == Search.DISABLED,
            System.currentTimeMillis(),
        )
    }

    private fun checkSearch(
        mode: Search,
        request: TurnContextRequest,
    ) {
        assertEquals(mode == Search.NATIVE, request.nativeWebSearch)
        assertEquals(mode == Search.LOCAL, request.tools.any { it.name.value == "web_search" })
    }

    private fun assembler(mode: Search): ChatRequestAssembler {
        val base = container.toolPipeline
        // Independent discovery worksets so disabling one case cannot unload the other case's local schema.
        val pipeline =
            ToolPipeline(
                base.registry,
                base.dispatcher,
                base.broker,
                base.auditSink,
                base.scheduler,
                disabledToolFilter = base.disabledToolFilter,
            )
        val found = pipeline.mcpDiscovery.search(session, "web_search", 1)
        assertEquals(mode != Search.DISABLED, found.isNotEmpty())
        val attachments =
            AttachmentStagingSupport(
                AttachmentImporter(container.featureFiles.importPipeline),
                "app",
                { error("No attachment in fixture") },
                { error("No attachment in fixture") },
            )
        return ChatRequestAssembler(
            storage,
            providers,
            pipeline,
            attachments,
            nativeWebSearchEnabled = { mode != Search.LOCAL },
        )
    }
}
