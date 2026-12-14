package com.hilex.app.eval

import com.hilex.app.chat.UserQuestionService
import com.hilex.app.goal.goalModelReport
import com.hilex.app.infrastructure.agent.RoomGoalOwnership
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.provider.ProviderSetup
import com.hilex.app.todo.TaskLedgerProjection
import com.hilex.app.tool.DevicePageTool
import com.hilex.core.model.AgentMode
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.TurnState
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.junit.Test
import java.util.UUID

class LiveSession94DeviceTest {
    @Test fun sharedHistory() =
        liveSession94 {
            val target = target()
            val code = UUID.randomUUID().toString().take(12)
            val body = "Harbor manifest. " + "Cargo cleared. ".repeat(20) + "Seal $code"
            val message = db.messages.append(UUID.randomUUID().toString(), target, null, "USER", "TEXT", body)
            val turn =
                request(
                    "请列出我共享给你的会话，核对 Archive-$tag 的标题和归档状态，列出它的历史消息编号，" +
                        "搜索 Harbor 并读出命中消息的全文，告诉我末尾的封签号码。",
                )
            check(
                results(turn, "session_list").any {
                    it.entries().any { row ->
                        row.getString("sessionId") == target
                    }
                },
            )
            check(
                results(turn, "session_status").any {
                    it.getString("sessionId") == target && it.getString("title") == "Archive-$tag" &&
                        !it.getBoolean("archived")
                },
            )
            for (name in listOf("session_history", "session_search")) {
                check(
                    results(turn, name).any {
                        it.optString("sessionId") == target &&
                            it.entries().any { row -> row.getString("messageId") == message.id }
                    },
                ) { "Missing target message from $name" }
            }
            check(
                results(turn, "session_read").any {
                    it.getString("messageId") == message.id && it.getString("content") == body
                },
            )
            check(code in answer(turn))
        }

    @Test fun organizeSharedConversation() =
        liveSession94 {
            val target = target()
            val turn = request("请把共享会话 Archive-$tag 改名为 Closed-$tag 并归档。")
            for (name in listOf("session_rename", "session_archive")) {
                check(
                    results(turn, name).any { it.getString("sessionId") == target && it.getBoolean("applied") },
                ) { name }
            }
            val archived = db.sessions.resolve(target)
            check(archived.title == "Closed-$tag" && archived.archivedAt != null)
            val restore = request("我还需要这个会话，请取消 Closed-$tag 的归档。")
            check(
                results(restore, "session_restore").any {
                    it.getString("sessionId") == target &&
                        it.getBoolean("applied")
                },
            )
            check(db.sessions.resolve(target).let { it.archivedAt == null && it.title == archived.title })
        }

    @Test fun createEmptyConversation() =
        liveSession94 {
            c.sessionCreationService.setAllowed(source, true)
            val turn = request("请新建一个名为 Inbox-$tag 的空会话。")
            val result = result(turn, "session_create")
            val receipt = requireNotNull(db.sessionCreation.receipt(source, result.getString("requestKey")))
            check(receipt.sourceTurnId == turn && receipt.createdSessionId == result.getString("sessionId"))
            check(db.sessions.resolve(receipt.createdSessionId).title == "Inbox-$tag")
            check(db.turns.listBySession(receipt.createdSessionId).isEmpty())
            check(c.sessionAccessService.load(source).none { it.targetSessionId == receipt.createdSessionId })
        }

    @Test fun queueTask() =
        liveSession94 {
            val target = target(delegate = true)
            chat.openTestSessionControl(target, AgentMode.ACT)
            chat.openTestSessionControl(source, AgentMode.ACT)
            val turn = request("给共享会话 Archive-$tag 排入一个新任务，让它在自己的回复里写出 QUEUED-$tag。")
            verifyDelivery(target, turn, null, "QUEUED-$tag")
        }

    @Test fun steerActiveTask() =
        liveSession94 {
            val target = target(delegate = true)
            chat.openTestSessionControl(target, AgentMode.ACT)
            val active =
                send(
                    "请为虚构港口编写一份详细的十二个月运营方案，每个月约两百字。用会话任务清单持续记录各季度进度，最终交付全文。",
                    target,
                )
            chat.openTestSessionControl(source, AgentMode.ACT)
            check(!TurnState.valueOf(db.turns.resolve(active).state).isTerminal) { "Fixture missed the active turn" }
            val turn = request("给共享会话 Archive-$tag 当前正在执行的任务追加要求，交付的方案里必须包含编号 LIVE-$tag。")
            verifyDelivery(target, turn, active, "LIVE-$tag")
        }

    private suspend fun LiveSession94Fixture.verifyDelivery(
        target: String,
        turn: String,
        active: String?,
        token: String,
    ) {
        val name = if (active == null) "session_queue" else "session_steer"
        if (active != null && results(turn, name).isEmpty() &&
            TurnState.valueOf(db.turns.resolve(active).state).isTerminal
        ) {
            error("No verified steer. Target already ended at scoring time, check the active window")
        }
        val receipt = result(turn, name)
        check(receipt.getString("delivery") == if (active == null) "QUEUE" else "STEER")
        check(receipt.getBoolean("accepted") && receipt.getString("targetSessionId") == target)
        val id = receipt.getString("inputId")
        var input = requireNotNull(db.sessionInputs.get(id))
        check(input.delegation?.sourceSessionId == source && input.delegation?.sourceTurnId == turn)
        check(input.sessionId == target && input.expectedTurnId == active && token in db.sessionInputs.readText(input))
        while (input.requestModelCallId == null) {
            check(input.blockedReason == null) { "Delegation blocked" }
            delay(150)
            input = requireNotNull(db.sessionInputs.get(id))
        }
        val consumed = requireNotNull(input.consumedTurnId)
        check(active == null || consumed == active) { "Missed steer window, delivered to another turn" }
        check(db.modelCalls.resolve(requireNotNull(input.requestModelCallId)).turnId == consumed)
        check(token in answer(completed(consumed)))
    }

    @Test fun persistentGoal() =
        liveSession94 {
            val turn =
                request(
                    "请在本会话实际创建并启动持久目标，自动轮次上限 2。目标内容是计算 137 乘 29，" +
                        (
                            when {
                                detailed94 -> "这条消息只负责启动，等自动执行目标时再提交完成报告，"
                                natural94 -> "目标执行结束时提交完成报告，"
                                else -> "在绑定目标的执行轮次中实际用 goal_update 提交完成报告，"
                            }
                        ) +
                        "把编号 $tag 和数字结果写入该报告及最终回复。请将这些要求写入目标正文。",
                )
            val id = result(turn, "goal_create").getJSONObject("goal").getString("id")
            check(
                db.goalControls
                    .bySession(source)
                    .single()
                    .goalId == id,
            )
            val goal = db.goals.resolve(id)
            check(tag in goal.objective && goal.budgets.maxGoalRounds == 2)
            while (db.goals.resolve(id).state !in setOf("COMPLETED", "BLOCKED", "FAILED", "CANCELLED")) delay(150)
            val run = db.goalRuns.listByGoal(id).last()
            check(run.outcome == "MODEL_COMPLETED" && db.goals.resolve(id).state == "COMPLETED")
            val bound = db.turns.listBySession(source).single { db.goalTurnBindings.byTurn(it.id)?.runId == run.id }
            val report = requireNotNull(db.goalModelReport(completed(bound.id)))
            check(report.status == "complete" && tag in report.summary && "3973" in report.summary)
            check(answer(bound.id).let { tag in it && "3973" in it })
            val reportingCall = db.toolCalls.listByTurn(bound.id).last()
            check(reportingCall.name == "goal_update" && reportingCall.id == report.callId)
            val receipt = requireNotNull(verified(reportingCall))
            check(receipt.getString("action") == "complete" && receipt.getString("goal_id") == id)
            check(receipt.getString("summary") == report.summary)
            val reads = results(bound.id, "goal_get").mapNotNull { it.optJSONObject("goal") }
            check(reads.any { it.getString("id") == id && it.getLong("revision") == receipt.getLong("revision") })
            evidence94("outcome=true")
        }

    @Test fun editGoalBudget() =
        liveSession94 {
            val objective = "Synthetic manifest $tag"
            val id = chat.createGoal(objective, emptyList(), GoalBudgets(maxGoalRounds = 3))
            db.withTransaction { RoomGoalOwnership(db).bind(id, source) }
            val revision = requireNotNull(db.goalControls.find(id)).revision
            val turn = request("请查看本会话的当前目标，将自动轮次总上限改为 7，保留原目标内容，暂不启动。")
            val reads = results(turn, "goal_get").mapNotNull { it.optJSONObject("goal") }
            check(
                reads.any {
                    it.getString("id") == id && it.getString("objective") == objective &&
                        it.getLong("revision") == revision
                },
            )
            val staged = result(turn, "goal_update").getJSONObject("goal")
            check(staged.getString("id") == id && staged.getJSONObject("pending_change").getInt("max_goal_rounds") == 7)
            check(requireNotNull(db.goalControls.find(id)).revision > revision)
            check(db.goals.resolve(id).let { it.objective == objective && it.budgets.maxGoalRounds == 7 })
            check(db.goalRuns.listByGoal(id).isEmpty())
        }

    @Test fun reviewablePlan() =
        liveSession94(AgentMode.PLAN) {
            val turn = request("请提交一份可供我审核的正式计划，目标为 $tag 港口盘点，包括清点和复核两步及验收标准，暂不执行。")
            val result = result(turn, "plan_submit")
            val id = result.getString("planId")
            val row = db.plans.resolveEntity(id)
            check(row.state == "READY" && row.hash == result.getString("hash") && row.approvedSnapshot == null)
            val plan = db.plans.resolve(id)
            check(tag in plan.objective && plan.steps.size >= 2 && plan.acceptanceCriteria.isNotEmpty())
        }

    @Test fun ledgerAndQuestion() =
        liveSession94 {
            val turn =
                request(
                    if (natural94) {
                        if (detailed94) {
                            "请在任务清单中显示两个标题「清点 $tag」和「装运 $tag」，状态分别为已完成、受阻。发一张海运、空运二选一的单选卡。"
                        } else {
                            "更新当前任务清单，清点 $tag 已完成，装运 $tag 受阻。请发一张单选卡让我在海运和空运之间选一种。"
                        }
                    } else {
                        "请用 todo_write 把以下进度写入当前任务清单：清点 $tag 已完成，装运 $tag 受阻。" +
                            "请用 ask_user 发一张可选择的单选提问卡让我决定装运方式，两个选项是海运、空运。"
                    },
                )
            val items = result(turn, "todo_write").getJSONArray("items")
            val ledger = TaskLedgerProjection.forSession(db, source)
            check(ledger.size == items.length())
            check(ledger.any { tag in it.title && "清点" in it.title && it.state == "done" })
            check(ledger.any { tag in it.title && "装运" in it.title && it.state == "blocked" })
            val question = UserQuestionService(db).pending(source).single()
            check(result(turn, "ask_user").getString("questionId") == question.id)
            check(!question.multiple && question.options.toSet() == setOf("海运", "空运"))
        }

    @Test fun sessionDefaults() =
        liveSession94 {
            val original = chat.runControl.value
            val turn = request("请查出本会话使用的模型和模式，把本会话后续输入默认模式改成计划模式，保持模型和推理设置不变。")
            val inspect = result(turn, "settings_inspect")
            check(inspect.getString("currentProviderId") == BuiltInModel.PROVIDER_ID)
            check(inspect.getString("currentModel") == BuiltInModel.MODEL_ID)
            check(result(turn, "settings_apply").getBoolean("applied"))
            val saved = requireNotNull(db.sessionRunControls.forSession(source))
            check(
                saved.mode == AgentMode.PLAN && saved.reasoning == original.reasoning &&
                    saved.reasoning.name == inspect.getString("currentReasoning"),
            )
            check(
                db.sessions.resolve(source).let {
                    it.providerId == BuiltInModel.PROVIDER_ID &&
                        it.modelId == BuiltInModel.MODEL_ID
                },
            )
        }

    @Test fun providerEditorRequest() =
        liveSession94 {
            val endpoint = "https://example.invalid/v1"
            val turn =
                request(
                    "请打开自定义供应商编辑器，预填名称 $tag，协议 OpenAI Chat Completions，地址 $endpoint，模型 harbor。" +
                        "只需打开表单，密钥和保存由我处理。",
                )
            check(result(turn, "provider_setup").getString("status") == "navigation-requested")
            val pending = requireNotNull(DevicePageTool.pending.value)
            check(pending.route == "models?setupId=${pending.id}")
            check(
                pending.providerSetup ==
                    ProviderSetup.Custom(ProviderProtocol.OPENAI_CHAT_COMPLETIONS, tag, endpoint, "harbor"),
            )
            check(
                c.providerService.rows.value
                    .none { it.displayName == tag },
            )
        }

    private fun JSONObject.entries(): List<JSONObject> =
        getJSONArray("entries").let { rows ->
            List(rows.length()) { rows.getJSONObject(it) }
        }
}
