# Agent 何时停轮：工具结果未知、循环保护与执行恢复的竞品核验

初审核验于 2026-12-10，修订和分层验收更新于 2026-12-11。问题来自一次 Android `ui_click`：第一次点击得到派发回执，第二次动作返回 `ACTION_OUTCOME_UNKNOWN`，随后原轮没有下一次模型请求。本文逐项比较上一轮审查发现的执行出口。Helix 基线为 `6a63a7f84` 上的当前工作树，竞品结论限于各处链接的版本和接口。研究不变更现行 [Turn 契约](../../adr/agent/001-turn-coordination.md) 或 [预算契约](../../adr/agent/006-model-data-budget-boundaries.md)。

## 结论

1. **单次工具失败通常可以交回模型，效果未知还需保留原调用身份。** 初审发现，单项待核查曾阻止已结算的整批进入下一次推理。现行实现允许符合原身份和授权条件的点击在活跃 Turn 内只读观察；动态 MCP 写入回执丢失时则保留原操作的未知效果，后续请求可读取恢复摘要。两条路径的模型输入和执行次数分别验收。
2. **主流实现允许宿主主动停轮。** 防循环有默认询问和直接中止两种做法，用户停止、不能构造合法请求、资源边界也可直接结束一次尝试。观察到相同结果足以质疑原方法，单凭出现次数不足以判定整个业务目标失败。
3. **应先纠正错误归因，再决定是否修改策略。** 审批未送达、一个并发调用被取消、合法 usage 尾帧与终态落在同一读取块，是三类不同故障。前两项须核对调用阶段与取消来源，第三项属于传输适配，无需交给模型猜测。

## 从这次点击看停轮的决策权

| 执行时刻 | 可以证明什么 | 对下一步的意义 |
| --- | --- | --- |
| 派发前被拒，如旧节点令牌失效 | 这次工具没有使用该令牌执行动作 | 可以把失败回给模型。仍有观察权限时，可以读取新快照并重新判断。 |
| 收到正常动作回执 | 输入后端报告已派发。目标应用最终是否完成业务操作需要独立证据 | 可以检查当前画面或直接业务事实。Android 节点 API 的返回值描述被调用的动作；它没有给出后续业务事务的回执。[Android 15 AOSP `performAction`](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/view/accessibility/AccessibilityNodeInfo.java#L1935-L1949) |
| 已开始，随后效果未知 | 执行可能已经生效。Helix 特权语义路径在后端返回后重验授权，也处理后端缺少动作结果的情况。原记录不足以区分此次具体原因 | 原调用应保留 UNKNOWN。读取新画面需要当前授权；看到 Chrome 可以证明观察时的画面，单靠它无法归因到某一次点击。[Helix 特权语义动作](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationPrivilegedSemanticHost.kt) |
| 全批结算 | Helix 已有兄弟调用的结果。任一 `reviewCallId` 会让循环在 `openNextModelCall` 前返回，原 Turn 停在 `NEEDS_REVIEW` | `observeAfter` 是工具内部读取。即使它附带了观察，原轮模型也没有机会消费本批结果后再选方法。恢复服务只有找到原操作绑定的具体只读目标，才可另建核查轮。[AgentLoop](../../../core/agent/src/main/kotlin/com/hilex/core/agent/AgentLoop.kt) · [恢复契约](../../adr/agent/001-turn-coordination.md) |

**最接近未知效果的直接证据来自 DeepSeek Harness 的崩溃恢复。** 在固定提交 `d7432673`，助手提出调用但没有持久调用记录时，恢复生成 `TOOL_NOT_STARTED`；有调用而无持久结果时生成 `TOOL_OUTCOME_UNKNOWN`。后一种结果向模型说明，可重试只读或幂等工作，可能有副作用的要先核对状态或询问用户。恢复会补齐旧轮的 `interrupted` 终态。它支持“区分执行阶段、未知事实进入模型历史、不得盲重放”，但不能证明产品在活跃驱动收到 UNKNOWN 后会在同一 Turn 自动读屏。[持久层的模型语义](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence/README.md#L129-L155) · [调用前的耐久屏障](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-checkpoint-policy/README.md#L44-L49)

## 工具失败后，模型能否看见结果

Anthropic 官方 Computer Use 示例给出了从电脑工具错误到下一次请求的完整源码路径。例如，截图失败可以抛出 `ToolError`；工具集合将它转换为 `ToolFailure`，采样循环把错误编码为带 `is_error` 的 `tool_result`，追加到 `messages`。继续循环时，下一次 Messages API 调用使用这份历史。模型此时可以选择截图、解释错误或结束。源码证明错误会进入后续请求；本次没有观测到真实模型在一次点击回执丢失后选择截图，也不能用这个示例推定 Claude Code 的产品默认行为。[截图失败](https://github.com/anthropics/anthropic-quickstarts/blob/e8af19b80b483eb805b54e1559a3498a32006535/computer-use-demo/computer_use_demo/tools/computer.py#L199-L242) · [工具异常转换](https://github.com/anthropics/anthropic-quickstarts/blob/e8af19b80b483eb805b54e1559a3498a32006535/computer-use-demo/computer_use_demo/tools/collection.py#L48-L62) · [结果编码](https://github.com/anthropics/anthropic-quickstarts/blob/e8af19b80b483eb805b54e1559a3498a32006535/computer-use-demo/computer_use_demo/loop.py#L352-L380) · [结果加入历史](https://github.com/anthropics/anthropic-quickstarts/blob/e8af19b80b483eb805b54e1559a3498a32006535/computer-use-demo/computer_use_demo/loop.py#L220-L241) · [下一次模型调用](https://github.com/anthropics/anthropic-quickstarts/blob/e8af19b80b483eb805b54e1559a3498a32006535/computer-use-demo/computer_use_demo/loop.py#L118-L177)

OpenAI Agents Python SDK v0.6.2 的函数工具默认把异常转为错误文本，普通工具的 `tool_use_behavior` 默认为 `run_llm_again`，即执行后再让模型处理结果。调用方也可以显式配置 `stop_on_first_tool` 或让异常向外抛。值得注意的是，该版本默认错误文案甚至建议重试，因此它只为**错误可回填**提供先例，无法充当**效果未知时重做操作**的授权或依据。[函数工具错误契约](https://github.com/openai/openai-agents-python/blob/v0.6.2/src/agents/tool.py#L164-L171) · [默认错误处理](https://github.com/openai/openai-agents-python/blob/v0.6.2/src/agents/tool.py#L487-L489) · [默认配置](https://github.com/openai/openai-agents-python/blob/v0.6.2/src/agents/tool.py#L529-L535) · [工具后的模型循环](https://github.com/openai/openai-agents-python/blob/v0.6.2/src/agents/agent.py#L207-L221)

**用户拒绝与工具失败要分别核验。** OpenCode v1.2.0 对普通工具错误记录错误部件；若错误为权限拒绝或问题被拒绝，把 `blocked` 设置为 `shouldBreak`。`experimental.continue_loop_on_deny` 只有显式设为 `true` 才取消这个默认中断选择。Helix 的普通审批拒绝只结算当前调用，同批在有容量时可以做其他已授权工作；等整批按序回填后模型才继续。两者代表不同的产品选择。无论采用哪种，模型都不能将同一请求换个措辞再越过拒绝。[OpenCode 错误分支](https://github.com/anomalyco/opencode/blob/ffc000de8e446c63d41a2e352d119d9ff43530d0/packages/opencode/src/session/processor.ts#L198-L227) · [默认配置读取](https://github.com/anomalyco/opencode/blob/ffc000de8e446c63d41a2e352d119d9ff43530d0/packages/opencode/src/session/processor.ts#L45-L49) · [处理器返回 `stop`](https://github.com/anomalyco/opencode/blob/ffc000de8e446c63d41a2e352d119d9ff43530d0/packages/opencode/src/session/processor.ts#L410-L415) · [Helix 审批与同批并发用例](../../../app/src/androidTest/kotlin/com/hilex/app/chat/SessionInputApprovalDeviceTest.kt)

**`ask_user` 可以有两种正当语义。** DeepSeek 区分必须等答案的 `ask()` 和可先等一段时间再做独立工作的 `askTimed()`。后者超时只结束前台等待，原问题仍可答复；晚到答案成为输入。Helix 则立即持久化问题并返回 `AWAITING_ANSWER`。这为“问题仍开放时做独立工作”提供了同层先例，但不允许在缺少答案时自行猜测授权，也不能把用户关闭面板当作同意。[DeepSeek 等待及回填](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/interaction/user-questions/README.md#L25-L45) · [Helix 提问工具](../../../app/src/main/kotlin/com/hilex/app/chat/UserQuestionTool.kt)

### 同一次点击、同一批调用与同一次审批

| 场景 | 可核验的行为及其边界 |
| --- | --- |
| 点击指令已执行，随后的截图失败 | Anthropic 示例先运行点击命令，再截图；上文的错误回填路径因此也覆盖点击后的截图失败。OpenAI Agents Python v0.27.0 的电脑工具同样先点击再截图，驱动抛异常时执行器向上抛出，尚未构造 `computer_call_output`。两处都无法从截图失败判断目标应用是否响应，也没有建立可安全重做点击的先例。[Anthropic 点击](https://github.com/anthropics/anthropic-quickstarts/blob/e8af19b80b483eb805b54e1559a3498a32006535/computer-use-demo/computer_use_demo/tools/computer.py#L396-L416) · [命令后截图](https://github.com/anthropics/anthropic-quickstarts/blob/e8af19b80b483eb805b54e1559a3498a32006535/computer-use-demo/computer_use_demo/tools/computer.py#L267-L277) · [OpenAI 点击](https://github.com/openai/openai-agents-python/blob/3da5edaaaf56f0725f5f7f9eb8a87ccd9b99766f/src/agents/run_internal/tool_actions.py#L245-L256) · [截图](https://github.com/openai/openai-agents-python/blob/3da5edaaaf56f0725f5f7f9eb8a87ccd9b99766f/src/agents/run_internal/tool_actions.py#L307-L311) · [异常和回执构造顺序](https://github.com/openai/openai-agents-python/blob/3da5edaaaf56f0725f5f7f9eb8a87ccd9b99766f/src/agents/run_internal/tool_actions.py#L147-L177) |
| 一批工具中有一项被取消 | Gemini CLI v0.73.0 对普通工具的混合批次可合并取消项和其他已结算项，发起下一次模型请求；全部取消另走分支。交互式调度器默认还会取消排队中的工具，已开始的兄弟调用不在该队列内。不能据此推定任意已派发工具都支持单项中止。[拒绝分支](https://github.com/google-gemini/gemini-cli/blob/749d4f22852febf6f7e56cc5005ec052b6faffb2/packages/core/src/scheduler/scheduler.ts#L796-L809) · [排队范围](https://github.com/google-gemini/gemini-cli/blob/749d4f22852febf6f7e56cc5005ec052b6faffb2/packages/core/src/scheduler/state-manager.ts#L212-L228) · [混合与全取消](https://github.com/google-gemini/gemini-cli/blob/749d4f22852febf6f7e56cc5005ec052b6faffb2/packages/cli/src/ui/hooks/useGeminiStream.ts#L2303-L2348) · [续轮提交](https://github.com/google-gemini/gemini-cli/blob/749d4f22852febf6f7e56cc5005ec052b6faffb2/packages/cli/src/ui/hooks/useGeminiStream.ts#L2391-L2398) |
| 审批投递失败或用户明确拒绝 | Codex 的命令审批测试区分 `approval request failed` 与 `rejected by user`，并检查发往模拟模型端点的原因文本。补丁审批中，两种原因可能同显 `Declined`；测试另查回填原因及目标文件未创建。Helix 的验收也应同时检查审批事实、目标执行器进入次数和模型收到的原因。[命令用例](https://github.com/openai/codex/blob/e238de1bcd1053af0d24da373a37391f5dd4df63/codex-rs/app-server/tests/suite/v2/turn_start.rs#L3280-L3311) · [请求断言](https://github.com/openai/codex/blob/e238de1bcd1053af0d24da373a37391f5dd4df63/codex-rs/app-server/tests/suite/v2/turn_start.rs#L3473-L3487) · [补丁断言](https://github.com/openai/codex/blob/e238de1bcd1053af0d24da373a37391f5dd4df63/codex-rs/app-server/tests/suite/v2/turn_start.rs#L5726-L5752) |

## 重复调用、用户停止与长任务

| 上一轮审查场景 | 核验到的默认行为与触发点 | Helix 应如何解释 |
| --- | --- | --- |
| 重复调用、持续轮询、无进展 | OpenCode v1.2.0 取当前助手消息末三项，匹配同工具、同序列化输入和非 pending 状态，走默认 `ask` 的 `doom_loop` 权限。Gemini CLI v0.16.0 对连续同工具、同参数计数，达到 5 时发 `LoopDetected` 并 abort 本次生成。两者比较的是调用形态；Helix 比较部分已结算结果指纹，等待执行有豁免，成功移动观察节奏重复则只提示重新评估。[OpenCode 检测](https://github.com/anomalyco/opencode/blob/ffc000de8e446c63d41a2e352d119d9ff43530d0/packages/opencode/src/session/processor.ts#L145-L175) · [默认权限](https://github.com/anomalyco/opencode/blob/ffc000de8e446c63d41a2e352d119d9ff43530d0/packages/opencode/src/agent/agent.ts#L50-L59) · [Gemini 阈值](https://github.com/google-gemini/gemini-cli/blob/aefbe6279ceb994cd8dd7ac2a25a31b3b8c73cb6/packages/core/src/services/loopDetectionService.ts#L27-L31) · [Gemini 停止分支](https://github.com/google-gemini/gemini-cli/blob/aefbe6279ceb994cd8dd7ac2a25a31b3b8c73cb6/packages/core/src/core/client.ts#L522-L529) | **宿主停止循环有直接先例，竞品没有统一阈值或处置。** Helix 三次告警、六次无等待项撤下全部工具，再将正常文本收尾记为 `TOOL_LOOP_NO_PROGRESS`。最后一项是本地选择。应分别验证“避免重复”“能否换策略”“最终任务是否失败”。[Helix 判定](../../../core/agent/src/main/kotlin/com/hilex/core/agent/ToolLoopProgress.kt) |
| 用户停止、接管、交还与后台作业 | Codex app-server 按 thread/turn ID 中断，活动 ID 不匹配则拒绝，另发 `Interrupted` 终态。其执行器测试中，收到 `TurnAborted` 后指定后台命令的 PID 仍存在，另行清理后才退出。[按身份停止](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/app-server/tests/suite/v2/turn_interrupt.rs#L109-L157) · [后台 PID 断言](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/core/tests/suite/unified_exec.rs#L3132-L3153) | 保留用户立即停止决定。接管先停稳原 Turn，交还后重读现场；这是 Helix 针对 Android 的选择。通知已送达、原轮已停、底层物理容量已释放必须分别有证据。 |
| 崩溃、重开、原身份失效 | DeepSeek 补齐原调用及中断终态；Codex 的测试用未结束的持久记录冷启动，重复 resume、read 均保留同一旧 Turn ID 和中断状态。[DeepSeek 恢复](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence/README.md#L129-L155) · [Codex 恢复断言](https://github.com/openai/codex/blob/32119bac269b881d512b82df74af285e8c60adc2/codex-rs/app-server/tests/suite/v2/thread_resume.rs#L5169-L5239) | 保留旧执行事实，通过后继请求继续。在无法可靠绑定调用、执行者或结果时停止合理。重开聊天不能触发自动重放。 |
| Goal 暂停、耗尽预算、定时执行超时 | DeepSeek 的 Goal 轮数耗尽会拒绝 `resume`；Codex 的 Goal 模型工具说明要求有用户明确指令才能报告暂停，结束业务目标需逐项核对。OpenAI Agents SDK 另有每 run 的 `max_turns`，其中一 turn 指一次模型调用。[DeepSeek 轮数门槛](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/goal/src/index.ts#L368-L384) · [Codex Goal 模型契约](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/ext/goal/src/spec.rs#L62-L80) · [SDK 循环和计数单位](https://github.com/openai/openai-agents-python/blob/v0.6.2/src/agents/run.py#L320-L345) | 区分拒绝开下一轮、取消正在运行的轮次、判断目标完成。显式时限允许结束该 attempt；若原执行仍存活，定时任务只能记录已请求停止或结果未知。没有理由把其他产品的 SDK 默认上限嫁接到 Helix 普通聊天。[定时执行](../../../app/src/main/kotlin/com/hilex/app/scheduled/RuntimeScheduledAgentExecution.kt) |
| Plan 提交、批准、子任务完成、跨会话委派 | DeepSeek 退出计划模式需用户选择，可继续规划或批准后改变后续模式。OpenCode `task` 以独立身份执行子会话，按父调用取消信号请求取消，返回结果和 `task_id`。[DeepSeek 审阅](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/plan/plan-mode/src/index.ts#L302-L365) · [OpenCode 子任务](https://github.com/anomalyco/opencode/blob/ffc000de8e446c63d41a2e352d119d9ff43530d0/packages/opencode/src/tool/task.ts#L120-L158) | Helix `plan_submit` 成功表示计划已存为 READY；模型可收到结果并结束起草。子任务退出、终端作业结束、委派输入被接受只证明各自的对象发生变化。父轮是否达到目标仍看父轮事实。 |

## 模型不再生成时，谁决定任务结束

以下比较使用 Codex `rust-v0.80.0` 和 Gemini CLI `v0.20.0`。同一产品的两种适配器也可能有不同的完成判据。

| 情况 | 竞品实际行为 | 对 Helix 的判断 |
| --- | --- | --- |
| 正常终答、工具待执行、模型拒绝 | Codex 收到 `Completed` 后还要检查 `needs_follow_up`，无需后续步骤才结束原轮。Gemini CLI 区分服务返回的 `STOP`、`SAFETY`、`BLOCKLIST` 等原因。普通正文写着“我做不到”不能据此重分类为协议层拒绝。[Codex 主循环](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/codex.rs#L2420-L2445) · [Gemini 原因映射](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/cli/src/ui/hooks/useGeminiStream.ts#L658-L700) | 保留结构化拒绝和用户可见理由。模型要求调用工具时先处理工具，已有待接收用户输入时重验终答边界。普通轮正常结束只能证明模型结束本轮表达。 |
| 纯文本或工具参数触及输出上限 | Gemini CLI 对 `MAX_TOKENS` 显示截断提示；带正文和结束原因可以通过其文本流校验。Codex 的 Chat Completions 适配器把 `length` 映射为 `ContextWindowExceeded`，上层返回错误。两者均未证明默认无条件自动续写。[Gemini 流校验](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/geminiChat.ts#L802-L831) · [Codex `length`](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/codex-api/src/sse/chat.rs#L256-L284) | 保留截断原因及已产生的正文，不派发残缺参数。纯文本续写可单独评估，不能从这些实现推导为默认行为。 |
| 网络断流、无结束帧、重试、模型绑定改变 | Codex Responses 遇 EOF 须先见 `response.completed`，usage 可缺；同版本 Chat 路径允许正常 EOF 或 `[DONE]` 收尾。可重试错误受 Provider 重试预算约束。Gemini CLI 有受配置控制的 `InvalidStream` 恢复，可注入一次 `Please continue.`。这不是重新提交已执行的工具。[Codex Responses](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/codex-api/src/sse/responses.rs#L155-L178) · [Codex Chat](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/codex-api/src/sse/chat.rs#L100-L139) · [Codex 重试](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/codex.rs#L2552-L2581) · [Gemini 恢复](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/client.ts#L553-L579) | 区分传输重试、基于已有文本的新推理、重做工具三件事。无法用原模型绑定继续时如实停止；这些证据不支持静默换账号或 Provider。 |
| 压缩无收益、摘要失败、请求硬超窗 | Gemini 自动摘要变长时返回空的新历史，保留原历史，后续非强制压缩可跳过。Codex 本地压缩超窗会缩短本次压缩输入再试；只剩一项仍超窗时报告错误。压缩任务返回错误与外层 Turn 立即终止之间还隔着主循环。[Gemini 历史替换](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/client.ts#L732-L754) · [Gemini 判定](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/services/chatCompressionService.ts#L196-L231) · [Codex 压缩](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/compact.rs#L120-L158) | 原请求仍装得下、调用和结果配对完整时，有保留原历史继续的先例。若连合法请求都无法构造，宿主结束本次尝试合理。手动压缩命令还应单独报告压缩本身的结果。 |
| 可选终答复核失败、请求越界工具 | Gemini CLI 的 `skipNextSpeakerCheck` 在该版默认开启，即默认跳过。启用后检查的是下一位该谁说话；结果为 `model` 才触发续写，检查失败可返回 `null`。Codex 所查普通路径在没有后续工作时直接收尾。另有不同层的例子：OpenAI Agents SDK 的显式输出 guardrail 命中会抛异常。[Gemini 默认值](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/cli/src/config/settingsSchema.ts#L701-L708) · [续写分支](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/client.ts#L582-L617) · [检查失败](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/utils/nextSpeakerChecker.ts#L99-L134) · [SDK 输出 guardrail](https://github.com/openai/openai-agents-python/blob/v0.6.2/src/agents/run.py#L1769-L1803) | 可选复核失败应同时保留已交付回答和复核诊断。强制授权或输出约束仍须执行。没有查到上述产品默认逐答验证业务目标是否达成的证据。 |

同一条异常事实还可能跨越多次模型调用。DeepSeek 的持久终态规范明确保留 `max-tokens`：即使插件让模型继续，只要本轮有某步触及输出上限，消费者仍可区分截断与完全正常的收尾。由此可见，“允许再推理一次”与“抹掉上一次失败或截断事实”在实现上可以分开。[DeepSeek `TurnEndReasonMap`](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/docs/subsystems/session.md#L685-L730)

## 两个只能在负责层核验的边界

**Copilot 订阅与 usage 尾帧。** OpenAI Python SDK v1.93.0 的生成接口明确写明，`include_usage` 会在 `[DONE]` 之前增加一帧，`choices` 为空；传输中断时可能收不到它。SDK 的流读取逐事件消费，累计器单独保存 usage。初审时 Helix 的 Chat 解码器已可接受终态后的 usage，但当时的订阅读取器在包含终态的读取块后停止，CLI 结果又校验最后一项必须是终态。相同 SSE 事件若因字节分块位置不同而分别出现用量缺失或终态校验失败，属于适配器问题，不应归为模型放弃任务。这里验证的是 OpenAI 流形状和 Helix 代码；没有真实 Copilot 服务样本，不能据此断言 Copilot 总会发送尾帧。[SDK 协议说明](https://github.com/openai/openai-python/blob/v1.93.0/src/openai/types/chat/chat_completion_stream_options_param.py#L10-L20) · [SDK 流读取](https://github.com/openai/openai-python/blob/v1.93.0/src/openai/lib/streaming/chat/_completions.py#L114-L122) · [累计用量](https://github.com/openai/openai-python/blob/v1.93.0/src/openai/lib/streaming/chat/_completions.py#L485-L492) · [Helix 订阅读取](../../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/SubscriptionModelStream.kt) · [CLI 结果校验](../../../runtime/cli-client/src/main/kotlin/com/hilex/runtime/cli/client/CliModelEventStream.kt)

**Android 前台服务。** Android 15 在前台服务类型超时时给出几秒宽限期，让应用结束相应前台服务。Helix 在 `onTimeout` 中先请求停止任务，再停服务；普通任务来自任务面板的运行中快照，Goal 另行处理。平台规定了服务生命周期，具体停止哪些任务、何时证明退出则由应用负责。桌面 CLI 收到中断的行为不能证明 Android 必须取消所有会话。切后台、旋转或关闭页面也不能充当 Turn 已结束的证据。[AOSP `Service.onTimeout`](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/app/Service.java#L1197-L1225) · [Helix 前台服务](../../../app/src/main/kotlin/com/hilex/app/foreground/DataSyncForegroundService.kt)

## 初审发现的两条异常路径

- **并发槽位取消。** 初审时 `ToolScheduler` 在提取异常结果时仅捕获 `CompletionException`；OpenJDK 21 的 `reportJoin` 会直接重抛 `CancellationException`。在单槽抛出该异常且父轮仍活跃的组合下，批次可能提前退出，驱动又可能把异常分类为整轮取消。这是有明确前提的实现问题。普通调度等待和受理了用户 Stop 的情形另算；未在 Android 设备上注入该异常验证。[JDK 21 实现](https://github.com/openjdk/jdk/blob/jdk-21%2B35/src/java.base/share/classes/java/util/concurrent/CompletableFuture.java#L404-L416) · [Helix 调度器](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/ToolScheduler.kt) · [驱动分类](../../../core/agent/src/main/kotlin/com/hilex/core/agent/runtime/TurnExecutionDriver.kt)
- **审批 UI 投递失败。** 初审时 Helix 在等待授权前投递卡片，投递抛异常可以向调度器传播；网关对专用审批取消以外的异常槽保守判为待核查。此时目标执行器尚未进入。UI 或审批记录可能发生本地变化，但“卡片送达与否”和“目标工具是否造成外部效果”是两个可独立核查的事实。[审批 Broker](../../../app/src/main/kotlin/com/hilex/app/approval/StorageApprovalBroker.kt) · [工具结算网关](../../../app/src/main/kotlin/com/hilex/app/application/tools/ApplicationToolGateway.kt)

## 对 Helix 的验证建议

| 优先级与场景 | 可以区分正确行为和表面成功的检查 |
| --- | --- |
| P1：活跃 Turn 中一次点击未知，同批有已完成的独立调用 | 让后端记录一次派发后返回未知；捕获下一次真实模型请求，核对两个原调用的结果、原顺序及 UNKNOWN 身份。由测试模型选择只读观察，检查返回的新画面进入再下一次推理。动作派发计数始终为一。另测权限在派发后撤销，此时观察也必须被拒绝。若选后继核查方案，须分别记录原 Turn 和核查 Turn。 |
| P1：局部取消、审批投递异常 | 让一个槽位抛取消异常，兄弟调用正常结束；分别注入有、无原 Turn 停止请求两种情况，核对取消来源、已开始边界、逐槽结果和物理退出。审批 UI 发送异常时断言 executor 进入次数为零。若另一个槽位效果真实未知，则继续保留该调用的未知事实。 |
| P2：重复调用、模型转换策略 | 区分同一失败反复出现、后台仍在执行、界面状态正变化三组输入。在告警后让模型改用其他方法，检查是否仍可达；若确实中止，记录触发规则、用户可见收尾和目标状态三个事实。 |
| P2：订阅输出、压缩、截断 | 同一合法 SSE 序列拆成不同字节块，比较正文、usage 和终态；另测缺终态的 EOF。自动摘要失败时分别构造原请求仍可发和已硬超窗。输出截断时分别构造纯正文和不完整工具参数，后者的 executor 进入次数必须为零。 |
| 保留边界：用户停止、进程死亡、平台时限 | 分别核对原 Turn 持久状态、底层执行器退出、未决外部效果和后继请求身份。重开页面、看到最终文本或收到停止受理回执都不能代替这些断言。 |

**初审的证据范围。** 初审核对公开源码、上游测试断言和协议文档，分别追到工具结果、下一次模型请求、原 Turn 终态或后继请求。初审未在所列竞品客户端或真实订阅服务上注入故障。Helix 自身后续的设备运行见文末验收记录。协议层只证明信息能被表达，CLI、SDK 示例、模型服务与 Android 系统的结论各自在本层使用。特别是 MCP 规范建议将工具本身的错误放在 `isError` 结果里，便于模型纠正；这不规定客户端必须继续一轮，也不说明外部动作是否已经生效。[MCP 2025-06-18 工具结果](https://github.com/modelcontextprotocol/modelcontextprotocol/blob/2025-06-18/schema/2025-06-18/schema.ts#L729-L740)

## Agent Loop 全流程审查与重构计划

本节保留重构的设计依据与验收条件。两类错误的现行处置见下表，各场景已执行的检查及覆盖边界见文末验收记录。每种结果要回答：哪一步失败、外部效果是否已知、谁能修正、是否保持原 Turn、谁有权让整个任务停下来。正常终答、用户停止、授权和资源上限作为独立控制条件参与判定。后面的九个环节用于定位实现和验收。

### 两类错误的处置矩阵

同一 Turn 可以有多次模型请求。宿主自动重试会生成新的 ModelCall；工具结果回填后模型自行换方法也会产生新的 ModelCall。两者都保留原 Turn ID。下一 Turn 拥有新身份，来源是新的用户提交、显式重试，或现有 Goal 契约已授权的后继运行。

| 来源与事实 | 谁处理、采取什么行动 | 原 Turn 与任务的结果 |
| --- | --- | --- |
| 模型正常终答、明确拒绝；纯文本有合法长度终态 | 接受模型的结束事实，保留拒绝或截断原因；按现有响应边界消费已接受的用户输入。 | 普通 Turn 按真实结果收尾。完成一条答复并不能证明整个 Goal 达成。 |
| 模型请求发生可恢复网络错误，或仅产生正文后提前 EOF，尚无工具片段或托管执行风险 | 宿主按 Provider 能力、错误证据、预算和取消状态有限重试同一步。旧尝试留诊断，新尝试替换预览。 | 同 Turn；重试耗尽且无其他已验证恢复路径时，以真实原因结束本轮。新请求可独立提交。 |
| 模型工具参数可解析但遇输出上限，或工具分片、协议数据损坏 | 当前响应没有可信的完整调用时零派发。保留具体诊断；部分输出重试仅适用于已核实可重发的纯文本提前 EOF 或读取超时。 | 无合法下一步时结束本 Turn。不能把损坏的调用当作已执行结果回填。 |
| 完整工具调用在派发前被拒，例 `INVALID_ARGUMENTS`、`UNKNOWN_TOOL` | 将具体原因和已知零派发事实交给模型；模型可修正参数、重新发现工具或观察新目标。新的调用重新验证和授权。 | 同 Turn 继续。宿主不重复提交原参数。 |
| 执行器发现旧观察已失效，例如点击返回 `STALE_TOKEN` | 回填原工具调用，模型可重新观察并判断是否仍需点击。 | 同 Turn；分别统计工具提议、执行器进入和 Android 动作派发。旧目标收到零次点击。 |
| 工具结果有效但目标未满足，例查找无匹配、等待超时、输入 `DISPATCHED / UNVERIFIED` | 模型按任务目标解释结果，可换方法、检查效果或向用户说明阻塞。 | 本次观察可以成功，业务目标仍未达成；有合法下一步就留在同 Turn。 |
| 工具已开始且 `ACTION_OUTCOME_UNKNOWN`、执行超时、部分成功或结果写入失败 | 原调用保留已知效果及未知部分。指定点击工具满足原操作身份、活跃批次和授权条件时，模型可选择只读核查；无法可靠回填时持久停放，由恢复流程核查。 | 能继续观察时留在同 Turn；身份或记录损坏时只停放依赖它的工作。不得重放效果不明的动作。 |
| 审批待决、已拒或确需用户答案 | 待决时等真实回执，已拒则把拒绝及作用域交给模型；可尝试独立且已获授权的路径。需要用户决定时展示具体问题。 | 等待、继续或如实收尾分别处理。等待审批和等答案都不等同于任务失败。 |
| 模型绑定失效、预算或硬窗口已无法准入，或用户停止原 Turn | 保留具体原因；只使用已获准且满足契约的恢复路径。取消优先于退避、派发和再次准入。 | 当前 Turn 停止。条件修复后用户可显式提交新 Turn；不得用新 Turn 绕过限制。 |
| 持久 Goal 有任务级控制事件 | Goal 协调层决定后继运行、`BLOCKED`、`INPUT_REQUIRED`、取消或最终失败。普通会话没有持久 Goal 时，只结算 Turn。 | 普通绑定 Turn 的未分类失败目前落入 `WakeFailed`，将运行中的 Goal 置为 `FAILED` 并取消提醒。另有专门的循环保护、恢复核查和预算分支，详见下文生产者对照。[Goal 事件处理](../../../core/agent/src/main/kotlin/com/hilex/core/agent/GoalReducer.kt) |

实施从矩阵用例开始，每行记录输入证据、同一 Turn 内的模型请求数、每个工具执行次数、下一次模型请求收到的内容、原 Turn 终态及 Goal 事件。专门对同一表象设置相反预期：模型读超时与写工具执行超时、目标未找到与查询语法错误、用户停止 Turn 与用户取消 Goal。Goal 的验收要在实际生产者处注入失败，再核对提醒及后继运行，单测 reducer 接收手工构造事件只验证最后一层。第三轮历史通过范围单列于文末。

| 环节与当前入口 | 审查结论及处理 | 可区分正确与错误实现的验收 |
| --- | --- | --- |
| 提交、重发、排队、运行中补充输入。`TurnLifecycleStore.admit`、`AgentLoop.Entry`、`appendBeforeRequest` | 保留按请求身份去重和按边界投递。自动重试属于原 Turn 的新 ModelCall；显式重试仍走正常准入。 | 并发投递同 ID 一次、新 ID 同文两次；在退避和工具批次中途加入输入，核对消费顺序、实际请求和次数。 |
| 构造上下文、绑定模型与工作目录。`TurnContextAssembler`、`modelProviderFor`、请求 manifest | 复用原绑定、历史和已提交工具结果；重试前正常校验最新授权、预算、待投递输入。绑定改变按现有契约处理。 | 第二次模型请求核对模型、工具 schema、历史与目录；换绑或权限撤销后无旧授权执行。 |
| 模型与 Goal 预算、压缩。`ModelLoopAdmission`、`ContextCompactionRound` | 保留每次准入、结算用量、硬窗口和摘要恢复。普通生成、手动压缩、自动压缩分别决定失败后是否继续。 | 首次调用花费仍计入；第二次预算不足时不上线；自动无收益分别覆盖原请求可发与硬超窗，缺终态的部分摘要不发布。 |
| 模型请求、解码与重试。`ModelStreamState`、`ModelRecoveryPolicy`、`TurnRoundCoordinator` | 改前实现遇到普通纯文本缺终态会停轮。现行实现允许符合重放条件的纯生成请求在原 Turn 内重试。按具体协议区分提前 EOF、明确拒绝、合法截断、坏 JSON、工具分片及超时；保留正常流的唯一终态。 | 相同字节流不同分块等价；纯正文提前 EOF 后第二次成功；正常结束、明确拒绝、工具分片和输出上限分别验证调用次数。 |
| 工具发现、组批、授权与审批。`runToolRound`、`ApplicationToolGateway` | 保留 schema → 能力和策略 → 授权 → 限制 → 执行与审计；重试推理无需重新执行已回填的调用，新提议仍走完整派发链。审批与用户提问按各自持久决定恢复。 | 已执行写入后下一次纯文本响应断流，断言写入一次；审批投递失败执行零次；普通回答不能充当批准。 |
| 并发执行、结果记录与回填。`TurnRoundCoordinator`、`BatchTurnRuntime` | 保留逐槽结算、物理退出和原调用顺序。效果未知、取消和工具失败保留原调用身份。 | 同批一项未知、一项成功、一项晚退，检查每项执行次数、占用容量、数据库顺序和模型实际收到的结果。 |
| 继续推理、循环保护、终答及补充输入。`finalResponsePending`、`finishResponseOrReturn` | 保留撤下工具后的最后一次答复机会；在响应边界复查输入。另列普通生成与 `responseReview` 的权限、输出和重试条件。 | 结构化拒绝、自然终答、重复工具、待投递输入分别判定；最后一次纯文本输出断流单列，核对实际终因。 |
| 停止、Android 生命周期、进程死亡与核查。`StopTurnCommandHandler`、`TurnExecutionDriver`、`RecoveryCoordinator` | 保留原身份及 Room 权威事实。活跃重试、重启恢复与用户显式重发分开。外部动作已开始而结果丢失时，只从原记录恢复事实。 | [已验收](#2026-12-11-同轮恢复验收)：宿主覆盖退避中取消；API 36 覆盖后继登记事务已提交、尚在退避时杀进程，核对原身份及端点收件数。该设备用例不覆盖事务提交前崩溃、超时回调晚到或外部工具效果未知。 |
| 终态提交、历史、UI 与诊断。`RoomTurnRoundStore`、`ModelFailureDiagnostics` | 区分可替换的流式预览、正式回复、每次尝试的诊断及整轮终态。终态提交失败走原有核查路径。 | 观察运行时 UI、重开会话、后续模型历史；三处只使用最终有效答复，首次失败与用量仍归原 ModelCall。 |

### 跨环节验收记录

| 场景 | 实际观测与覆盖边界 |
| --- | --- |
| 退避时收到补充输入 | 宿主运行原 Turn，第一次请求没有补充内容，第二次在原消息后只增加一条输入。共两次模型请求、零工具派发，Turn 完成。本用例观察模型请求内容，Room 消费归属由下一个设备用例单独观察。[同轮恢复](../../../core/agent/src/test/kotlin/com/hilex/core/agent/InferenceReplacementTest.kt) |
| 工具批次尚在等待审批时收到输入 | 既有 API 36 设备验收中，审批期间端点只收一次请求。拒绝后安全工具执行一次，被拒工具执行零次。下一份请求先收到原序两条回执，随后才是补充输入，Room 记录指向消费它的 ModelCall。[批次与补充输入](../../../app/src/androidTest/kotlin/com/hilex/app/chat/SessionInputApprovalDeviceTest.kt) |
| 退避中配置失效或账号绑定拒绝后继请求 | 宿主给实际绑定适配器注入变化。原 Turn 以 `PROTOCOL` 或 `AUTH` 结束，底层传输只进入一次，工具派发零次。覆盖适配器收到变更后的行为；真实账号设置传播另属配置链路。[原绑定重验](../../../app/src/test/kotlin/com/hilex/app/provider/BoundModelProviderTest.kt) |
| 取消或超时已结算，执行器仍未退出 | 宿主占住唯一普通执行槽，连续十次普通请求均被拒，控制操作仍可执行；释放阻塞并等到真正退出，占用才归零。该用例观察物理容量；Room 与模型侧的原序回填另见 MCP 混合批次验收。[物理容量](../../../tools/framework/src/test/kotlin/com/hilex/tools/framework/ToolExecutionCapacityTest.kt) |
| 审批卡片投递抛错 | Broker 保留无用户决定的记录，迟到批准无效。调度器单独检验框架投递失败与用户明确拒绝的审计归因，两个分支均未进入目标执行器，也未消耗批准凭证。检查止于执行器和审计层。[审批登记](../../../app/src/test/kotlin/com/hilex/app/approval/ApprovalRegistrationRaceTest.kt) · [调度器](../../../tools/framework/src/test/kotlin/com/hilex/tools/framework/ToolSchedulerTest.kt) |

### 网络超时的处置与验收

网络超时与提前 EOF 使用不同的故障夹具：前者保持连接但不再给出所需数据，后者直接结束流。Codex Responses 给等待下一条 SSE 的操作设置 idle timeout，超时时产生流错误，再由外层检查重试资格和预算。这个先例覆盖流空闲；无法据此推导已接受的托管请求、写操作或任意 HTTP 调用都可重发。[Codex 空闲计时和错误](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/codex-api/src/sse/responses.rs#L149-L186) · [上层重试](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/codex.rs#L2552-L2581)

| 夹具注入位置 | 可证明的事实 | 处置提案与验收断言 |
| --- | --- | --- |
| 建连超时、请求写入超时、等待响应头超时 | 三种故障都可能从 `wire.open` 抛出，Helix 的 `Stage.CONNECT` 不足以证明请求未发送。服务器已经读完请求、客户端仍未收到首字节也是可能的。 | 分别注入；确认请求从未提交且适配器允许时，进入同一 Turn 的空响应重试预算。提交情况不明时遵守原 Provider 的重放约束；核对服务端实际请求数。 |
| 已收到响应头，尚无模型正文，等待首个事件超时 | 成功建立响应不代表已获得模型输出。SSE 注释、心跳、usage、推理内容、正文和工具分片需要分别识别。 | 不以零正文推断零执行。按原绑定及实际事件判资格。分别用完全静默和只有心跳的响应验证字节读取超时与事件空闲超时的区别。 |
| 半段普通正文后连接保持打开 | 没有合法终态，存在待替换预览。传输事实为超时，与 `MISSING_TERMINAL` 的正常 EOF 分开。 | 获准重发的纯生成请求沿用同一步骤的剩余额度。EOF 与读取超时交替出现时继续累计，成功后只展示完整回复。 |
| 工具分片、原生搜索或托管执行开始后超时 | 可能有待确认的远端效果；完整 JSON 也不能替代协议终态。另一种情况是前一步的本地工具早已结算，本次超时发生在读取后续纯文本回复期间。 | 前者不自动重放、不派发未完成的本地调用。后者只评估当前推理能否重试，沿用已持久化的工具结果；断言旧执行器只进入一次。 |
| 已收到合法终态，等待可选尾帧时超时 | 只有解码器能证明已完成；用量缺失不等于生成失败。 | 在协议认可终态的路径保留完成与实际用量事实；测试尾帧缺失时无二次请求。只有正文、尚缺终态的路径单测相反结果。 |
| 整次 HTTP 调用到期，或服务端返回 HTTP 408/504 | 整次调用可能在上传、读取或连续输出期间到期。408/504 是服务端明确返回的 HTTP 状态。 | 使用持续输出超过总时限、无响应头、真实 408/504 三组夹具。按代码实际能观测到的阶段、状态、服务端重试指令和 Provider 能力处置；没有证据时不细分计时器。 |
| 退避或读取时收到用户取消；多次超时耗尽 | 取消有独立的持久身份，耗尽有实际尝试计数。 | 已受理取消时不得再请求。正常耗尽保留原始超时并结束当前 Turn；普通聊天不自开新轮。绑定 Goal 的可恢复纯生成超时与提前 EOF 按最终调用的耗尽证据检验 `BLOCKED`，确认可显式恢复、无自动重复 run。 |

**当前实现与端点核对（2026-12-11）。** 直接 Wire 将 `SocketTimeoutException` 记为 `TIMEOUT`。等待响应头时 `open` 失败，适配器禁止重试；取得响应头后读取超时，纯生成请求可进入同一步骤的剩余额度，仍须满足 Provider、请求和解码器的重放条件。真实回环 Chat Completions 探针逐例读取完整请求体，每例收件一次，每例只调用一次 Provider。端点不回响应头得到 `CONNECT/TIMEOUT`、不可重试；回 200 后保持静默得到 `STREAM/TIMEOUT`、可重试。读取时限设为 500 ms 时，每 100 ms 发一条 SSE 注释，共 12 条，期间没有模型事件；停止心跳后才得到同一读取超时。端点分别返回 408、504 并指定 `Retry-After: 2`，两次均保留实际 HTTP 状态、`HTTP/TIMEOUT` 和 2,000 ms 退避建议。API 36 Developer Debug 从正常聊天提交运行这五例，均通过。等待响应头时端点收件一次，原 Turn 以 `TIMEOUT` 失败。200 后静默、心跳停止、408、504 各收件两次，Room 分别记录同一 Turn 的两个 ModelCall 和完整最终回复。心跳持续超过读取时限后才停止，408 和 504 两次收件的间隔均至少两秒。[五项设备回归](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/eval/HttpTimeoutRecoveryDeviceTest.kt) · [慢上传真实端点](../../../provider/api/src/test/kotlin/com/hilex/provider/api/wire/OkHttpUploadTimeoutTest.kt) · [半段正文、工具分片和合法终态后的真实读取超时](../../../provider/openai-chat/src/test/kotlin/com/hilex/provider/openai/chat/OpenAiChatProviderTest.kt)

直接 HTTP Wire 默认连接和写入各 10 秒、读取 120 秒，默认构造器未设置整次调用时限。Copilot 共用 HTTP 客户端配置连接/写入 20 秒、读取 90 秒、整次调用 120 秒；Codex 订阅客户端关闭了 OkHttp 读取和整次调用时限。宿主回环验证了两个边界：在已知监听状态下，真实 TCP 建连到期时客户端尚未写出 POST 请求体；Copilot 订阅持续每秒收到一条正文，使用生产默认配置到达 120 秒总时限，保留至少 109 条文本增量并返回 `TIMEOUT`，端点仅收到一份请求。后者覆盖订阅客户端收到的事件和收件数，Turn 及 Goal 的处置仍取决于上层准入与重放条件。[TCP 建连测试](../../../provider/api/src/test/kotlin/com/hilex/provider/api/wire/OkHttpWireClientTest.kt) · [订阅总时限测试](../../../runtime/cli-app/src/test/kotlin/com/hilex/runtime/cli/app/CopilotSubscriptionModelTest.kt) Codex 的 SSE 事件空闲计时和这里测到的 OkHttp 字节读取时限由不同层负责。心跳探针验证的是后者；引入事件空闲策略需要另行定义各协议的有效事件和托管请求的取消语义。[Wire 错误事实](../../../provider/api/src/main/kotlin/com/hilex/provider/api/WireFailureEvidence.kt) · [HTTP 状态映射](../../../provider/api/src/main/kotlin/com/hilex/provider/api/wire/Wire.kt) · [订阅 HTTP](../../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/SubscriptionHttpModel.kt) · [Codex 订阅](../../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/CodexSubscriptionModel.kt) · [Provider ADR](../../adr/provider/001-models-and-connection.md)

### 从主流实现到 Helix 的处置决定

状态与错误的接口同步重构。Codex 区分错误类别、重试资格与对外原因，Gemini CLI 区分无效流细因和 UI 重试事件，OpenCode 将模型重试与工具错误部件分开。Helix 的具体删除、改名、拆分及消费者更新见[现行恢复决定与已移除的组合码](tool-result-and-turn-states-2026-12-10.md#现行恢复决定与已移除的组合码)。

本次以固定版本源码或上游测试为证。不同产品的 `turn` 计数单位不同，下面比较的是实际动作：发起下一次模型请求、把工具结果交给模型、启动后继任务轮，以及改变持久任务状态。

| 决策 | 观察到的上游行为与边界 | Helix 处置规则 |
| --- | --- | --- |
| 模型生成中断，谁来修正 | Codex Responses 将缺 `response.completed` 的提前 EOF 交给可重试错误循环，次数受 Provider 配置限制。Gemini CLI 在没有工具调用且缺结束原因时抛 `InvalidStreamError`，该固定版本仅对满足 `isGemini2Model(model)` 的无效流进入内容重试，通常最多两次，预览模型探测可限为一次，重试事件要求 UI 丢弃上次半截输出。[Codex 解码](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/codex-api/src/sse/responses.rs#L155-L178) · [Codex 重试](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/codex.rs#L2552-L2581) · [Gemini 校验](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/geminiChat.ts#L802-L816) · [Gemini 尝试次数与 UI 约定](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/geminiChat.ts#L58-L82) | 对具备同层证据的纯生成提前 EOF，在同一 Turn 内由宿主按剩余额度重试。记录失败尝试及用量，替换预览。合法长度终态、坏工具分片、服务端可能已执行的操作分别处理。 |
| 工具出错后模型能否继续 | Anthropic Computer Use 官方示例把工具结果按调用返回、加入消息，再以该消息历史发送请求；OpenAI Agents SDK 的普通函数工具也支持异常转为文本后再次推理。这证明模型可以看到错误，不能证明模型一定修得好。[示例回填](https://github.com/anthropics/anthropic-quickstarts/blob/e8af19b80b483eb805b54e1559a3498a32006535/computer-use-demo/computer_use_demo/loop.py#L193-L241) · [下一次模型输入](https://github.com/anthropics/anthropic-quickstarts/blob/e8af19b80b483eb805b54e1559a3498a32006535/computer-use-demo/computer_use_demo/loop.py#L166-L174) · [SDK 默认策略](https://github.com/openai/openai-agents-python/blob/v0.6.2/src/agents/agent.py#L207-L221) | 对已结算的参数、查询和执行错误，按原 ID 有序回填，模型可以纠正或换方法。动作后观测失败时传达已知派发与未知效果，下一次写操作重新授权；宿主不重放上一动作。 |
| 拒绝、等待与停止 | OpenCode 将普通工具错误写入工具部件，权限或问题被拒绝会另外检查是否中断。Codex 的审批测试检查送给模型的原因。竞品在拒绝后是否继续有差异。[OpenCode 工具错误分支](https://github.com/anomalyco/opencode/blob/ffc000de8e446c63d41a2e352d119d9ff43530d0/packages/opencode/src/session/processor.ts#L198-L227) · [Codex 测试](https://github.com/openai/codex/blob/e238de1bcd1053af0d24da373a37391f5dd4df63/codex-rs/app-server/tests/suite/v2/turn_start.rs#L3473-L3487) | 保留 Helix 单项拒绝并回填的契约，正常收齐同批其他结果；不得借替代工具绕过同一拒绝。等必要答案时保留问题，用户停止 Turn 时终止当前执行。 |
| 哪些情况可以开始新 Turn | DeepSeek Harness 的 Goal driver 在提交自动轮之前检查任务仍为 active、已激活，且预留消息、版本仍匹配。`max-tokens` 会解除自动续跑；agent 销毁导致的中止也解除激活而保留原持久阶段。恢复入口还检查剩余轮数。[驱动的终因处理](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/goal-round-driver/src/index.ts#L345-L365) · [准入检查](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/goal-round-driver/src/index.ts#L371-L398) · [恢复轮数门槛](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/goal/src/index.ts#L368-L384) | 普通聊天由新提交或显式重试建立新身份。已有 Goal 的后继轮走现有激活、授权、轮数和 Room 检查。模型调用失败本身不产生新的调度权限。 |
| 何时改变整个任务 | Codex 的 Goal 工具约束把用户要求暂停、目标完成、阻碍持续存在分开，并对模型报告 blocked 规定重复门槛。这是模型工具契约。DeepSeek 的 driver 则直接依据执行事实解除激活。两者都没有给出“任意模型网络错误的重试用尽就自动永久失败”的通用规则。[Codex Goal 工具](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/ext/goal/src/spec.rs#L62-L80) · [DeepSeek 驱动](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/goal-round-driver/src/index.ts#L345-L365) | 将 Turn 失败事实与是否仍可调度分别结算。平台已证实的未决副作用、自动轮数耗尽按本地既有门控立即阻塞；不引入统一三轮阈值。 |

**Goal 结算入口。** `GoalRunSettlement` 按绑定 run、Goal、未决工具和租约事实处理终态。普通推理恢复耗尽由原 ModelCall 的持久事实判定；未分类失败仍可产生 `WakeFailed`。无进展保护耗尽与恢复核查结束也各有生产者，分别按自己的原因结算。`AutomaticRecoverySettlement` 在没有其他开放 run 等前提下可发出 `RecoveryEnded`。具体耗尽条件见下文“Goal 的失败原因归属”。[普通结算与三处生产者](../../../app/src/main/kotlin/com/hilex/app/agent/GoalRunSettlement.kt) · [恢复关闭条件](../../../app/src/main/kotlin/com/hilex/app/infrastructure/agent/AutomaticRecoverySettlement.kt) · [Goal 契约](../../adr/goal/001-lifecycle-and-completion.md)

### 四项实施边界与反例

**同一次推理的恢复预算。** Codex 在固定 prompt 外初始化一次 `retries`，每次可恢复错误共用该计数。该版本默认流式请求可额外重试五次，普通 HTTP 请求另有配置。[Codex 流重试默认值](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/model_provider_info.rs#L22-L28) · [Provider 配置取值](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/model_provider_info.rs#L200-L205)。Gemini CLI 在内容尝试循环外将用户输入加入历史一次，循环中复用 `requestContents`，仅在指定模型及错误条件下进入下一次内容尝试。Helix 沿用固定请求单一计数。空响应和部分正文共用已有的五次额外尝试。每次重试同时受总上限五次、原授权、Provider 重放资格和当前预算约束。更换错误类型、创建新 ModelCall 或进入退避均不重置；原推理成功并进入下一独立推理步骤后才重新计数。崩溃后按现有原身份恢复规则结算，不能凭进程内计数归零重新发送。[Codex 单一循环](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/codex.rs#L2525-L2581) · [Gemini 历史与模型门槛](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/geminiChat.ts#L292-L362) · [Helix 恢复策略](../../../core/agent/src/main/kotlin/com/hilex/core/agent/ModelRecoveryPolicy.kt)

以允许重发且预算充足的本地端点验收：一直空流最多收到六份请求（含首次）；空流 → 半段正文 → 空流仍可发出第四份；连续两次半段超时后仍可接收第三份完整回复；前五次均为空、第六次才有半段正文时总数仍为六。退避中受理用户停止或再次准入发现预算不足时，端点收到的新增请求为零。已登记的后继按原 ModelCall ID 结算。验收用受控端点的收件计数核实是否发送。失败预览不能进入下一次模型历史，前一步已经结算的写工具执行次数始终为一。

**MCP 未知写入的核查资格。** MCP 明确把 `readOnlyHint`、`idempotentHint` 列为服务端提示；Helix 的动态工具当前声明 `NON_IDEMPOTENT`。本轮核对的 Codex 和 Gemini CLI 代码只证明异常能成为模型输入，未找到将任意动态查询绑定到失联写操作并据此自动关闭核查的同层先例。首版保留动态 MCP 未知写入的原身份停放，不新增按工具名称或服务端注解放行的通用路径。将来若已有受宿主约束且已授权的观察能力，还须证明它能查询同一服务、同一对象和可区分本次写入的标识；普通 RPC 请求 ID 本身不提供业务侧查询能力。[MCP 注解约束](https://github.com/modelcontextprotocol/modelcontextprotocol/blob/2025-06-18/schema/2025-06-18/schema.ts#L761-L802) · [动态工具声明](../../../extensions/mcp/src/main/kotlin/com/hilex/extensions/mcp/McpDynamicToolBridge.kt) · [本地同轮核查入口](../../../app/src/main/kotlin/com/hilex/app/application/tools/ApplicationToolGateway.kt)

验收分两层：首版用写成后丢回执的服务断言仅一次写、原调用待核查、同批结果保留、没有自动重放。观察能力若另有依据再开放，届时分别测试唯一关联成功、只查到同名旧记录、无查询能力及授权撤销；后面三项保留未知。查询暂时查无记录时也须遵守服务可见性契约，不能据此重写。

**Goal 的失败原因归属。** DeepSeek 在 `max-tokens` 或 driver 销毁时解除自动续跑，新轮还校验激活状态、修订及轮数；它支持区分“停止自动调度”和“目标终结”。Helix 已在普通结算路径实现本地决定。绑定 Turn 最后一次 ModelCall 在同一事务内结算，持久记录同时证明本次请求属于纯生成、错误符合恢复条件且确实用尽重试次数时，Goal 进入 `BLOCKED`。Turn 保留原始错误，run 记录 `FAILED(TIMEOUT)` 或 `FAILED(PROTOCOL)`。只有 reducer 实际产生预算耗尽效果时，run 才使用该效果记录的预算原因。无耗尽证据不得靠裸 `PROTOCOL` 或 `TIMEOUT` 触发此分支。[DeepSeek 停止与后继准入](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/goal-round-driver/src/index.ts#L348-L385) · [结算生产者](../../../app/src/main/kotlin/com/hilex/app/agent/GoalRunSettlement.kt) · [预算效果](../../../core/agent/src/main/kotlin/com/hilex/core/agent/GoalReducer.kt)

用剩余预算充足的真实 Room 结算路径核对原始失败、run outcome、Goal 阻塞、无自动提醒续跑；重复投递后仍只结算一次，用户显式恢复后才产生一个新 run。以真实预算耗尽、未决副作用、用户停止和恢复核查结束作对照，保留各自原因与原有优先级。

**旧目标的执行边界。** Playwright MCP 先读取当前页面快照，引用不存在就返回要求重新取快照的错误，在此分支不会生成动作 locator。Helix 的 `AutomationNodeActionExecutor` 也在执行器内部校验令牌。用失效令牌直接驱动一次目标点击，分别断言模型提议一次、执行器进入一次、旧目标 Android 点击零次；捕获下一份实际模型请求，确认包含原调用 ID 和重新观察的原因。随后分别覆盖新快照仍需点击和任务已完成两种结果，只在前者对新目标派发一次。[Playwright MCP v1.56.1](https://github.com/microsoft/playwright/blob/54c711571a37de525377e6f3d3608c3e029b1829/packages/playwright/src/mcp/browser/tab.ts#L275-L285) · [Helix 节点动作](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationNodeActionExecutor.kt)

### 实施顺序与完成条件

1. **先建立能失败的端到端用例。** 用本地协议夹具发送“半段正文 → 无合法终态的 EOF → 第二次完整回复”。固定同一 Turn，捕获实际网络请求、两个 ModelCall、聊天预览、重开后的消息与下一次模型历史。另测预算耗尽、第二次再断和退避中取消。对 Chat、Responses 和订阅适配器分别验证 EOF 到底被译成哪个事件，再决定可启用的路径。仅能证明纯模型生成的请求才进入这项恢复；托管工具、原生搜索及执行事实不明的路径维持自己的限制。
2. **在一次变更中打通恢复决策与持久化。** 从 `runToolLoop` 提取本次模型尝试的处置，由同一决定驱动继续、退避或结束及其诊断。复用 `ModelFailureDiagnostic.Reason.MISSING_TERMINAL`。采用同一次推理共享的预算，分别记录已安排尝试与实际请求。协调修改 Provider 能力声明、`retryEmptyModelStream` 的空流前置条件、Room 事务和 UI 预览替换；先结算旧尝试，再以新 ModelCall ID 正常准入。对无诊断的裸 EOF 只有在适配器能证实原因时才归类。禁止把所有 `PROTOCOL` 或全部订阅请求标为可重试。[Codex 断流与预算](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/codex.rs#L2552-L2581) · [Gemini 默认次数及预览替换](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/geminiChat.ts#L58-L82)
3. **收敛状态的消费者。** 从同一次处置派生审计原因、UI 下一步和模型可见结果，保留各层拥有的事实。先处理 `PARTIAL_OR_TERMINAL_STREAM` 等重试诊断，再回归审批、单项未知、循环收尾、Goal 与普通 Turn 的不同边界。已有正确分支以回归用例锁定；只改有证据的错误映射。逐族取舍见[状态码审查](tool-result-and-turn-states-2026-12-10.md#重构中的状态码取舍)。
4. **按用户旅程验收后更新既有 ADR。** 主机层覆盖上述分支、计数和取消竞态；Room 与 Android UI 验证预览替换、终态提交失败、重启和新提交。以同一候选通过完整 Debug 门禁，构建 Developer Debug 和测试 APK，在项目模拟器跑涉及的真实入口，核对同一 APK 后更新日用模拟器。分别记录协议覆盖、实际请求、持久化及用户可见结果。既有 36 项仅作回归基线；新恢复能力以第 1 步用例实际通过为准。

源码入口：[主循环](../../../core/agent/src/main/kotlin/com/hilex/core/agent/AgentLoop.kt) · [尝试协调](../../../core/agent/src/main/kotlin/com/hilex/core/agent/turn/TurnRoundCoordinator.kt) · [Room 尝试交接](../../../app/src/main/kotlin/com/hilex/app/infrastructure/agent/RoomTurnRoundStore.kt) · [终态与异常归属](../../../core/agent/src/main/kotlin/com/hilex/core/agent/runtime/TurnExecutionDriver.kt) · [重启恢复](../../../core/agent/src/main/kotlin/com/hilex/core/agent/RecoveryCoordinator.kt)。工具、审批、打断和压缩的同层上游依据见本文前述逐项对照。

## MCP 工具调用失败和超时

假设远端已经写入一条记录，返回结果时连接中断。客户端可以确定自己等不到回执，服务端却可能已经完成写入。此时重发原 `tools/call` 可能产生第二条记录。重连、取消等待和用新调用查询记录，是三个不同的动作。

| 来源 | 固定版本中的行为 | 能证明的边界 |
| --- | --- | --- |
| MCP 2025-06-18 | 工具自身错误应放在 `CallToolResult.isError`，让模型读取并纠正；找不到工具等协议异常可返回 JSON-RPC error。请求超时后发送方应发取消通知并停止等待；接收方可能已经处理完毕。 | 取消是尽力而为，没有远端回滚凭证。规范不决定客户端是否开启下一轮推理。[工具结果](https://github.com/modelcontextprotocol/modelcontextprotocol/blob/2025-06-18/schema/2025-06-18/schema.ts#L728-L740) · [请求时限](https://modelcontextprotocol.io/specification/2025-06-18/basic/lifecycle#timeouts) · [取消](https://modelcontextprotocol.io/specification/2025-06-18/basic/utilities/cancellation) |
| Codex `f0679a6` | 初始化默认 10 秒，单次工具默认 60 秒，可分别配置。调用层对一次 `service.call_tool` 应用时限；异常格式化为 `tool call error`，和成功结果一样，按原 `call_id` 构造 `McpToolCallOutput`。 | 该调用路径没有工具重试循环。可以证明错误成为模型输入项；没有实测线上取消通知或模型随后采取的动作。[配置](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/mcp_connection_manager.rs#L76-L80) · [调用期限](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/rmcp-client/src/rmcp_client.rs#L353-L365) · [原调用回填](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/mcp_tool_call.rs#L50-L76) |
| Gemini CLI `b05fb54` | 默认 10 分钟，可按服务配置。适配器调用 SDK 一次，透传合法结果；SDK 抛异常时包装为 `functionResponse.response.error`，其中 `isError=true`。外层识别此包装后生成 `MCP_TOOL_ERROR` 和 `llmContent`。 | 包装内的 `error.isError` 与合法服务端结果顶层的 `isError` 路径不同。外层 AbortSignal 可以提前拒绝本地等待，该处没有把该 signal 传给 `callTool`。不能据此声称服务端已停或普通超时等同用户停止。[适配器与期限](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/tools/mcp-client.ts#L778-L818) · [取消与模型回执](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/tools/mcp-tool.ts#L130-L205) |

**Helix 当前路径。** 动态工具声明 60 秒期限。`McpToolRuntime.connect` 只对业务发送前的瞬态建连失败退避，每次重新核对端点授权与凭据。成功建连后仅调用一次 `session.callTool`。`sent=true` 在进入 SDK 前设置，表示请求可能已发出。`SdkMcpClientSession` 按请求观察响应，`McpToolExecutor` 保留业务错误的内容。发送后失联或到期则带原调用 ID 和未知效果进入核查。`ApplicationToolGateway.canInspectClicks` 当前只为指定点击工具开放当前 Turn 核查；含 MCP 未知项的批次不能通过此条件，`AgentLoop` 会在原 Turn 的下次模型请求前停放。停放不等于一直等待人工核查：[自动核查契约](../../adr/agent/001-turn-coordination.md#hxa-232自动核查与明确结束2026-09-30)规定，没有可读的具体核查目标时由宿主结束恢复，不新建核查 Turn，也不改写原工具的未知效果。已结算的普通错误可走正常批次回填。见[状态逐项分析](tool-result-and-turn-states-2026-12-10.md#mcp-回执的证据与处置)。

**模型拿到的结果。** 普通业务错误、参数拒绝及未提交的连接失败按原调用回填，模型可在同 Turn 修参或换方法。动态 MCP 写入的远端效果未知时，Helix 保留原身份停放。用户停止原 Turn 后不再启动推理。单次 MCP 超时本身不足以结算整个 Goal。上表的竞品源码提供了将调用错误送回模型的先例；是否允许同轮核查还取决于 Helix 能否核实原操作和读取权限。[核查条件](#四项实施边界与反例)

用可计数的本地 MCP 写服务与模型端点分别注入握手失败、`isError=true`、`-32602`、远端写成后丢回执、取消与迟到回执、收到响应后本地落库失败。逐案检查握手数、写请求数、远端记录数、原调用 ID、原序批次和下一份实际模型请求；有安全查询时检查模型看到查询结果并给用户最终答复。停放或用户停止时检查没有多余推理，重启后没有重放原写入。本次 Developer Debug API 36 已覆盖 `tools/call` 的 `-32602`：回环服务收到一次调用，下一份模型请求以原调用 ID 回填检查工具参数的提示，同时排除了分页建议及服务端私有错误正文。同批用例验证了两种 Goal 结算路径，以及旧令牌点击的执行次数、旧目标零点击和下一份请求中的重新观察提示。其余 MCP 故障组合按各自用例验收。[MCP 设备用例](../../../app/src/androidTest/kotlin/com/hilex/app/ui/ToolResultWireDeviceTest.kt) · [Goal 结算用例](../../../app/src/androidTest/kotlin/com/hilex/app/application/agent/GoalRunCoordinatorDeviceTest.kt) · [旧目标回归](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/eval/StaleTokenTurnDeviceTest.kt)

**MCP 混合批次验收（API 36，Developer Debug）。** 同一条 assistant 回复提出三个调用：成功、合法的 `isError=true` 业务错误、远端写入后断连。MCP 服务端各执行一次，写入一次。按原调用 ID 与本地执行 ID 逐项核对，持久结果依次为 `COMPLETED`、`FAILED`、`NEEDS_REVIEW`；宿主结束恢复后原 Turn 为 `INTERRUPTED`，只有第三项效果待核查。模型端点在原 Turn 收到一次请求，重开会话后仍为一次。用户显式追问才产生第二次请求：后继 Turn 的 `RecoverySummary` 按原序携带三条事实，没有夹带旧协议工具调用或工具消息，且答复已持久化。本例验证会话重开，不是进程死亡或真实外部 MCP 服务验收。[混合批次设备用例](../../../app/src/androidTest/kotlin/com/hilex/app/ui/ToolResultWireDeviceTest.kt)

## 三类停轮路径的实现复核

**第三轮验收时的行为差距。** 普通正文已输出、没有工具调用、连接在合法结束信号前关闭时，Codex Responses 将提前 EOF 交给原 Turn 的有限重试循环。Gemini CLI 对满足 `isGemini2Model` 的无效流通常允许额外尝试一次，预览探测有例外，并通知 UI 丢弃上一次的部分输出。表中 `Please continue.` 是再外一层的可选恢复。当时 Helix 的 `ModelRecoveryPolicy` 只对满足条件的空响应安排自动重试，已有正文时原 Turn 以 `FAILED / PROTOCOL` 结束。第三轮的 36 项设备用例未验证这个场景的自动恢复。对应的验收场景应由第一次请求返回部分正文后正常 EOF、第二次返回完整正文，核对同一 Turn 内收到第二次请求、最终只展示和持久化一份完整答复，并覆盖重试耗尽与等待时取消。[Codex 重试循环](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/codex.rs#L2552-L2581) · [Gemini 重试和 UI 事件](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/geminiChat.ts#L58-L82) · [Gemini 缺结束原因的判定](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/geminiChat.ts#L802-L816) · [Helix 重试策略](../../../core/agent/src/main/kotlin/com/hilex/core/agent/ModelRecoveryPolicy.kt)

- **前台服务。** AOSP 规定超时后停止相应服务。AndroidX WorkManager 遍历实际占用前台服务的工作身份，并按服务类型发出超时停止请求。Helix 旧的系统停止入口以面板 `running` 选择对象，包含仅余审批等待、CREATED 与 CANCELLING 的普通轮。启动拒绝、超时、意外销毁现在按原 Turn ID 发出请求，并在取消事务内复核服务资格。同批有待审批工具和仍在执行的工具时保留服务；执行中的兄弟调用结算后单独保存结果，此时仅余审批即可释放服务，最终模型回填仍按原批次顺序。用户通知栏停止沿用显式停止范围，连续 Goal 的系统中断和交接撤销仍由 Goal 生命周期管理。[AndroidX 超时实现](https://github.com/androidx/androidx/blob/d97eb6cf50237769a0ccc71ee83b3c329d396654/work/work-runtime/src/main/java/androidx/work/impl/foreground/SystemForegroundDispatcher.java) · [Android 服务时限](https://developer.android.com/develop/background-work/services/fgs/timeout)
- **模型流。** 按上文协议证据，Copilot Chat 读取可选 usage 尾帧后交付唯一终态；缺少模型结束原因、畸形工具分片、工具参数随输出上限截断均不准派发。普通文本触及上限时保留部分正文和截断原因。同一合法流的两种分块方式使用本地 HTTP 夹具验证；没有使用真实订阅账号。
- **上下文压缩。** Gemini CLI 在摘要膨胀时保留原历史，Codex 对超窗压缩输入尝试缩短，无法再缩短时报告失败。Helix 对完整但无收益的自动摘要结算用量，核对原请求的历史、已提交摘要、调用与结果配对、剩余预算和硬容量，满足条件才继续。摘要流缺少合法终态会留下协议失败；手动压缩无收益则在有限尝试后向用户报告失败。检查校准后的输入容量时向上取整，以免边界处误放行。[Gemini CLI](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/services/chatCompressionService.ts#L196-L231) · [Codex](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/compact.rs#L120-L158) · [Helix 压缩契约](../../adr/agent/002-context-compaction.md)

**Helix 第三轮验收（2026-12-10）。** `scripts/check-all.sh --debug` 通过。API 36 项目模拟器上，Developer Debug 的七个设备测试类共执行 36 项，全部通过，零跳过。覆盖实际请求中工具参数已齐但响应被截断时的持久诊断与零派发，自动与手动压缩失败、容量及 checkpoint 恢复，以及混合审批批次的服务持有、释放、超时停止和过期回调。超时用例对已运行的服务调用 Android 回调；模型使用本地夹具。日用 API 36 模拟器已覆盖安装同一验收 APK，并核对设备端摘要。

Codex 的冷启动测试检查首次恢复、再次恢复和读取历史这三次操作。每次都返回原 Turn ID 和 `Interrupted`，线程可接受新输入。DeepSeek 的持久化实现按记录边界修补未完成的工具调用，并为中断轮追加终态。这些先例支持保留旧轮身份。Helix 对已登记后继 ModelCall 的处理由本地契约决定：启动恢复将运行中的调用结算为 `INTERRUPTED`，保留此前失败调用的事实。Room 中的登记本身无法判定请求是否进入传输。[Codex 冷启动断言](https://github.com/openai/codex/blob/32119bac269b881d512b82df74af285e8c60adc2/codex-rs/app-server/tests/suite/v2/thread_resume.rs#L5169-L5239) · [DeepSeek 恢复边界](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence/README.md#L129-L155) · [Helix 启动恢复契约](../../adr/agent/001-turn-coordination.md#12-process-death-recovery)

## 2026-12-11 同轮恢复验收

**已登记后继的冷启动恢复。** API 36 Developer Debug 两阶段设备测试通过。首次请求调用 `tools_search`，第二次请求带回该工具回执，宿主端点返回 HTTP 503。后继 ModelCall 登记后、仍在退避时杀死应用进程。冷启动及两次重开聊天后，端点收件数仍为二；原 Turn 和后继均为 `INTERRUPTED`，原失败调用的完整 `failureFacts`、已结算工具及回执身份不变。用户以相同文本重新提交后，新 Turn 只发送一次，收到并保存 `fixture answer`。此用例验证普通推理重试，不涵盖 MCP 写入后的效果核查。[两阶段设备测试](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/eval/SuccessorRegistrationDeathDeviceTest.kt) · [跨进程宿主端点](../../../scripts/fixtures/conversation/input-server.py)

宿主回归核对了普通推理重试的登记边界。登记被拒时，原调用保留 `PARTIAL_REPLACEMENT_PLANNED` 和残文，请求计数为一。登记成功后在退避中取消或在重准入时失败，原调用有一条 `model.retry_scheduled`，请求计数仍为一。成功重试时可用 `nextModelCallId` 对到实际启动的后继。[登记与取消回归](../../../core/agent/src/test/kotlin/com/hilex/core/agent/InferenceReplacementTest.kt) · [尝试身份回归](../../../core/agent/src/test/kotlin/com/hilex/core/agent/AgentLoopHeadlessTest.kt)

同一纯生成步骤的空流、部分正文提前 EOF 和读取超时共用五次额外尝试。宿主测试覆盖混合顺序、第六次成功及耗尽、退避中取消和预算拒绝。Provider 测试覆盖已暂存的工具名片段、托管执行和合法终态后的可选 usage。订阅 IPC 缺少流阶段诊断时，裸协议错误不足以取得重放资格。

Developer Debug 在专属 API 36 模拟器上用同一对应用和测试 APK 冷启动联跑两次，每轮六项全部通过。断流两例核对原 Turn 的三次请求、单次文件复制、目标文件摘要、模型收到的工具回执，以及重开会话后的答复和后续历史。旧令牌两例分别核对重新观察后点击新目标一次、目标已完成时零点击。Goal 两例核对真实重试耗尽后阻塞与普通协议失败保留原结果。[断流用例](../../../app/src/androidTest/kotlin/com/hilex/app/chat/AttachmentE2eDeviceTest.kt) · [旧令牌用例](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/eval/StaleTokenTurnDeviceTest.kt) · [Goal 用例](../../../app/src/androidTest/kotlin/com/hilex/app/application/agent/GoalRunCoordinatorDeviceTest.kt)

Developer Debug 在 API 36 上通过重试成功、预算耗尽、鉴权拒绝和崩溃诊断四项设备用例。前两项各观察到 18 次受控 `WireClient.open`，其中最后一步各尝试六次；12 个已结算工具调用包含一次发现和 11 次夹具执行。设备测试实际导出会话，并逐次核对前五次失败的 `RETRY_PLANNED`、尝试序号和档案所指的后继 ModelCall ID。鉴权拒绝只进入传输一次，未登记重试。[设备与导出用例](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/eval/ModelRequestRecoveryDeviceTest.kt)

禁止重发的 Provider 返回未完成正文时，Room 按流完成标记将残文保存为仅供展示的消息。Developer Debug 的 API 36 历史投影回归验证了原 Turn 的两次请求：首次提议 `time_now`，第二次收到正文后以 `PROTOCOL` 失败，未再次发送。重开会话仍可见残文；新问题的请求包含原问题和绑定原调用 ID 的成功回执，手动摘要请求也包含原问题，两份请求均排除残文。[历史投影设备用例](../../../app/src/androidTest/kotlin/com/hilex/app/chat/AttachmentE2eDeviceTest.kt)
