# ADR-AGENT-001: Turn 执行引擎、输入交付与恢复

Status: accepted
Date: 2026-10-11; revised 2026-10-21
HXA: HXA-011, HXA-039, HXA-214, HXA-215, HXA-216, HXA-220, HXA-223, HXA-234, HXA-257, HXA-258, HXA-274, HXA-277, HXA-286, HXA-287, HXA-288, HXA-295, HXA-296, HXA-297
Deciders: Project owner

## Decision history — 2026-11-04：移除会话时间线接管入口

Owner 要求删除生成过程中仍出现的“我来接管”。移除会话时间线的主动接管按钮，不再沿用上一条 Mobile Use 工具推断当前是否应显示；文字生成、等待与工具阶段均不附带这个常驻入口。已请求的人工交接继续提供交还、完成与取消操作，普通停止和插件任务接管契约不变。设备回归覆盖持久工具历史后的生成状态及重建，不把按钮消失等同虚拟屏功能通过；后台屏独立按实际合成操作验收。

## Decision history — 2026-11-03：后续输入与历史失败隔离

Owner 报告旧失败会话的重试和新问题持续呈失败，要求历史失败不阻挡后续问答。已接受的新输入或显式重试清除该次准入前的旧全局横幅，使用显示修订区分后来产生的同文案错误；切换会话不继承旧横幅。历史 Turn 错误和执行结果保留，当前最新 Turn 不失败时不把更早的 FAILED 重新当成全局重试目标。真实新请求的网络/服务端失败仍如实显示，不把清除旧横幅当成调用成功。

显式重试的首请求和工具回填沿用相同历史选择，原问题位于新调用批次之前，后续仍以新工具结果结尾；不能在第二次请求中悄悄重新引入首请求已排除的失败协议。逐行构建 canonical 上下文时，旧 loop warning/exhausted 控制指令按当前 Turn 身份过滤，不因孤立解析一行就把历史终止指令升级成当前命令。既有 UNKNOWN、授权、已完成工具和副作用不因此解除或自动重放。

“我来接管”只在当前仍进行 Mobile Use 的会话流程出现；普通文本生成/文件工具不显示。已经请求的人工交还沿原身份与结算边界处理，终态决定留在审计，不作为每条回答的常驻说明。普通停止入口保留。

本轮真实只读记录证实多次失败发生在模型 HTTP 400 阶段，旧工具调用/结果成对且已完成；旧响应具体错误文字当时未保存，不能从状态码反推唯一服务端原因。实现及主机测试不代替该会话真实服务复验，原始证据保存在 ignored 收据中。

## Context

Helix 的 Turn、ModelCall、ToolCall、用户输入、GoalRun 和外部副作用具有不同的持久化与执行生命周期。历史实现分阶段引入了批量 ToolCall、Queue/Steer、编辑重发、进程恢复和人工副作用核查，但这些决定曾分散在多个 Agent ADR 中，容易让不同入口分别解释“谁拥有 Turn”“什么时候可以继续”“UNKNOWN 是否可重试”。

Android 进程死亡还要求区分两类事实：数据库可以原子提交的内部状态，以及数据库事务无法回滚的外部副作用。ToolDispatcher 在真正调用 executor 前先持久化 ToolCall=RUNNING，因此进程死亡时 PENDING 可确定为未跨 execution-start，而 RUNNING 才可能已经产生外部效果。

本文件是 Agent 执行功能的当前唯一长期决策。历史 Agent 008（输入交付）、009（编辑重发）和 012（TurnEngine/副作用核查）的有效内容已经收敛到这里；旧编号只在 Git 历史和完成记录中作为当时的工作定位，不再维护独立当前文件。

## Decision

### 2026-09-29 自主恢复决定

所有者授权 HXA-232：Harness 处理确定性恢复、LLM 处理策略调整；除必要授权审批外，不要求用户承担技术恢复。恢复仍受用户主动停止、只规划、权限撤销、单次请求容量及适用的 Goal 自动续跑轮数上限约束；模型不可用或无法证明安全继续时，系统可以如实结束，不伪造模型决定。[HXA-232](../../completion-records/HXA-232.md) 已按单设备范围归档。API 36 上，Luna 在归档回执已入库和未入库时均自动发起只读核查，无法证明的原调用结果保留 UNKNOWN。人工 review 仍可显式使用。

直接 HTTP 推理的恢复遵循[模型连接 ADR](../provider/001-models-and-connection.md)。同一纯生成步骤共用五次额外请求。交接在同一 Turn 内结算原 ModelCall，登记独立后继调用，再替换预览。迟到的旧正文不能覆盖新调用，已结算工具保留原身份和回执。

业务 ToolCall 的 executor 单次执行，删除无生产调用的通用重试预算及审批退款重跑入口；`sideEffectFree` 继续表示执行事实，不是新权限或自动重跑指令。暂时故障的服务保障由掌握发送阶段的适配器承担：MCP 只在 tools/call 前有界重建连接、重验网络范围并固定账号凭据；真正业务 POST 一旦提交，回包丢失不重放。已返回结果不因连接清理失败而伪装未知动作，清理状态另报。模型收到失败的副作用/核查标志及原本地调用引用，再决定新动作；任何新动作仍经权限与授权。状态轮询、原结果收取、终端 attach 和 Mobile Use 观察不等同业务重试，不删除其能力。

### 1. TurnEngine 是唯一 durable lifecycle owner

应用层由 TurnEngine 这一条生命周期实现持有每个 Turn 的持久化权威。它可由多个协作者组成，但只有这一条生产路径能够决定：

- fresh Turn admission、requestId 幂等与 session blocker；
- Turn/ModelCall 的持久推进；
- cancel intent、terminal settlement 与 parked settlement；
- NEEDS_REVIEW 的人工核查、旧 Turn 关闭与 successor-Turn continuation 准入；
- startup recovery、INTERRUPTED 终局与 RecoverySummary 事实投影；
- durable runtime snapshot 与当前 Turn 的预算/用量记账。

TurnEngine 同时拥有 durable lifecycle 与 process-local AgentLoop driver；ChatService 只保留 UI、draft/composer、Goal/queue application projection seam，不再持有 worker/startGate/terminal/review settlement。Room 是 durable truth；Job、observation Flow、cancel signal、startGate 都是 Engine 管理的可丢进程内执行句柄。

生产 fresh Turn 必须从 TurnAdmission 进入。GoalRunCoordinator 与 RoomTurnRoundStore.start 可以作为准入事务的内部协作者，其他生产入口不得直接调用它们创建 Turn。Core TurnRoundCoordinator 只拥有运行投影，构造它不产生持久准入或授权。

### 1.1 Core 与宿主边界（2026-10-01）

唯一模型/工具循环位于 `core:agent/AgentLoop`。`AgentLoopHost` 只装配 Provider、持久日志、输入交付、计时和显示端口；不运行另一条决策循环。Core 不依赖 App 资源、Room Entity 或 UI。工具执行网关接收中立的调用与归属，消息编码独立；原 Dispatcher、审批、UNKNOWN 与调用顺序不变。

“唯一”约束实现和权威路径，不是全局单运行实例。HXA-287 要求各运行的状态、上下文、取消、模型配置和结果按显式 session/turn 身份隔离；不能以全局 activeTurn 或 UI 当前会话代替归属。原同会话准入、唯一活跃 ModelCall 和具体不可重入资源限制继续适用。未来子 Agent 复用同一实现，其父子拓扑、执行身份和取消/结果传播由协调层按独立任务设计，不借父 ToolCall 身份绕过准入；本轮用两个普通会话验证隔离，不接线子 Agent。

终态通过 `AgentTurnStore` 的领域命令进入原 Room 事务。写入 assistant、Turn、ModelCall 与 GoalRun 前校验 session/Turn/ModelCall 归属、预期 phase/step 和唯一活跃 ModelCall；返回 Applied、AlreadyApplied、Conflict 或 Unavailable。重复提交返回原持久结果，冲突不追加正文；数据库错误传播，不能被包装为成功。用户持久取消优先于迟到成功。

首个 ModelCall 与 step=1、后续 ModelCall 与递增 step 同事务发布，不能等下一次流开始才更新步骤。Steer 与最终回答仍在原父事务线性化。Core 仅持有进程内投影，持久状态、外部副作用和物理执行所有权不迁入另一份内存事实。

### 1.2 应用入口、表现与执行资源边界（2026-10-11）

`AgentRuntime` 的 submit/cancel/observe 是稳定职责边界，当前 `AppAgentRuntime` 直接调用 `application/agent` 的提交与停止命令，并读取同一 Engine runtime view。它不持有执行状态，也不意味着完整 Harness 已成为独立 Server。Core Loop 的可替换端口、完整 Turn 宿主、实际 Tool Runtime 是不同范围；`core:storage` 是 Android/Room 基础设施，不能因目录名将其视为纯 JVM 领域层。

应用服务提供业务命令、只读状态和结构化恢复目标，页面解释导航。HXA-274 直接替换所涉 `recoveryModelsNavigation` / `recoveryPermissionsNavigation` 服务回调：恢复原因、目标类型和必要归属以数据表达，用户点击后由当前 UI 导航；无订阅、旋转、重复订阅、切换会话不自动触发跳转或执行。保留 HXA-271 已交付的原因说明和显式设置行为，不以结构调整重做系统授权。就绪与恢复目标的内容归 [ADR-CONNECTORS-003](../connectors/003-ownership-and-installation.md)，本节约束其应用/表现依赖。

[HXA-287](../../completion-records/HXA-287.md) 的应用命令收窄与完整 Turn 领域宿主中立化 A/B/C 已于 2026-10-24 交付并完成有界验收，PRoot 安装事实／展示资源分离于 2026-10-26 收尾；验证范围见任务及[生命周期记录](../../evidence/development/harness-stage1-lifecycle-2026-10-24.md)。不将已有薄端口/唯一 Engine 单独当作整体完成证据，也不重新登记已交付迁移为待办。按 2026-10-24 目标分层可直接重组当前类、接口、模块及全部调用者，不兼容旧内部入口。复用 SessionDirectory、ComposerInputState、TaskDashboardProjection、SessionCatalog；统一入口不再回调宽 ChatService，领域协调不依赖 Android、Room Entity 或 UI 类型。应用/工具服务与持久/恢复共同设计，按完整路径切换，避免两次提取半个宿主。不以空壳化、类行数或模块数量验收，不预建 CLI、远程服务或第二个 Engine。

沿 [HXA-286](../../completion-records/HXA-286.md#共同契约与退出条件)与现行 ADR/实现区分 Turn/call/Job/长期 ExecutionResource/artifact 身份及归属，调用返回/物理退出/输出收尽/结果落盘、cancel requested/confirmed、迟到事实、重启 reconcile 和清理责任。TurnEngine 与调用建档仍创建原 turnId/toolCallId，Job/资源由实际执行 owner 管理，领域持久端口保存这些事实及引用；不在语义尚未明确时固定数据库接口。

2026-10-24 接续改为既有唯一 Engine 上的应用命令/批次投影小片：287-A 收窄提交/停止，287-B 分开持久命令与展示；完整中立宿主由 287-C 实施并分别验证 Core/Room；消除 Engine 对 App/具体 Room 的依赖，保持唯一生命周期/事务/恢复语义而非保留现类，不为结构迁移制造第二 Engine。286 内容快照与 293-A 协同，288 仅改有证据的执行接缝，不再等待两套核心重建后共同接线。每个改动仍验证开始前、效果后提交前、提交后通知前三个窗口，fake ports 不代替真实 Room/执行证据，294 汇总而不推迟首次正确性验证。

区分四类所有权：TurnEngine 管整轮 live driver 与持久生命周期；ToolScheduler 管调度/观察槽位；Executor/Runtime 管实际执行容量及原执行身份；插件/宿主管共享资源引用。完成观察等待可释放 worker，Turn 终态、UI detach 或取消信号都不能证明 executor 已退出。HXA-277 的原生资源句柄消费现有 ExecutionOwnership / Runtime 退出与对账事实，不复制执行状态或替代原取消协议。权限准入始终归原 Dispatcher；就绪投影和资源引用不授予执行能力。

本节恢复导航与原生资源接线为 accepted，HXA-274/277 已完成各自有界实施与验收；HXA-287 的 A/B/C 及 PRoot 展示资源分离已交付，HXA-288 仍为已交付基线上的局部候选，范围分别按当前任务与矩阵记录；不得把两者概括为全未实施或全完成。按单一目标迁移当前调用者并删除旧内部 adapter、双写和双注册；Android/Room/Runtime 的真实基础设施适配保留。领域持久端口表达原子命令，不透出通用 DAO 或事务 lambda；Steer/最终答复、首 ModelCall/step、GoalRun/Turn 事务不可拆散。Room 是唯一生产持久事实，内存宿主只做测试。同一组完整 Turn 断言分别验证纯 JVM 宿主和真实 Room，必须保留幂等、取消、UNKNOWN、原调用身份及重建恢复。

HXA-287 同时保留参数准备、execution-start、持久结算和通知的阶段边界。持久提交是结果权威，后置通知失败不能撤销或重复提交终态；慢回调和外部代码不得在 Room 事务、准入锁内执行。未来 hooks 按 [工具契约](../tools/001-descriptor-contract.md)接入，不能直接拥有 Turn 状态或恢复调度权。

本次接缝重组必须在最小纵切即区分开始屏障前中断、外部效果后落盘前中断和提交后通知失败。当前版本重启沿 第 12 节 按原身份 reconcile，未知效果不盲重放，旧 Turn 不复活；cancel confirmed 不取代真实退出或改变 effect truth，迟到旧 generation 不覆盖新运行。来源/内容版本、授权投影、不可变模型输入和调用结果配对随首片验证，检索/摘要策略后置到 293。

### 2. 每个 Turn 保存 immutable execution snapshot

当前 Room schema 固定为 1（历史 v30 引入记录见 Decision history）；新 Turn 与 `turn_runtime_records` 在同一 Room transaction 创建。记录至少保存：

- providerId、modelId、providerSnapshot；
- Agent mode、chatToolsEnabled、reasoning；
- 实际获准的 TurnBudgets 与 GoalBudgets；
- 当前 Turn 执行期间需要持久记账的 model-call/token/tool-round usage。

配置字段创建后不可改；usage checkpoint 只能单调推进并使用 CAS，stale owner 不能退款或重复消费。Goal Turn 存的是 Goal clamp 后的 effective budget。

**进程死亡后不使用这些 checkpoint 复活旧 Turn。** 旧 Turn 的 runtime record 保留为审计、诊断和用量事实；successor Turn 重新经过 admission，创建新的 runtime snapshot 和新的 Turn budget。已消费用量保留为审计事实；当前额度与自动续跑轮次按 [预算 ADR](006-model-data-budget-boundaries.md) 和 [Goal ADR](../goal/001-lifecycle-and-completion.md)，不恢复已撤销的累计 token/时长/工具数门禁。

当前开发库按单一基线设计，不要求读取 v29 等旧开发版本，也不为旧 review-resume 入口保留 receipt/checkpoint 兼容字段。当前版本若缺少必要 runtime record，按损坏/不完整事实处理，不从当前 Settings 猜造原执行配置；successor Turn 必须创建自己的 snapshot。仍服务当前原子命令、去重和恢复的字段按真实调用保留，与旧版本兼容无关。
### Decision history — 2026-10-02：执行稳定性与业务结果验收分离

所有者明确取消以业务结果冲突为依据的全局执行互斥。终端/后台任务保留原身份与未知副作用记录，但不据此阻挡无关调用；同文件、同网络 origin、写/代码类别均不自动构成调度屏障。权限、原调用身份、短事务一致性、引擎和物理容量仍归 Harness；业务产物最终是否正确由用户和 LLM 验收。生产接线与测试归 [HXA-238](../../completion-records/HXA-238.md)，不将这次裁决当成设备验证。

### 3. ToolCall batch 与模型历史按原调用顺序结算

一次模型响应中的 ToolCalls 是一个 batch。每个 call 独立持久化状态与结果；读写与代码调用均可在物理容量内并发，不因潜在用户文件/业务结果冲突全局串行。仅非重入引擎、原执行控制、数据库/内容存储提交和实际资源容量维持必要同步。模型历史按原模型 call sequence 回填，不按完成时间回填；需要前项结果的调用由模型在后续 batch 发出。

模型产生 TOOL_CALLS 后，整个 batch 必须先 durable settle。只有所有 call 的 outcome 都可确定时，才能追加该批 TOOL_RESULT 并创建下一 ModelCall。

重复 tool identity 在执行前拒绝。外部副作用不放进 Room transaction，事务失败不意味着外部 effect 回滚，也不能据此自动 replay。

### HXA-232：自动核查与明确结束（2026-09-30）

发生 NEEDS_REVIEW/非用户停止的 INTERRUPTED 后，先由宿主按原调用身份读取持久回执，并在有原订阅/PRoot 执行绑定时作有界查询。没有可由只读核查进一步回答的具体目标，宿主直接结束恢复，不创建子 Turn 或 ModelCall；这一步不依赖 Provider 快照。只有存在绑定到原操作、尚待核实且当前获准读取的具体目标时，才可按既有准入规则以 `auto-recovery:<parent>` 持久请求身份最多创建一个只读核查 Turn。核查不能升级模式、修改配置、提交写操作、复用旧执行或递归创建核查后继。准入要求原前驱仍是会话最后一个 Turn，Provider/模型快照未漂移；用户 Stop/pause、撤权、模型不可用和额度不足均不被绕过。崩溃发生在持久 claim 与 admission 之间时明确结束，不无限重试。

核查结束关闭旧 attempt，保留原 ToolCall/result/review 与外部执行所有权。无法证明的副作用继续 UNKNOWN；不自动写 ACKNOWLEDGED_UNKNOWN，不把只读核查回复算作原任务成功。模型或授权不可用时持久化可见的结束通知，不能伪造模型已作判断。下面保留的人工 review 服务是可选的显式事实操作，不再是自动核查或结束 attempt 的前提；旧未知效果事实继续可见；普通新用户任务仍经正常权限，不因历史 UNKNOWN 全会话拒绝写入。自动核查自身仍限只读，不借此扩大自动执行授权。

中断提示归原任务而非整个会话：原任务与核查后继各自结算生命周期，但只按原任务身份保存一条类型化通知，重启不重复生成。展示从当前原任务事实判定普通中断、结果待确认或核查未完成；正常用户停止不显示此警告，核查后继不另占提示。有助手正文时，通知和适用的处理入口归原任务的助手回复；无正文时，使用原轮次的助手侧状态行。用户消息旁、无关后续回复和输入框底部不重复展示。会话内不提供只重述已见内容或只有空结果的“查看详情”；任务页仍可按原任务身份查看结果。“查询结果”只核对原执行的已有事实，不把看过详情或点过查询记作人工确认。历史未确认事实仍提供给模型以避免重放；不得指示所有新请求停工或在无关回复中反复警告。

队列保存受理时的配置指纹、输入内容与附件绑定。用户可以在 Turn 运行中编辑 Provider。投递时配置不匹配、Skill 或引用权限失效、需要复核或证据不足时，原输入以具体原因停在 NEEDS_ATTENTION，保留 FIFO 顺序。用户恢复原条件后可对当前 revision 显式继续。Stop 与归档阻止自动恢复，未知效果仍由原 Turn 记录。

进程中断、目标结束、投递或准入失败等候选按每条输入一次的持久 claim 重验。验明原配置、权限和内容后才能恢复；重验发现等待条件时更新原 revision 对应的停泊原因。确认附件哈希已变或用尽恢复机会后再次遇到可恢复故障时，才可将原输入结算为 FAILED 并记录结束通知。只有用户来源且原目标已结束的 Steer 可以转入 Queue。

### Decision history — 2026-09-30：审查修复的输入与观察边界

所有者授权同时核实并修复完整审查报告及补充问题。反问的自定义文本仍按界面声明优先于选项；已送达或待投递答案不重复提交，撤回/明确投递失败允许新尝试并保留旧记录。会话分支只复制反问历史，不重新激活原问题、审批或执行。答案状态变化通过持久输入投影通知 UI。

原 Runtime 的 RUNNING、已成功可收集、明确终态和查询失败分别处理。自动观察有界，失败后有冷却与显式重开后的重新观察；观察完成不等于任务成功，任何重新观察不得重发原命令。只读核查可获得有界、凭据过滤、明确标记为不可信数据的原输出摘录；不足的证据保留 UNKNOWN。用户停止与总预算约束不变。

### 4. UNKNOWN 是 effect uncertainty，不是普通失败

只有系统无法证明外部 effect“已发生”或“未发生”时才进入 UNKNOWN 语义。

- ToolCall live UNKNOWN -> NEEDS_REVIEW；
- process death 时 RUNNING ToolCall -> INTERRUPTED；
- process death 时 PENDING / AWAITING_APPROVAL -> CANCELLED + interrupted-before-execution result；
- COMPLETED/FAILED/DENIED/CANCELLED 保留原 executor 事实。

Turn 的恢复语义改为“**旧 attempt 关闭，不复活旧 Turn**”：

```text
live UNKNOWN in an eligible active chat click batch: RUNNING_TOOL -> ordered result backfill -> WAITING_MODEL
other live UNKNOWN (including cancellation): RUNNING_TOOL / CANCELLING -> NEEDS_REVIEW
review complete: NEEDS_REVIEW -> INTERRUPTED (or explicit CANCELLED discard)
process death: any other nonterminal Turn -> INTERRUPTED
INTERRUPTED: execution-terminal; never -> BUILDING_CONTEXT / WAITING_MODEL
```

同轮只读核查后，模型正常交付的文字按原会话保存，最后一次 ModelCall 可为 `COMPLETED`。若原调用仍待核查，Turn 收为 `INTERRUPTED`。人工核查以原 Turn 和 ToolCall ID 为准，即使其后已有其他批次，也只记录对原调用的判断。

`NEEDS_REVIEW` 表示旧 Turn 的执行已经停止、但 effect truth 仍需用户/系统核查；它不是可以恢复运行的 phase。`INTERRUPTED` 是一次 Turn execution attempt 的终局结果。再次进程死亡不得改变这些事实。

Stop、Goal deadline 或 approval cancellation 与 UNKNOWN 同时发生时，UNKNOWN 优先，不能被 clean cancellation 或 FAILED/INTERNAL 覆盖。

审批卡投递失败且执行器未进入时，向模型返回投递失败及未执行事实。用户的拒绝须来自实际审批决定。批次内单个调用被取消时按其执行边界记录效果，其他槽位继续结算。用户停止整个 Turn 时，保留所有已收集结果并阻止开启下一次模型调用。

### 5. 人工 review 是不可变事实，不改写 executor state

`tool_call_reviews` 是 ToolCall 的不可变人工核查事实：

- CONFIRMED_APPLIED；
- CONFIRMED_NOT_APPLIED；
- ACKNOWLEDGED_UNKNOWN。

相同 decision 重驱幂等返回 first-writer durable row；不同 decision 返回稳定冲突。review 不能授权能力、扩大 scope、改写 ToolCall state 或把 ToolResult 伪造成成功/失败。原 ToolCall / ToolResult 永远保留 executor 当时的事实。

普通活跃 Turn 在原调用效果未知后可以有后续只读观察。结束时仍有待核查调用，宿主在结算事务中保存模型回复和 ModelCall 的实际结果，将该 Turn 收为 `INTERRUPTED`。人工 review 使用该 Turn 内原始 ToolCall 身份，后续批次、工具回包和助手正文均保留。Goal 和自动核查后继沿用各自的停泊及结算契约。

review **只解决/记录 effect truth，不恢复旧 Turn**：

- 全部 uncertain call 为 CONFIRMED_APPLIED / CONFIRMED_NOT_APPLIED：旧 Turn 从 NEEDS_REVIEW 关闭为 INTERRUPTED，记录稳定 review-resolved reason；
- 任一 ACKNOWLEDGED_UNKNOWN：旧 Turn 同样关闭，保留“用户已接受仍未知”的事实；
- 显式放弃旧 attempt 可以进入 CANCELLED，但不能把未知 effect 改写成“未发生”。

CONFIRMED_NOT_APPLIED 只表示用户确认原 effect 没发生；后续模型若要执行同类动作，必须在 successor Turn 产生**新的 ToolCall**并重新经过正常 policy/approval。

### 6. 中断后的 continuation 使用 successor Turn

Process death、live UNKNOWN review 或用户显式继续后，Helix 不重新打开旧 Turn。用户点击“继续上次任务”或发送新的用户消息时，创建新的 successor Turn。

successor admission 必须：

1. 记录稳定的 predecessor/recovery-from Turn identity（专用字段或等价 durable fact，不能只靠 UI label）；
2. 重新经过 request receipt、DurableSessionGate、Provider/model/run-control snapshot 与 fresh Turn budget；
3. 构建有界、模型可见的 `RecoverySummary`，至少包含 predecessor、已完成事实、未完成/中断事实、uncertain effects、review decisions、相关 Artifact/check；
4. 以新的 ModelCall 从当前 durable world 开始，不 backfill 成旧 ModelCall 的继续帧；
5. 原 ToolCall 永不自动 replay；同类动作必须是新的 ToolCall。

模型负责根据 RecoverySummary 和当前文件/测试/外部状态判断“还差什么”；Harness 不恢复旧 model step/tool round 来替模型决定工作流。

#### 未决 effect 不冻结整个 Session

历史 NEEDS_REVIEW / INTERRUPTED 本身不再阻止创建 successor Turn。若仍存在未解决 effect：

- 模型请求、历史检查和 read-only/inspection 工具可以继续；
- 普通新用户任务按正常权限准入，不因历史 UNKNOWN 全会话拒绝写入；自动核查自身仍限只读。原未知效果保留给模型，新动作不能盲重放旧调用；
- ACKNOWLEDGED_UNKNOWN 只记录人工事实，不授予新权限；新的 ToolCall 不复用旧 approval/receipt，仍经过当前策略和必要审批。

这保证 Session 可继续理解/检查当前世界，同时不会因为“开了新 Turn”就盲重放危险副作用。

### 7. Goal 是长期 intent，GoalRun 是一次执行 attempt

Goal 可以跨多个 Turn/Run 持久存在，但 crash/review 后不恢复 same open GoalRun。当前 Run 随旧 Turn 结束为 interrupted/blocked outcome；用户显式继续或合法的后继准入创建新的 GoalRun/Turn。

- runCount 按新 Run 增加；
- 已消费 Goal 累计 usage 不退款；
- successor Turn 获得新的执行快照；适用额度及自动续跑上限沿现行预算/Goal ADR，不恢复历史累计门禁；
- review decision 成为新 Run 的 RecoverySummary 事实，不触发 `BLOCKED -> RUNNING` 的 same-run 特例；
- Goal 有 unresolved effect 时可保持 BLOCKED；核查完成后进入可重新准入的 PAUSED/READY 语义，再由新的 Run 继续。

### 8. session durable gate 与输入交付

没有 live Job 不等于可以绕过 Engine，但 gate 的职责是防止**多个 live owner**，不是永远冻结存在历史中断记录的 Session。

- exact clientRequestId dedup 在 blocker 前处理；原 accepted request 重驱返回原 Turn；
- 真正 live 的 nonterminal Turn 继续阻止第二 live Turn；
- INTERRUPTED 是旧 attempt 的终局，不阻止 successor admission；
- NEEDS_REVIEW 不阻止普通 successor Turn；第 6 节保留原未知事实、不重放及自动核查只读边界；
- 新会话普通发送默认 Queue；用户可将本会话发送方式持久设置为立即发送。该设置仅作用于后续新输入：发送时有可接收的 live Turn 则冻结其身份为 Steer，否则正常 Queue 准入。Steer 仍只在目标 Turn 的合法协调点进入；
- 未消费 Queue 在输入框上方直接展示，正常完成后按原顺序消费。用户可对单项点击“立即发送”，重验证原配置、附件和当前 live Turn 后以 revision CAS 转为 Steer；保留原输入身份和内容，不能复制重提、默默绑定新 Turn 或释放 Stop 停泊项。失败保留原队列，消费后不再可编辑/转向。界面观察 Room 投递变化，不依赖最终回复或轮询。
- process recovery 本身不重放旧 Turn/Queue；HXA-232 的持久去重只读核查及队列有界重验证按上文独立准入。用户 Stop/pause 停泊项不自动发送。

Queue、Goal continuation、revise、regenerate、Share/Voice 等 successor 最终都必须重新经过 TurnEngine admission，不能只看 process-local Job map。
### 9. REVISE 与 REGENERATE

用户可以选择当前对话中较早或最新的一条用户文本消息。编辑框只提供“修改并重新发送”和“取消”。取消丢弃本次修改，保留原对话。确认后在原会话创建新的请求和 Turn，以所选消息之前的有效历史加上修改后的输入生成新回复。原问题、对应旧回复和其后的对话退出当前历史，包括由这些内容派生的摘要和工具交互。编辑框重发的是正文，不使用普通草稿里的材料；原消息含有附件、引用或 Skill 选择时，须在确认前提示不随正文发送，不能把被取代输入的授权复制到新请求。普通输入草稿独立于这次编辑。

回退仅作用于对话上下文。已经写入文件、发送到外部服务或在设备上执行的动作仍可能有效。原请求、工具执行和未知效果保留原身份供审计和核查；新调用重新经过当前授权。重投同一请求读取原持久回执，用户显式再次提交则创建独立请求。

REGENERATE 必须显式携带 session、target assistant identity/version 与 clientRequestId。在同一 Room transaction 内：

1. re-read 并校验 target；
2. 校验 request fingerprint；
3. 处理 duplicate/conflict；
4. 创建 replacement Turn/runtime snapshot/首个 ModelCall；
5. 标记旧 answer superseded；
6. commit 后才启动 live loop。

transaction 失败时旧 answer 保持可见；不得先隐藏旧 answer 再尝试 submit。

### 10. receipt 与幂等

创建 Turn 的 SEND/REVISE/REGENERATE 使用 `TurnEntity.clientRequestId + inputFingerprint` 作为 durable accepted receipt。fingerprint 覆盖 intent、session、target identity/version、规范化输入身份和必要 immutable configuration identity。

- same requestId + same fingerprint -> 返回原实体；
- same requestId + different fingerprint -> REQUEST_ID_CONFLICT。

QUEUE/STEER 使用 SessionInputEntity.inputId。Tool effect review 使用独立 immutable review fact；successor Turn 使用自己的 submit receipt，不需要为 same-Turn next ModelCall 维护 review-resume receipt。InteractionReceiptEntity 只属于模型结构化提问，不复用。

### 11. cancellation 与 terminal settlement

TurnEngine 是 cancel 与 terminal 的唯一 durable 入口。

live Turn 先 durable 写 CANCELLING/输入停泊，再通知 process-local driver cancel。NEEDS_REVIEW 的“放弃/接受未知”通过 review/abandon command 关闭旧 attempt，不用普通 cancel 伪造 effect truth；INTERRUPTED 已是 execution-terminal，不再提供 resume/discard 两种互斥解释。

terminal settlement 原子提交最终 assistant、Turn terminal、当前 ModelCall terminal 和当前 GoalRun settlement。ChatService 只消费 settlement 结果更新 UI/frame/reminder/scheduling，不再次补写 durable terminal。

### 12. process-death recovery

startup recovery 只从 TurnEngine 进入并只读取 Room fact，不 replay 外部动作。

- terminal：不动；
- NEEDS_REVIEW：保持 review-pending、execution-stopped；
- 其他 nonterminal Turn：转 INTERRUPTED execution-terminal；
- RUNNING ModelCall：转 INTERRUPTED；
- 同一 Turn 的多个 RUNNING ToolCall 全部成为独立 uncertain identity；
- PENDING / AWAITING_APPROVAL ToolCall 确定性取消为 interrupted-before-execution；
- recovery 重复执行不产生新外部调用、不创建 successor Turn。

同轮推理重试登记的后继 **ModelCall** 仍属于原 Turn。若在登记事务提交后、退避期间进程死亡，原失败调用保留失败事实，已登记的运行中调用按原 ID 结算为 `INTERRUPTED`。登记证明数据库已接受下一次尝试，不能证明端点已收到请求，也不能证明它未收到。重开聊天不补发这次请求。

恢复完成后，Engine 暴露中断工作和未决效果。用户明确继续上次任务时，新建关联原轮的后继 **Turn**，按第 6 节重新准入，并用 `RecoverySummary` 告知模型此前的执行事实。用户直接发送新消息也按新请求准入，即使文本相同，也不是恢复旧 ModelCall。旧审批回执和旧轮的预算快照均不能用来恢复原执行。

[主流实现对照](../../research/topics/agent-turn-stop-behavior-2026-12-10.md#重复调用用户停止与长任务)支持保留旧轮身份和中断终态；Room 登记与结算是 Helix 的本地实现。[两阶段设备验收](../../research/topics/agent-turn-stop-behavior-2026-12-10.md#2026-12-11-同轮恢复验收)用独立端点核对了上述退避窗口的实际收件次数。
### 13. ExecutionOwnership 与 timeout

Deadline Expired、Executor Exited、Effect Settled/Isolated 是不同事件。coroutine timeout/cancel 不能释放仍执行中的 effect ownership。

ordinary executor 的 permit 在实际 executor return 后才释放；retained PRoot/PTY owner 只有在明确 no-start proof 或 terminal reconciliation 后释放。超时后 executor 若仍运行，所占物理容量及该具体不可重入引擎/控制通道继续保留；同文件、同 origin、写/代码类别不自动阻断无关工作。插件引用释放继续遵循 第 1.2 节 与各 Runtime 的真实退出事实。

### 14. Observation

Room 是 terminal/interrupted、review、receipt、runtime snapshot、successor relation 的权威。内存流可以提供 token/progress 增量，但 Activity recreate、晚订阅、process restart 必须可以只从 Room 读取：

- Turn terminal / NEEDS_REVIEW / INTERRUPTED；
- predecessor/successor continuation identity；
- unresolved/reviewed ToolCalls；
- Queue/Steer disposition；
- Goal state / Run outcome；
- submit/review receipt。

UI 不直接访问 DAO。

### 15. Tool presentation 不是 execution authority

仅原生 Linux 命令 `bash` 与 `code_linux_job_start` 在模型参数中提供可选 `description`。字段说明引导模型在命令难以一眼看懂时用用户语言简述动作。其他工具沿用自身参数，第三方工具自行定义的 `description` 作为业务参数传递。

命令说明在可信工具入口提取、清理，并与规范业务参数分开持久化。执行、审批绑定、参数哈希和 Provider 历史使用业务参数。省略或无法展示说明时，命令仍按其业务参数校验与执行。导出沿用既有脱敏规则。

命令折叠行优先显示有效说明，缺省时从实际命令生成有界预览，必要时回退到本地化操作名。界面独立显示真实工具名和执行状态。后台控制行显示本次动作，可用时附原任务标题。其他工具按实际操作及目标显示。展开查看实际参数与结果，审批卡依据实际命令、参数和作用范围展示。已知工具 schema 中的内部定位元数据不进入聊天预览、完整内容及搜索片段；正文、代码、错误和未知第三方业务字段不按关键词删改。原参数、结果、call identity 及审计仍保存在持久记录和显式技术诊断，模型上下文不受展示投影影响。待审批卡保持可见；status、result、approval、UNKNOWN/NEEDS_REVIEW 始终来自 Harness，不通过额外 LLM 总结推断执行事实。自然语言过滤是有界防护，不是语义真实性证明；通过过滤的文本仍不获得执行或授权权威。

Mobile Use输入动作的模型可见结果采用`status=DISPATCHED`、`effectStatus=UNVERIFIED`，只确认派发/平台动作调用完成，不能证明目标接受触摸或用户任务完成；后续由模型通过新观察或直接业务事实核验。此处UNVERIFIED不是执行器丢失回执的UNKNOWN，不改变ToolCall完成、取消、NEEDS_REVIEW或恢复状态。平台未提供拒绝回执时，不从节点缺失/页面不变伪造敏感过滤原因；Helix自身明确的敏感目标拒绝仍是执行前失败。仅变更Mobile Use工具输出契约与版本，保留历史结果，不修改核心状态枚举、Room或自动重放策略。

#### 主聊天时间线的执行过程摘要

活跃 Turn 的常规进度默认占一行。该行随当前阶段和动作原位更新，例如从等待模型变为读取某文件；多个调用并行时显示实际运行的调用数，随各调用开始和结束更新。可确认的过程文字（如 `TOOL_PROGRESS`）和已定位到本 Turn 的普通工具调用默认收在行内，点开即可按原序查看。工具阶段不沿用上一段模型流文本：已归档的调用前言由过程行展示，不能在行外再作为实时答复显示一次；后续模型轮次的新答复仍直接显示。待审批动作在行外直接显示实际请求、范围和可用操作。用户消息、实时答复正文及用途无法确认的助手正文直接展示；消息措辞、相邻位置和分页窗口末尾均不足以判定中间消息。

Room 确认 Turn 成功结算后，最终答复直接展示，已确认的常规过程及无待核查效果的成功调用保留在默认收起的执行过程行。没有过程可回看时省略该行。搜索命中收起的记录时自动展开并定位原项。

摘要沿用原 Turn 和调用身份，展开后按原序查看过程原文、工具状态与详情，搜索仍可定位到组内记录。遇到失败、拒绝、取消、UNKNOWN、NEEDS_REVIEW 或仍需核验的效果，主时间线保留相应事实和可用的恢复动作，即使后来收到最终答复也不能把这些项归为成功。重开会话按同一组持久事实投影；折叠仅改变阅读方式。

### 16. 当前输入与静默会话缓存

- 用户模式、预算、推理选项修改与后续发送按调用顺序进入应用层队列，再使用既有 submission gate。发送不能越过先前未完成的配置写入；调用方取消等待回执不取消服务已接受的动作。队列仅负责进程内顺序，正式输入与运行配置仍以 Room 为准，启动时继续重验证会话、活动 Turn、权限与配置，不能放宽绑定校验来掩盖竞争。
- 输入框以用户当前编辑为准，每个会话保留一份独立的最新输入。缓存没有历史版本合并、expectedRevision 冲突或人工保存步骤；旧页面延迟写入不能覆盖之后的编辑，旧接收回执不能删除下一条输入。
- 不展示“草稿已保存/正在保存/未保存”及重试保存控件。普通输入可在缓存缺失、损坏或写入失败时继续编辑和发送。历史消息在独立编辑框中修订，提交规则见[第 9 节](#9-revise-与-regenerate)。附件不可用、模型未就绪、真正的消息接收失败仍显示与原因对应的信息。
- 缓存采用应用私有、不参与备份的 `composer-input` 文件目录；会话 ID 哈希命名，单会话一个当前 JSON，经串行写入和同目录原子替换。文本、附件引用、修订目标和输入交付选择只保存当前快照，不进入模型历史、不保留缓存版本链。缓存写失败保留进程内输入并允许正常提交。
- 点击发送直接冻结当前文本/附件/请求身份，经现有附件、出网和 Turn/Queue admission。正式输入、消息、接收回执及审批仍由 Room 持久化；缓存不能替代重复提交核查。收到 Accepted/Enqueued 后清除该请求及更旧的缓存，保留更新输入。未接收、等待确认、取消确认不清输入。
- 非空新会话保留最小会话元数据，便于返回并找到对应输入；这不是将输入正文写回草稿表。清空输入、接受消息或显式删除会话后清理其当前文件。文件缓存仍属于磁盘写入，但不属于需要长期保存的业务记录。
- 所有者于 2026-09-29 追加要求清理废弃表：当前开发期 Room v1 baseline 移除 `composer_drafts`、对应 DAO/Room Entity 与注册入口，不再保留结构兼容。文件输入使用独立 `ComposerInputSnapshot` / `ComposerInputCache`，不是 Room aggregate；不引入旧库/文件双写。所有者随后明确授权开发期覆盖升级遇到 schema identity 不兼容时直接删库重建，文件保留；不把更新源码说成设备数据已经清空。正式消息、队列、回执和仍在使用的 CUSTOM 权限编辑表保留。

### 17. 会话查询与管理

会话保存历史，Turn 拥有执行生命周期，插件/终端资源另有原 owner。用户 UI、模型工具、通知/浮窗通过宿主应用命令和窄查询协作；模型入口仍走原 Dispatcher，不能直接调用 DAO 或借当前打开的页面选择目标。Mobile Use 不拥有宿主会话管理，执行服务不决定历史检索/上下文选择。

HXA-295 A 先交付当前会话 `session_status/history/search/read/rename`：身份来自原工具调用，正文仅含本会话有效 USER/ASSISTANT 文本与用户已分享的不可变引用，排除系统提示、已替代消息和工具轨迹。压缩不等于删除原文；仍保留的历史可按需读取。读取必须有界、验证内容身份、报告剩余/不可读范围，不能将摘要或历史“成功”升级为新的执行事实。用户显式选择的会话引用采用轻量、固定版本的只读清单：发送时捕获可见 USER/ASSISTANT 消息截止、数量、大小及修订指纹，正文不注入首轮上下文。模型以当前会话中已接受的用户引用消息 ID/清单哈希调用同一 session_history/search/read；Dispatcher 原调用身份和持久绑定共同约束来源。每次读取前后校验源在该截止内的修订，追加不可穿透；编辑、删除或不可读时明确失败，不静默替换版本，不建立复杂历史版本库。读取分页、来源及游标可追溯，凭据内容拒绝外发；不开放未选择会话、源附件、权限或执行资源。Chat 工具关闭或模型不支持工具时明确提示，不能靠内联回退绕过选择。重命名是正常 LOCAL_MUTATION，仅更新当前 title，以旧标题和原活动 call 作原子条件；提交后的通知失败不改变已提交事实。现有用户创建/分支/归档/恢复继续沿原语义。

已接受引用的只读范围在目标会话内保留，后续 Turn 可继续按需读取同一固定版本，无需每句话重选。工具调用仍校验当前活动 Turn/call 及原用户消息绑定；跨目标会话不可复用。原绑定消息删除或被修订替代后不再授权，来源删除/编辑导致不可用时须重选；已读取并发送的片段不能撤回。输入区移除只影响尚未发送的选择。

HXA-295 B/C 在 HXA-286/287 契约和应用宿主上承接跨会话能力：B 受控查询/管理、C1 幂等创建及 C2/C3 Queue/Steer 投递已于 2026-11-12 完成有界验收，具体范围见 HXA-295，不外推为子 Agent 或所有跨会话旅程通过：

- 用户显式授予的目标/操作范围分别约束查询、元数据变更和发消息；授权版本在查询、执行和发布边界校验。项目成员、同目录、知道 ID、引用快照或 FULL_ACCESS 本身不开放其他会话。
- 2026-11-23：`session_archive` / `session_restore` 由动作名确定目标状态，宿主将相反状态作为数据库更新前置条件，与活动调用和授权修订一并校验。重复请求经授权复查返回 `applied=false` 和实际状态，保留原归档时间。
- 2026-11-12 B 接线：会话菜单显式选择来源/目标，历史读取与元数据管理分别保存到 Room 的修订授权。撤销保留版本以使旧调用/游标失效。列表 SQL 先过滤目标；历史游标绑定来源、目标、操作、查询、授权修订与截止内内容指纹，返回前复核。跨目标读取不传递引用/附件权限；元数据 CAS 与原活动调用及授权修订共用提交边界，归档仍不停止执行。
- 创建只建立新身份，不隐式运行；原会话授权、审批 proof、Mobile Use frame/node 或运行句柄不复制。创建/投递采用持久 receipt；重复请求不重复建对象/执行，内容冲突明确拒绝。
- 投递保留可信来源类型及源 session/Turn/call；模型转发不是目标用户输入，不能启用 Skill、修改授权或冒领审批。投递由独立目标许可控制；实际执行使用目标会话当前权限和正常审批，不将来源权限与目标权限求交集。
- Queue 与 Steer 共用原准入，Steer 绑定 `expectedTurnId`；目标结束/变化不能静默转向新运行。已结束任务的继续工作建立新 Turn，原终态和 UNKNOWN 不重写、不重放。
- 受理、排队、进入上下文、实际运行与终态是不同回执；停止受理不等于实际退出。归档只组织会话，不停止/删除/撤权。子 Agent 拓扑、递归互唤和远程环境不是本能力的隐含部分。

类型可在重构中直接调整，迁移同一行为路径时删除旧实现与重复入口，不为首版保留兼容壳。详细取舍见[本次研究](../../research/topics/session-management-2026-10-16.md)，实施与验收归[HXA-295](../../completion-records/HXA-295.md)。

### 18. 会话查询投影与执行来源

会话目录按 `lastActivityAt, id` 排序；有效的用户/助手可见消息推进活动时间，旧历史分支复制保留原消息时间但不冒充新的对话活动。原始正文仍由 ContentStore 保存；Room 的 `message_search` 是可重建的查询投影，正文、大小写折叠文本与消息/内容身份在同一消息事务发布，修订过滤、分支复制、删除级联和标题变更保持一致。

未命名会话持久化空标题，显示层提供本地化占位，草稿缓存/设置物化不把“新建会话”写成正式标题。普通输入首次受理时，在同一事务内仅初始化原 sessionId 的空标题及搜索投影；用户命名非空且优先，后续输入、恢复和重复回执不能覆盖已有标题。当前使用有界首条输入文本，不额外调用模型、不推测历史占位标题归属。标题与目录同时读写时由同一事务防止互相回写旧值。

搜索返回有界结果与原文片段，不先截断待搜索会话/正文，也不把搜索投影用于模型上下文、授权或恢复。中文与任意字面子串采用 SQL `instr`，当前不是 FTS；投影增加磁盘占用，查询仍随被搜索文本增长。会话页面初始读取最近 100 条有效消息，按用户请求增加历史窗口；搜索定位读取命中附近窗口，支持回到最新。工具时间线按同一消息窗口查询，窗口内的工具卡完整返回。页面窗口仅用于展示。

ModelCall 和 ToolCall 在原 Turn 内各有事务分配的 ordinal 与 createdAt；ModelCall 记录 settledAt 和已提交工具批次消息，ToolCall 显式记录来源 modelCallId/callIndex。外键约束来源同 Turn，唯一键禁止重复批次索引或序号；无模型来源的直接调用保留 null，不根据相邻行/rowid 猜测。拒绝、取消及错误调用也保留原来源，实际执行身份、原序回填和 UNKNOWN 不重放保持。

GC 引用查询具有索引；目录按需遍历，仅每个候选的引用复核与删除持有正文发布协调锁，不能把整个目录遍历放入该锁。搜索投影不是额外的内容保留引用；会话删除时随消息删除，仍保留原隐私清理边界。

## Decision history

- 2026-12-10：普通聊天仍在运行、批次已完整结算且待核查项均为宿主绑定的 Mobile Use 点击时，允许按原调用 ID 和顺序把结果交给下一次模型请求。原调用保留 `NEEDS_REVIEW`。有未决效果时，同轮仅可请求当前权限允许的只读工具；后续读屏只能证明观察时看到的状态。模型可给出文字终答，原点击始终不得自动重放。Goal、停止中、已中断和恢复轮沿用各自的停放与恢复规则。循环保护撤下工具后，按模型实际交付的文字与结束事件结算。竞品差异与证据边界见[停轮调研](../../research/topics/agent-turn-stop-behavior-2026-12-10.md)和[状态分析](../../research/topics/tool-result-and-turn-states-2026-12-10.md)。

- **2026-10-29**：Owner 要求会话引用改为轻量标识与按需读取；复用原会话工具，采用固定截止与修订指纹校验，不自动注入摘要/近期正文，不新增向量库或跨会话执行授权。

- 2026-10-28：按 Owner 要求将中断反馈绑定原任务：类型化通知持久去重，原回复内联展示、详情只读；核查后继不另占提示，不再阻断无关新请求或要求模型重复警告。原执行身份、UNKNOWN 事实、权限和不重放边界不变，实施与主机/设备边界见[修复记录](../../bug-fixes/2026-10-27-preview-state-and-plugin-import.md)。

- 2026-10-24 阶段 B：Core TurnRoundCoordinator 直接实现 AgentTurnJournal，经 TurnRoundStore 调用原子持久命令，成功后推进唯一 BatchTurnRuntime；RoomTurnRoundStore 直接承接事务，删除旧 App coordinator 与 journal 转调层。工具业务持久/审批身份与可丢弃卡片、字符串和时间线投影分离；UI 缓存不参与审批授权，原 Room 身份/状态与 broker 校验继续生效。通用 CancelSignal 归 core:model，未改变执行后取消的 UNKNOWN 语义。完整 Engine/live driver 的宿主依赖仍由后续 C 收敛。

- 2026-10-24 阶段 1：普通提交、队列交付和恢复检查汇入应用提交命令，停止汇入应用停止命令，均继续调用原 Engine/Room 准入。会话必须显式绑定，不回落到当前页面；准入重验归档与 Provider/model 绑定。拒绝是类型化事实，由 UI 映射文案，不能伪装已启动。此应用边界不代表完整 Turn 宿主已中立化，事务、执行身份、权限、取消及终态仍只有原权威。

- 2026-10-24：按当前唯一 Engine/Runtime 端口、已交付 UI/原位/日志与残余 ChatService/批次投影调整规划顺序；保留完整中立宿主的未完成边界。未修改 durable/审批/UNKNOWN/取消/真实退出语义，不引入第二 writer 或业务恢复流程。

- 2026-10-16（发布前恢复审查）：Owner 再确认架构取舍以当前合理性、未来能力集成及主流实践为准，不为旧开发库/旧内部接口留兼容约束；删除本 ADR 的旧 v29/review-resume 兼容要求。三个崩溃窗口是当前正确性与未来迁移均须验证的时点，不是自动延期的缺陷清单；当前故障注入及修复见[审查记录](../../evidence/development/crash-window-review-2026-10-16.md)。取消、授权、原调用事实和同版本恢复不作为兼容负担删除。

- 2026-10-16（预览后共同接线）：Owner 要求优化既有重构/能力补齐文档。286 先固定原子领域命令需要的身份、幂等键和可恢复事实；287-A/288-A 分别通过后共同接最小真实 Room，包含读取及受控外部效果，覆盖开始前、效果后提交前、提交后通知前三个窗口。数据库事务不跨外部执行，Runtime journal 与 Room 按原身份分阶段对账；通知/查询投影不是第二账本。297 的来源/搜索/窗口、295 A 与 301 的运行证据作为现有基线，295 B/C 依赖相关命令切片而非整个宿主重构完成。仅明确现有目标的验收，不新增跨会话授权或实施结论。

- 2026-10-16（存储查询与来源）：Owner 要求结合竞品直接优化且不兼容旧内部方案。HXA-297 接受活动排序、事务搜索投影、页面历史窗口、持久调用序号/来源及 GC 查询边界；仍以 Room/ContentStore 为权威，JSONL 归 ADR-AGENT-005。宿主重组继续由 287/288 接续，不借查询优化新增跨会话授权。

- 2026-10-16（提示一致性）：Owner 要求当前完成局部契约问题。HXA-296 统一基础、模式、Goal、压缩、恢复与反问指导；澄清不能冒充审批，工具耗尽不能伪造 Goal 回执。压缩宿主指令使用 SYSTEM，历史保持数据，回填摘要不生成授权或执行事实；保留用户约束和最新纠正。

- 2026-10-16：Owner 要求竞品调研、现在实现必要会话管理首版并加入后续重构，明确不兼容旧内部方案。接受当前会话/已分享快照的查询和条件标题变更；受控跨会话列表、创建与投递由 295 B/C 接续 286/287。保持历史/输入/执行、用户授权与模型内容分离，不自动启用子 Agent 或远程执行。

- 2026-10-15（顺序复核落地）：将身份、完成、取消与恢复契约前置到 286；287 以完整 Turn 最小纵切验证 crash/reload、call/result 和无页面审批停止，基于同契约与 288 执行核心集成后扩展 Room/领域适配，避免先提服务再反复固定存储。仅更新文档任务，保持既有恢复和设备授权边界。

- 2026-10-15（扩展性补充）：Owner 要求防止重构限制后续持久终端/子 Agent/hooks/LSP。明确单一实现可承载隔离运行，保留同会话准入；补执行/提交/通知阶段责任，由 HXA-287 验证现有反例，不预建子任务调度器。

- 2026-10-15：Owner 要求按本次评审调整文档与任务。接受应用命令与完整 Turn 合并目标（HXA-287）、执行/产物接缝（HXA-288），取消“等待第二消费者”前提；保留单一 Loop/Engine、原子持久命令和真实 Room 适配。本轮未实施，不重做 274/277 或扩展远程部署。

- 2026-10-14：Owner授权新一轮20分钟定向验证。针对已证实的动作后过早采样，set_text/scroll的可选观察复用AutomationWaiter：在原deadline内最多1秒、50ms轮询，完整页面内容/几何连续200ms稳定才ATTACHED；持续变化/不完整为UNSETTLED且不发布节点，原派发事实仍UNVERIFIED。暂停、撤权、取消或超时不发布早先快照；无动作重放或目标保护放宽。该短稳定窗不保证后续不变、不验证业务目标，浮窗恢复影响及真实收益仍须定向设备证据。工具版本5→6。

- 2026-10-14：Owner追加综合优化Mobile Use闭环。输入/滚动的已知DISPATCHED回执可携带原调用授权内的新语义观察，最多32节点/12KiB节点载荷；观察失败、取消或过期保留原派发事实并明确缺少新观察，不把它改写成动作失败、VERIFIED或UNKNOWN，不延长权限、跨后端重放或隐式发起后续动作。旧token仍失效；附带观察提供新token供模型读取与独立判断。其他动作保持原流程。窗口状态/层级变化及未知目标保持保守；可识别非目标窗口的普通控件事件不使目标generation变化。新查询scrollable及工具版本、描述、Skill同步；设备效果须另验，不继承旧R6。

- 2026-10-14：Owner要求消除Mobile Use手势完成被误解为任务成功。采纳输入派发与业务核验分层，动作输出改为DISPATCHED/UNVERIFIED并升级受影响工具版本；明确本地SENSITIVE_UI拒绝与系统不可见过滤的证据边界。不以缺少业务核验触发UNKNOWN，不新增自动验证任务引擎或跨后端重放。

- 2026-10-13：Owner授权修正模型响应回填。一次工具响应的可见文字随原调用序列保存在同一TOOL_CALLS记录中（首项assistantText为响应元数据，不是调用参数）；工具前进度另存为TOOL_PROGRESS显示投影，模型历史及模型正文容量不重复消费该投影。原model-call关闭与两记录发布仍在同一事务，UI顺序/调用身份/失败、取消和UNKNOWN结算不变；没有实际调用的普通最终文字仍为TEXT，不从相邻记录猜测关联，也不根据操作承诺自动续跑或补做副作用。已有未关联记录按原事实读取，不补写关联或迁移。接受协议对应的逻辑消息完整性方向；模型完成率及其他服务需实际验证，不由此关闭历史失败。

- 2026-10-11：HXA-274已实现同源原因/保存加载/请求资格投影与数据化恢复目标，删除服务持有页面导航回调；主机、API36和Qwen有界证据见[274记录](../../evidence/development/hxa274-plugin-readiness-2026-10-11.md)。不改变原Room准入、权限或重试身份；275及后续增量仍独立验收。

- 2026-10-11：所有者要求将系统分层分析、优化建议与原HXA/ADR对齐。保留单一 Core Loop、Engine 生命周期和原 Dispatcher；HXA-274 承接恢复目标数据化与当前页面导航，HXA-277 承接四类 owner 的原生资源接线。复用 HXA-220/223/234/257/258 已交付边界，完整 Turn 宿主提取需实际消费者，不另建重构任务或兼容层。本次为文档决定，未实施或验证增量。

- 2026-10-10：HXA-258把会话元数据、工作区绑定审计及模型默认/运行配置的原子写入收敛到SessionCatalog，共用原Room、clock、ID、SessionRunControlStore和工作区恢复对象。原用户动作排序、turnGate/submissionGate、输入身份、模型可选性和Dispatcher重验仍归应用调用者；协作者不授予权限、不改变live snapshot、不新增状态队列。Room事务失败不能被当作外部文件副作用回滚或成功回执；具体实现和验证以任务证据为准。

- 2026-10-10：系统维护审查将会话目录检索、composer暂存输入及任务读投影迁入各自应用状态owner；历史页消费窄目录接口和用户动作回调。原ChatDraftStore、SessionActionQueue、附件准入锁和执行协调身份只保留一份；目录Job仅用于可取消只读扫描，不能代表Turn执行。旧扫描即使不合作取消，也须在发布边界核对取消状态。附件恢复按当前会话核对并复制快照，旧接收回执只消费对应ID、不丢新附件。Dashboard复用原turnGate/Job动作和Room查询，不能从展示状态准入、重放或结算执行。见HXA-257；此决定不宣布设备或性能通过。

- 2026-10-05：所有者要求发送方式作为会话级持久默认值，独立于单条草稿与待发送消息，空闲时也可选择。设置变化不重写已有队列；单项立即发送、修改、删除仍在队列消息上操作。每次新发送重新冻结当时目标，已接收输入不自动改绑。

- 2026-10-04：所有者要求可见消息队列与单项立即发送。复用 Queue/Steer 及安全衔接点，不中断工具、不新增第二执行器；当前会话入口合为单击直达，投递事实由持久输入变化驱动。
- 2026-10-01：所有者授权 HXA-234 的 R2-A 等价迁移。实际 Loop、执行/消息端口与领域值进入纯 Core；终态增加 session/call/phase/step 的前置校验，修复新 ModelCall 与持久步骤发布错位。继续同一 Engine/Room 事务，主机与设备验收分别记账。
- 2026-09-30：真实服务回归发现未建立 Turn 的输入重验证失败；修复异步模式/预算修改与发送之间的顺序缺口。增加统一动作顺序和即时发送反例，保持原 Turn admission owner、持久化及授权边界。
- 2026-09-30：HXA-232 补齐持久去重的只读核查、原 Goal 预算绑定、队列有界重验证/FAILED 终态和可见恢复通知。自动结束不改写未知 effect，不要求人工核查后才能结束；原事实 review 接口仅作可选操作。主机证据与设备验收分开记录。

- 2026-09-30：所有者授权结构化反问。`ask_user` 是会话元数据操作，立即返回 pending；选择项与自定义回答经用户点击后走正常输入准入，持久身份用于去重。问题可跳过，不替代工具审批、不授予能力。必要偏好/目标澄清与技术排障分开：技术恢复仍由 Harness/模型负责。问题待答时允许不依赖答案的工作，不推断用户同意。

- 2026-09-29：所有者授权 HXA-232 自主恢复；明确 Harness/模型职责与仅授权审批需要人工的目标。首批空响应网络重试、局部额度续跑及无进展收尾不代表 UNKNOWN/进程重开恢复全部完成。

- **2026-09-29（追加清理）**：所有者明确要求移除无用草稿表，撤销上一切片为已有安装临时保留 `composer_drafts` 结构的决定；新库 baseline 不包含该表，输入缓存完全使用无 Room 注解的数据类型。仅删除已证实废弃的结构，不将名字含 draft 的活跃权限数据当聊天缓存删除。

- **2026-09-29**：按所有者反馈取消草稿保存状态UI与发送前保存门槛；采用按会话静默文件缓存和当前输入覆盖语义。正式发送回执、附件/出网授权与执行事实保持不变。

- **2026-09-27**：HXA-229 冻结 per-call model intent presentation contract，统一 strip/history/persistence 边界；Harness 的执行、审批与副作用事实所有权不变。
- **2026-10-01**：按所有者要求默认完整折叠工具详情，取消收起态的 intent 和结果预览；保留状态及待审批入口，不改变执行契约。

- **2026-09-22**：建立 batch-aware Turn coordination、确定性 ToolCall 顺序和 durable settlement（原 ADR-AGENT-001）。
- **2026-09-22**：统一普通发送 Queue、显式 Steer、统一 Stop 与 Goal 输入交付（当时单独记录为 Agent 008，现并入本文件）。
- **2026-09-22**：接受最新用户消息会话内修订重发；更早编辑使用 fork（当时单独记录为 Agent 009，现并入本文件）。
- **2026-09-25**：clean-slate Engine 复审后接受 TurnEngine single durable owner、NEEDS_REVIEW、人工 effect review、batch-aware recovery、runtime snapshot 与 ExecutionOwnership 边界（当时单独记录为 Agent 012，现并入本文件）。
- **2026-09-25**：HXA-220 实施中进一步收敛 v30 `turn_runtime_records`、DurableSessionGate、Engine-owned cancel/park/terminal/recovery。
- **2026-09-25**：结合 Codex/Claude/OpenCode/DeepSeek Harness 与移动端竞品复核，**废止 same-Turn/same-GoalRun crash resume 方向**；采用 old Turn execution-terminal + successor-Turn continuation + RecoverySummary。effect review、execution-start boundary、request idempotency 和 ExecutionOwnership 保留。
- **2026-09-26**：项目尚未正式上线，R1-F 采用 clean-slate cutover：当前 `turn_runtime_records` 删除 same-Turn review receipt/old ModelCall identity；Turn 级 review 命令幂等独立到 immutable `turn_review_receipts`，逐 ToolCall effect truth 仍在 `tool_call_reviews`，不保留 `RESUMED/ABANDONED` production compatibility。
- **2026-09-26**：E1-B4/B5/E2/E3 收敛完成：Engine-owned driver/observation 接管 AgentLoop 与 live Turn ownership；删除 `AgentTurnHost`、Chat-owned `TurnLiveFrames`、legacy serial Turn reducer；Turn-level `WAITING_APPROVAL` 删除，审批等待仅是 ToolCall durable fact。

- 2026-11-01：Owner 授权参考 Mika 自动化优化。set_text/scroll 的可选观察在持续变化或源快照截断时保留最后一次成功、未暂停的有界快照，标记 UNSETTLED，允许模型读取其新 token；不再丢弃已取得的观察。调用取消、原 deadline 到期、拒绝或缺少快照仍不发布节点。短窗、派发事实 UNVERIFIED、授权路径、token 执行时核验及模型决策职责不变，不自动重试或推断业务成功。来源与差距见 [Mobile Use 调研](../../research/topics/mobile-use-device-readiness-and-reliability-2026-09-29.md#mika-automation-review-2026-11-01)。内部版本不变。


## Alternatives considered

- 用 generic FAILED/INTERNAL 表示 UNKNOWN：会允许错误 retry，并丢失 effect uncertainty，拒绝。
- process death 后自动 replay RUNNING ToolCall：外部 effect 可能已发生，拒绝。
- PENDING 也视为 UNKNOWN：execution-start hook 已证明 executor 尚未进入，确定性取消。
- review 后把原 ToolCall 改成 COMPLETED/FAILED：会篡改 executor fact，拒绝。
- **same-Turn rehydrate / same-open-GoalRun resume**：曾实现并通过主机验证，但要求恢复旧 ModelCall、tool-round、budget checkpoint、review receipt 和 same-run 状态，复杂度高且与主流 Session-continuation Harness 不一致；现改为 successor Turn。
- process death 后完全丢弃历史、只靠模型自由猜：会丢失 effect uncertainty 和可审计事实，拒绝；采用 RecoverySummary。
- unresolved effect 阻塞整个 Session：过重；当前允许普通新任务按正常权限继续，自动核查只读，保留未知事实和不盲重放边界。
- 只靠 process-local Job map 做 admission：process death 后失真，拒绝。
- 用 audit JSON 作为执行事实源：audit 是诊断数据，不升级为生命周期 source of truth。
- 一次性把 ChatService 全部搬进 Engine：扩大耦合与迁移风险，采用 durable authority → live registry → driver/observation 分阶段收敛。
- 所有 ToolCall 强制串行：不能替代正确 identity/settlement/recovery，只损失安全读并发。
## Consequences

TurnEngine 仍是唯一 durable owner，UNKNOWN、取消、恢复、Queue、Goal 和 review 不再由不同入口各自解释；但恢复模型从“复活 old Turn”简化为“关闭 old attempt + 新 Turn 继续”。

`turn_runtime_records` 只保留 immutable execution config 与 live usage/audit checkpoint；same-Turn review receipt、next ModelCall rehydrate、old Turn budget restore 和 same-run Goal review 已从当前生产模型删除。Turn 级 review 命令幂等由独立 `turn_review_receipts` 承担，逐 ToolCall effect truth 由 `tool_call_reviews` 承担。新增成本是 successor/predecessor identity、RecoverySummary 和原未知效果的保真传递；这些事实比恢复旧 control state 更直接可解释。

ChatService 已不再作为 live AgentLoop driver：Job registry、cancel/timer、AgentLoop execution 与 per-Turn observation 均由 Engine-owned seam 管理；ChatService 只消费 settlement/observation 更新 UI、reminder 与 queue scheduling。后续不得重新引入第二套 live/durable owner。

## Verification

Engine 生命周期与 live driver 的交付分别追溯 HXA-220/223，Core 迁移追溯 HXA-234，当前范围与后续边界以 status 为准。恢复模型至少覆盖：

- process death 下多 RUNNING、RUNNING+PENDING/AWAITING_APPROVAL；
- old Turn 只进入 NEEDS_REVIEW/INTERRUPTED/CANCELLED，不再转回 BUILDING_CONTEXT；
- review 不改写原 ToolCall/ToolResult，也不创建 old Turn 的下一 ModelCall；
- successor Turn 有 durable predecessor identity 和 bounded RecoverySummary；
- successor 使用新 runtime snapshot / Turn budget，Goal 累计 usage 不退款；
- unresolved effect 不全局阻断普通新任务；自动 inspection 仅只读，旧调用不自动重放；
- ACKNOWLEDGED_UNKNOWN 后重复危险 effect 不复用旧 approval/receipt；
- exact submit dedup、Queue/Steer、regenerate 原子性保持；
- timeout executor 未退出时 ownership 不释放；
- late observer / Activity recreate 从 Room 重建中断/Review/Successor 事实；
- 当前 schema 不再表达 old ModelCall review resume；历史 v30→v31 cutover 是既有交付记录，不作为新任务的旧库迁移要求。

HXA-274 追加无页面订阅、旧恢复目标失效、重复状态消费和 UI 重建场景；导航仅由当前用户动作触发，原页面回调入口删除。HXA-277 追加观察已结束/Turn 已结算但 executor 未退出、多个消费者共享、旧实例迟到回调和清理失败，分别断言调度、执行与引用事实。复用既有 fixture，每项结果只覆盖实际范围，不继承旧任务通过结论。

验证授权统一按[根 AGENTS.md](../../../AGENTS.md#verification-and-device-authorization)：本地项目模拟器有持续授权，真机须当前任务明确授权，外部服务按其独立范围处理；本任务未包含设备验收记 `not requested`，包含但未执行记 `pending`，均不等于通过。
## Reconsider when

如果 Provider/执行域提供真正可恢复的 server-side Turn identity、exactly-once effect ledger，或真实任务评估证明 successor Turn 明显劣于 same-Turn continuation，可重新评审恢复边界。跨设备/远端 worker 也需要重新评审 owner 和 recovery，但普通实现修复/内部类拆分不另建 Agent execution ADR。

## References

- [2026-10-11 分层复核与优化承接](../../research/modules/01-architecture-and-execution-engine.md#9-2026-10-11-分层复核与优化承接)
- [HXA-274：就绪与恢复投影](../../completion-records/HXA-274.md)、[HXA-277：原生资源](../../completion-records/HXA-277.md)
- [Agent 主题入口](README.md)
- [Goal 生命周期](../goal/001-lifecycle-and-completion.md)
- [Runtime 执行域](../runtime/001-execution-domains.md)
- [权限与审计](../permissions/README.md)
- [实施状态](../../development/status.md)
- [HXA-220 交付记录](../../completion-records/HXA-220.md)

- **2026-10-01（折叠标题调整）**：所有者要求折叠标题优先显示 intent，工具名仅在详情展示；无有效 intent 继续 ToolPurpose 回退，状态、耗时和待审批入口不受意图文本替代。

## Decision history — 2026-10-12：Turn 终态与真实资源退出独立

HXA-277 扩展原取消 fixture：Room 已结算 CANCELLED、等待 Future 已结束时，仍运行的 executor 保留原执行身份和资源引用；实际退出后另一消费者继续持有，最后引用才清理。没有新增状态机或取消协议，设备/主机范围见[277证据](../../evidence/development/hxa277-native-resource-lifetime-2026-10-12.md)。

### 2026-10-17：自动会话标题与首条输入

HXA-306 修复草稿缓存提前持久化占位标题造成的命名缺口。采用未命名事实与显示占位分离、输入受理事务内一次命名、手动标题优先；不新增模型请求或双重标题所有者。基于 Claude Code/OpenHands 的自动命名、非阻塞与回退方向，结合 Helix 任意 Provider 和原有受理持久边界，具体取舍见任务。

- 2026-10-21：Owner 明确浅业务编排与必要服务保障并重，采用上述单次业务执行、适配层有界技术恢复和准确交付事实；[本轮主机验收](../../development/result-log-closeout.md#history-technical-recovery-closeout)不替代设备或真实服务验收。

- 2026-10-21：Owner 授权结果/日志收尾。失败诊断复用 `tool_results` 与 ContentStore，保留未验证成功的区别；同会话受控补读不重执行。长输出投影与实际模型历史都保留原调用身份、副作用不确定性、关键失败和日志引用，日志视为不可信数据。实现与验收边界见[结果日志收尾](../../development/result-log-closeout.md)。

- **2026-10-22**：Owner 要求用户消息仅编辑/复制，编辑不建分支、不自动重发。采用独立手动编辑命令与保留式正文证据，旧回复标记与派生摘要失效不改变原执行事实；UI/功能分层沿用现有应用服务，不新增引擎或存储框架。

### 2026-10-24：完整生命周期与持久适配分开

所有者授权不兼容旧内部接口和按职责重组目录。TurnEngine/driver/live owner、停止命令与 deadline/观察契约进入 `core:agent/runtime`；`turn` 定义闭合 lifecycle/round 命令。App infrastructure 以同一 Room 事务实现准入、停止、review、恢复和终态准备，插件或 UI 事实不能授予 scope。普通/Queue/inspection 使用同一 typed admission；删除 freshGuard/resolveGoal transaction callbacks 和旧 App engine/停止转发，不留双轨。

模型执行异常与持久结算异常分离，提交失败不能再次把同 checkpoint 改写为 FAILED 或重跑模型。已提交终态的收尾失败保留原终态，队列单独以 TURN_RELEASE_FAILED 停泊；UNKNOWN 不被补成成功或自动重放。Goal edit/Steer/inspection 的持久收尾留在 Room，typed receipt 仅通知本地交接与显示；取消仍先写事实再 signal，真实 executor 退出/物理容量规则不变。实施与验证边界见[生命周期证据](../../evidence/development/harness-stage1-lifecycle-2026-10-24.md)。

## Decision history — 2026-11-01：原任务脚本的工具 continuation

Owner 授权脚本调用统一工具后，API36 合成验收发现后台软额度为 1 时，脚本等待子工具而子工具等待父调用槽，导致超时。沿用同一 ToolScheduler：只有宿主已核验原 session/Turn/toolCall 和执行期桥的单项 continuation，才能在原父调用仍被调度器保留时使用同一硬容量内的子调用准入。后台/低内存/温控软额度控制新的根调用；父、子分别计入现有硬上限与 ExecutionOwnership，原父进程仍驻留，不能声称它已退出或释放槽位。不可重入引擎冲突仍阻塞，未找到原在途父调用时按普通额度处理，后台 Job 已结束提交调用不保留虚构父槽。模型参数不能指定 continuation 身份，不新增 Agent 循环或直接 Dispatcher 旁路。

排队取消用有界唤醒检查，以正常 Dispatcher/audit 结算已取消且未执行的调用，不等待所有占用槽退出；该取消事实在准入时固定，避免可变 signal 回退后无槽执行。没有 executor 开始的取消不消耗新的执行槽；已经执行的原槽和原引擎仍只在真实退出后释放。饱和嵌套不可无限悬挂，deadline/取消后不得迟到执行或自动重放；相关测试同时核验无关根调用未因子调用结算而提前获得父槽。

## Decision history — 2026-11-01：显式人机交接与停止事实

Owner 授权真实效果验收及使用闭环。接管仍通过原 Turn 的持久停止入口，Goal 接管保留暂停语义；用户决策以原 Turn 关联的审计元数据保存，不另建执行状态机。用户“处理好了，交回继续”是新的人类输入，经原会话提交、权限与调度准入创建新 Turn，重新观察当前状态，不复活旧 driver、节点或显示 token。原 Turn 未结算时不声称已交还；已有更新 Turn、重复点击或已消费决策不能从旧按钮继续。“我已全部完成”和“取消后续”分别保存明确用户决策，不调用模型或发起后续动作。交回准入失败/待确认不自动重放，沿用会话原确认入口或用户新输入。

停止事实摘要只投影持久工具结果及执行审计：已验证工具效果、已记录但未核验业务结果、已派发或证据不足的未知效果、明确未启动和已登记输出产物分开。取消或异常不是回滚，缺少执行审计时不猜测为未启动；工具 verified 不是业务完成证明。摘要不新增停止后的模型请求。后台显示释放不等于把目标应用移动到主屏，用户手动处理与后台执行目标明确区分，交回后的新 Turn 仍遵循用户当前显示选择。没有引入 OCR 或固定业务流程。

## Decision history — 2026-11-03：工具记录的折叠与常规状态文案

Owner 反馈会话工具逐条刷屏及重复核验提示。展示层允许同一 Turn 中相邻、已完成且无待核查观察的调用跨 ModelCall 批次折叠；可见消息、审批、运行、失败和未知状态仍保留边界。展开维持原调用顺序、身份和详情，搜索可定位组内调用；分组不参与执行或业务验收。常规完成用图标及按需详情表达，不给每条调用附加通用业务核验说明；具体未知效果、错误和恢复操作继续明确呈现。全局 UI 文案原则归根 AGENTS.md，不以本节要求给所有页面增加说明。

### Decision history — 2026-11-10：精确产物身份与正文分别核验

评测报告显示正文合并正确，但应用保留默认后缀，实际文件名与用户明确要求不符；这是语义终态判断缺口，不能据此归因为节点采集失败。通用 base 提示将用户明确给定的精确文件名／路径（包括明确无后缀）作为完成条件，分别核对保存后的身份、目的地与内容；文档标题不自动等同文件名，默认格式也不覆盖明确名称。Mobile Use 参考指南补充检查预填名称和分开的后缀控件、保存后读取实际全名／路径，以及纠正已知差异后复查的通用途径。

不加入特定应用、评测题或后缀的硬编码，不让宿主改写模型参数或替模型判业务成功；授权、Plan 只读、取消、未知效果与原结果持久化规则保持。模型无法观察完整身份或应用无法表达目标名称时应准确报告差异，而非把正文正确或保存回执升级为整体完成。提示装配回归覆盖所有模式及未暴露原生文件工具的场景；提示存在不证明模型行为改善，真实任务效果须由独立模型复测确认。

### 2026-11-10：成功手机观察循环只提示复核

设备观察、查找、输入、截图形成的长循环可能因请求延迟错过瞬态内容；不同令牌、截图或正常派发不证明业务进展，也不能由 Harness 判定业务失败。持久调用历史的有界窗口扩为 24 项，另外识别长度 1–6、连续三轮且含观察的成功 Mobile Use 工具序列。该判断只比较工具身份/版本的调用节奏，不声称参数、像素或语义内容相同；只产生 `REASSESS` 模型提示，不能停止 Turn、重放输入、授权或替代模型验收。提示要求判断具体新增证据，允许有进展的循环继续；未完成、未验证、review 或非手机调用打断此节奏。原精确失败/稳定结果的 WARN/STOP 判断及用户 steering 重置仍独立保留。此改动不实现通用语义任务判分。

### 2026-11-10：用户明确终答格式优先于默认呈现

内置 base 之前要求终答说明结果、引用与限制，但未明确区分默认呈现和用户指定的精确输出。改为：用户明确限定字面量、大小写、单位或结构时，终答只给该格式要求的内容，发送前核对并去掉未请求的 Markdown、前言、解释、引用和后续建议；未指定格式仍使用正常有帮助的回答。该例外只影响默认呈现，不覆盖事实、权限或更高优先级约束，不为了填满某种格式编造未知答案。

终答链继续保留模型生成的原始文本和执行事实，不新增正则截取、题目模板、宿主强制裁剪或伪造成功。提示组装回归覆盖各模式下必选 base 的指令可见性；Headless AgentLoop 回归覆盖流式字面量、数值/单位及普通 Markdown 的原样终答。这些测试证明提示可用与文本完整性，不等于真实模型已经遵循格式或原评测题通过；真实任务表现需独立复测。

### 2026-11-10：新增任务的范围与实体身份

真实任务复测暴露：正确录入后，模型把同名当作重复并删除新建对象；另一任务因应用默认扩展名与评测的精确文件名要求不同而失败，需区分原用户命名要求是否明确。任务指引因此将用户要求的结果作为停止点：新增不自动包括删除、覆盖、去重或整理；只有用户请求或完成已授权变更所必需的工作才在范围内。用户明确要求的删除/去重仍按其条件执行，不增加统一审批。名称相同不等于同一实体或相同内容；核验应沿实际创建/修改对象的身份与字段，而非只查标题。保存前对照完整名称（含独立扩展字段）、字段原值和单位，保存后核验同一对象；完成后不得附带会撤销结果的清理。

后续 Owner 明确要求区分产品缺陷和模型限制，不为评测反复堆规则。真实任务已把实际后缀与单位传给模型，模型仍保留默认后缀；因此撤回试加的强制“新文档名称无后缀即必须清空”解释及重复终答措辞，保留原有精确命名/格式指引。本轮只新增通用任务范围与实体身份提醒；保留真实模型失败结果，不能把提示加载或部分字段正确算作整项成功。

严格终答仍沿现有流式与取消链。当前通用 ModelRequest 无结构化输出契约，能力探测的 jsonSchemaOutput=false 表示未验证，而非服务必定不支持；不能把单个服务接受 JSON object 视为所有模型支持 JSON Schema，也不能从自然语言自动猜一个 schema 后强制丢弃普通解释。只读实验中的有思考复核比无思考更准确，但短上下文成功不足以新增生产终答审查阶段。此次不改 Provider 参数或用户思考设置，不引入静默重写/截取、失败自动重放或无工具二次终答。真实模型任务与独立状态验证另记有界结果，提示被加载不等于行为问题已解决。

### 2026-11-10：明确字段值与单位的保真核验

完成要求扩展到用户明确给出的字段值：保留单位、限定词与格式，不主动简化为裸数字或用应用默认值覆盖。界面把数值与单位分开时分别填入并核对组合后的含义；按足够的当前证据逐项核对用户指定的重要字段，标题正确不能代表其他字段正确。无法表示或仍未验证的要求应如实报告；在授权范围内纠正已知差异。不添加应用/评测题专用分支，也不要求对每个字段无条件重复工具调用。该行为提示的可见性有跨模式回归，实际模型字段填写能力仍以独立任务复测为准。

后续讨论核实后缀来源并区分命名语义：独立 Extension 字段和预填值来自目标应用；Helix set_text 不自动追加后缀。只要求“新建名为 X 的笔记”不足以直接认定用户要求无后缀文件名，因此原评测失败不能单独证明模型违反用户要求。保留原任务、原 oracle 与失败证据；独立精确身份测试应明确“完整文件名 X、无扩展名”，不通过生产提示强制剥离所有应用默认后缀。

### Decision history — 2026-11-12：受控创建与持久幂等回执

HXA-295 C1 将创建授权独立于目标读历史和改元数据授权，默认关闭；明确用户动作按来源会话保存可撤销许可。`session_create` 只建立空身份/默认状态，不开始工作，不继承来源 Provider、项目、权限或运行句柄；创建目标并不隐含读取、管理或投递授权。原活动调用、许可和取消/期限在 Room 事务内复核，SessionCatalog 创建与持久 requestKey 回执同事务；同 key 同规范化标题返回首次 receipt，冲突拒绝，目标删除不触发重建。此决定不代替 C2/C3 的来源和投递授权设计。

采用的一手依据：OpenAI Agents SDK 明确 [session ID 不提供认证或历史访问授权](https://openai.github.io/openai-agents-python/sessions/#sqlite-storage-trust-boundary)，[handoff 可用性不能代替参数授权](https://openai.github.io/openai-agents-python/handoffs/)；Claude SDK 区分 [resume 与独立 fork 身份](https://code.claude.com/docs/en/agent-sdk/sessions)；LangGraph 明确 [恢复时副作用可能重复，需持久幂等](https://docs.langchain.com/oss/python/langgraph/fault-tolerance)。采用宿主控制、显式目标和持久回执，不引入这些框架、不复制其代码，也不把完整历史 handoff 或“继续最近会话”作为本机跨会话模型授权。

### Decision history — 2026-11-12：投递后使用目标会话权限

Owner 明确决定：获准投递的委托指令进入目标后，按目标会话当前权限执行，不附加来源权限交集，也不因此收紧目标已有任务。投递许可只决定哪些来源能向哪些目标发送任务方向；模型来源须保留，不能伪装用户批准待审批操作、变更权限或生成直接用户意图。Queue 建立独立新 Turn；Steer 只进入明确匹配的活动 Turn，不能静默改为 Queue。撤销投递许可阻止新请求和尚未原子追加到上下文的待投递输入；已进入上下文的内容不能撤回，撤销不自动停止目标运行，目标现有 Stop 和权限设置继续有效。

该选择有主流实践支持而非统一行业规则：Claude [恢复子 Agent 文档](https://code.claude.com/docs/en/sub-agents#resume-subagents) 明确 agent 的任务方向按接收者自身权限执行，但不能替代用户审批或改权限配置。其父子权限模式继承属于独立机制，不等同任意跨会话授权。OpenAI handoff 使用接收 agent 的配置，宿主仍须授权具体输入；Codex [steer](https://learn.chatgpt.com/docs/app-server#steer-an-active-turn) 保留目标 Turn 的运行配置且要求 expectedTurnId。此决定替换此前 HXA-295 的委托权限交集要求，不削弱宿主安全边界或用户确认要求。

### Decision history — 2026-11-12：Goal 续跑事实与工具结算事务端口

局部收敛应用层对存储实现的依赖，不做全仓分层迁移。`GoalContinuationDriver` 仅保留可撤销的进程内 activation/handoff，依赖 `GoalContinuationFactsReader` 的领域快照；Room adapter 在一个读事务内组合轮次、前驱 Turn/Run、待处理编辑及未结调用。生成续跑命令使用同一快照，实际 admission 仍在原事务内重新校验；读到持久事实不恢复授权，也不把重启当作自动续跑许可。

工具结算按完整命令交给 Room adapter：调用终态、结果和 Goal 预算同事务；前置拒绝的调用、结果、审计和预算也同事务。应用层只映射结果并在提交后发布可丢弃的展示事件，不暴露通用 transaction callback、不把预算拆成独立提交。不改变 UNKNOWN、取消容量、原调用身份、重复结算和恢复语义；文件内容写入依然不受数据库回滚保护，失败只可能留下无引用内容，不能宣称外部副作用已回滚。

一手参考：[OpenAI Agents SDK sessions](https://openai.github.io/openai-agents-python/sessions/) 将会话持久化抽象与具体存储分离；[LangGraph persistence](https://docs.langchain.com/oss/python/langgraph/persistence) 区分持久检查点与进程内存。这里仅采用显式事实/命令边界，继续使用现有 Room 事务，不引入框架、恢复执行器或新存储。上述参考不证明本机原子性，仍以实际 Room 故障注入和恢复测试验证。

该纵切验证：2026-11-12 最终 `scripts/check-all.sh --debug` 通过，新增 Goal 快照/撤销与工具命令/展示顺序 JVM 测试两渠道各 8 项通过。Developer 在 Helix_API_36（API36/arm64-v8a）实际运行 42 项通过：工具结算恢复 11、Goal 续跑 9、轮次 4、停止 8、Run 协调 10；包含结果/验证位/状态/预算四阶段失败和前置拒绝审计/预算失败回滚，重试、数据库重开及不重放。日常模拟器已覆盖安装成功构建的候选，主/测试 APK 安装字节均一致；未卸载、清数据或使用真机。本片不声称迁完 GoalRunCoordinator、轮次查询或时间租约底层事务，也不替代真实模型、Release 或全设备矩阵验收。

### Decision history — 2026-11-12：Goal 原子命令与工具网关持久边界

继续完成上一片留下的 Goal 协调与工具网关直接存储依赖。Goal 创建、启动、恢复、轮次和解除阻塞的消费者实际都位于持久或组合边界，因此完整命令归 `infrastructure/agent`，不保留只转发的 application facade，也不为目录对称创建无消费者接口。`RoomGoalRunCommands.create` 自身保证 Goal 与审计原子提交，并可加入 plan EXECUTING 或 Turn admission 的外层 Room 事务；不再暴露要求调用者自行保证事务的 `saveReadyGoal`。恢复启动也进入同一个事务，原 Run 的未知预算结算、新 Run、Goal 状态及 Turn 创建不能在失败时部分落盘。

`ApplicationToolGateway` 仍承担真实应用编排，通过 `ToolGatewayStore` 获取最小 Turn/Call 事实并提交持久命令，通过已有 `ToolSettlementStore` 结算；仅组合根构造 Room 适配。批次身份、原脚本父调用、审批状态和有界循环历史由适配器读写；工具执行、审批等待及展示不在数据库事务中运行。循环检测使用同一持久快照中的调用、结果、重置边界与可信 dispatcher 观察，不把 UI 摘要或任意审计内容当作授权。

预算预留继续先于参数/策略拒绝：拒绝尝试仍计入 Goal 工具预算，准备中断后的未结预留交给现有恢复处理，不因抽象端口而退款未知效果。工具结果/调用终态/预算与前置拒绝的审计仍保持原完整结算事务。没有新增数据库、通用事务框架、兼容转发入口或执行域；源码护栏同时禁止 application agent/tools 通过 import 或全限定名重新依赖 storage/infrastructure。

本片最终验收：完整 `scripts/check-all.sh --debug` 通过，399 项脚本测试、6,791 项 JVM 测试零失败，其中 10 项既有可选外部服务/本地样本跳过。新增 6 项 Goal 事务和 3 项工具存储测试；Developer 在 Helix_API_36 实际运行 77 项通过（Goal 36、提交 11、工具/恢复 30）。初次设备运行的新增恢复夹具错误地构造 PAUSED+PENDING，已改用真实 TurnRecovery 顺序，并补独立 inspection start 的失败回滚测试；未降低生产校验或删除断言。最终主机与设备期间源输入一致，主/测试 APK 保数据覆盖安装且字节一致。没有新 Release/R8、真机、真实模型或第三方服务验收，未提交、推送或发布。

### Decision history — 2026-11-13：工具详情去重与可读内容

Owner 要求聊天不显示 Call ID、snapshotHash 等内部字段，也不在展开后重复常驻标题的 intent 和工具名称。工具参数与结果使用只读展示投影：仅按已注册 Skill／Mobile Use 的结构路径隐藏定位标识，不对正文、代码、错误或第三方业务字段做关键词删除。底层调用、模型历史、结果内容和审计保留原值，设置中的显式技术诊断仍可检查原始脱敏字段。

展开提供一次可读预览，取消每条工具固定的重复“检查参数与结果”入口；只有预览实际溢出时提供单个“查看完整内容”，复制沿用该可读内容。截断 JSON 不作为原始前缀回退展示；完整内容读取失败明确显示不可用并允许重试，保持已有业务摘要、具体错误、审批及未知效果边界。工具箭头统一为收起向右、展开向下，重复点击与恢复不派发工具。


## Decision history — 2026-11-16：移除停止事实摘要展示

用户点击停止后不再生成额外的 UI 停止事实投影或展示摘要卡片，删除对应组件和文案。停止命令、持久结算、取消清理以及具体错误、未知结果和恢复操作保持不变；停止不是回滚。人工交接后的显式继续仍按需读取内部效果事实，防止盲目重放，不把这些事实另做会话摘要，也不追加模型总结请求。回归覆盖停止后的终态、没有摘要展示，以及同会话后续新 Turn 能完成。

## Decision history — 2026-11-23：队列保留受理配置与等待原因

运行中的 Provider 可以编辑。队列投递和恢复使用同一组配置、Skill、引用与附件检查。已知条件变化留给用户处理；Room 按原会话、输入和 revision 更新停泊原因。该更新和恢复交付共享 Stop 闸门，保留原输入的单次恢复额度。领取记录绑定复验 revision；进程在领取后退出可重做同 revision 的只读复验。恢复为 PENDING 与恢复交付记录同事务写入，之后再次停泊才耗尽自动继续机会。并发复验仅一次能更新原 revision。

## Decision history — 2026-11-25：普通聊天的停止确认

用户停止普通聊天时，Helix 通过原 Turn 的停止命令取消在途模型传输，停止派发本轮尚未启动的工具，并在原调用的终态事务中保存已接收的可见回复正文。原 Turn 持久化为 `CANCELLED` 后即可向用户确认本轮已停止，用户可以在同一会话发送新消息。已执行的工具保留原结果，在途效果沿原调用对账，执行容量在执行器退出后释放。

普通聊天的停止验收不要求上游确认推理结束。订阅 Runtime 按原 Job 记录本机执行退出；只有服务提供显式取消能力并返回可核验的结果时，才能另行报告上游任务已取消。参考 [Codex App Server](https://developers.openai.com/codex/app-server/) 的 `turn/interrupt`、`turn/completed` 与 [Claude Code 交互模式](https://code.claude.com/docs/en/interactive-mode#keyboard-shortcuts)的 Esc 中断语义。

## Decision history — 2026-11-27：反问提交当前答案

`ask_user` 单选与多选均支持改填自定义回答。输入有效正文会清除选项；点选选项会清除自定义正文。提交时按题目顺序发送所有仍选中的标签，或发送用户填写的正文，避免旧输入覆盖最后的选择。沿用普通用户输入的持久化与投递路径。该交互依据 Claude Agent SDK 官方示例的选项或自由文本回答方式。[Handle approvals and user input](https://code.claude.com/docs/en/agent-sdk/user-input#support-free-text-input)

## Decision history — 2026-11-28：命令说明与调用标题

OpenCode 的 Bash 块以说明为标题并显示实际命令，紧凑视图可直接展示命令。Gemini CLI Shell 的可选说明附在命令与目录之后，确认界面使用实际命令。Codex 的执行记录按命令和运行事件展示动作及状态。Helix 的手机时间线沿用单标题与展开详情：仅命令启动入口接受可选说明；普通工具用实际目标生成标题，命令缺省时也能辨认操作。说明随工具字段提供。[OpenCode TUI](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/cli/cmd/tui/routes/session/index.tsx) · [Gemini CLI Shell](https://github.com/google-gemini/gemini-cli/blob/v0.24.0/packages/core/src/tools/shell.ts) · [Codex 命令渲染](https://github.com/openai/codex/blob/rust-v0.80.0/codex-rs/tui/src/exec_cell/render.rs)

## Decision history — 2026-11-29：观察会话的待答问题

[DeepSeek Harness 问题投影](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/interaction/user-questions/src/projection.ts#L235-L326) 按调用身份将会话事件折叠为待答和已结算的问题；不依赖界面当前显示哪些工具行。[OpenCode 的问题服务](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/question/index.ts#L105-L169) 也按请求 ID 列出、答复和拒绝待答问题，但其内存表不作为 Android 进程恢复的依据。Helix 的对应事实是 Room 中未被替换的问题/忽略记录、原 `ask_user` 调用成功和最新答复投递状态。服务直接观察这些事实；退出再进入或切换会话不会依赖发送状态或时间线窗口重新发现问题。已撤回或失败的答复以新尝试身份可重答，已受理或暂停投递不重复提问。展示和忽略均不代表回答或授权。

## Decision history — 2026-11-29：收起选择题后继续回答

同一会话在主页面与浮动聊天窗口共用待答入口。按返回键、点弹窗外部或选择稍后回答只收起面板；待答问题继续由 Room 提供，用户可从聊天界面点开再答。显式“跳过”才写入该题的忽略记录；“发送回答”沿用普通消息投递。收起不构成答案，不改变原轮次的权限或排队规则。按请求标识区分展示、提交和拒绝的参考见上节。

API 36 Developer Debug 验收中，普通悬浮窗和仅开启无障碍的浮窗均可按一次返回键收起题目，留在原会话。测试核对 Room 中题目仍待答，重开后选项仍在，发送后回环模型收到中文答案。多题用例还验证了第二道题点“稍后”后可跨主页面和浮窗继续编辑，同名问题的草稿按会话隔离。[浮窗端到端测试](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/eval/FloatingChatJourneyDeviceTest.kt) · [多题与跨宿主测试](../../../app/src/androidTest/kotlin/com/hilex/app/chat/PendingQuestionHostsDeviceTest.kt)

## Decision history — 2026-12-01：主动再次提交与请求重投

用户再次发送相同内容时创建新的请求身份，沿正常授权路径执行。同一请求重投时读取原回执。会话修订和保存编辑沿用 Room 的执行准入查询：历史 `NEEDS_REVIEW` 保留待核查结果，用户可以继续编辑和提交；`CANCELLING` 仍占用会话。保存编辑本身不启动执行。Codex app-server 为每次 `turn/start` 返回 Turn 身份，按 Turn 身份中断并通知完成；Helix 的本地准入和未知结果由 Room 记录。[Codex app-server 0.104.0](https://github.com/openai/codex/blob/rust-v0.104.0/codex-rs/app-server/README.md)

Developer Debug 专用 Room 夹具在 API 29 和 API 36 各通过 5 项会话持久化边界测试，包含执行取消期间拒绝修订、停泊后允许修订和保存、保留原核查状态以及保存不触发提交。

## Decision history — 2026-12-01：旧草稿准备期间新建会话

用户点击新建时，若原草稿正在持久化，保留这次点击，待写入完成后打开新草稿。等待期间如果用户已切换目的地，旧点击随原导航失效。旧会话的外发确认限定于原会话和请求身份；切换到新草稿后，迟到的确认和回执不能发送或清除新草稿。新会话仍可发送与旧会话相同的内容。显式新建从当前草稿或已打开会话的 Room 记录继承模型，读取后复核导航身份。会话目录异步刷新时也能保留原选择。

API 29 Consumer Debug 三项聊天设备测试通过，覆盖旧附件确认失效、新草稿首轮发送、取消 Goal 确认后普通发送，以及流式取消后重发。向本地测试端点重投同一请求后，新会话仅一个 Turn、端点仅一次调用，旧会话没有新增 Turn。

## Decision history — 2026-11-29：工具卡随会话消息分页

打开会话读取最近 100 条有效消息。加载更早消息扩大窗口，定位搜索命中固定窗口上界，回到最新时收起历史。模型调用按原工具请求消息的位置和批内序号显示；一页可包含超过 200 次调用。没有模型消息绑定的回调随所属 Turn 的可见消息显示。最新页也保留无消息的直接调用及未结算控件。已替换 Turn 从查询中排除。实时卡片以 Turn 和调用 ID 合并，查看结果使用持久调用行主键。

OpenCode v1.2.0 分批读取会话消息，再使用该批消息 ID 一次取齐部件，TUI 按消息 ID 取出部件渲染工具。Helix 沿用按消息取全的行为，窗口大小与审批、恢复的可达性由本地 Room 契约决定。[OpenCode 消息读取](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/session/message-v2.ts#L716-L765) · [OpenCode 会话渲染](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/cli/cmd/tui/routes/session/index.tsx#L1070-L1090)

## Decision history — 2026-12-02：当前内部格式边界

当前工具调用写入端将空白输入规范化后保存业务参数。严格模型历史读取拒绝已存为空白的参数；停泊恢复要求原本地身份，时间线也仅用已存 localId 定位工具。缺失位置只影响相应展示项。

## Decision history — 2026-12-04：自动核查与用户输入、工具历史分开投影

自动核查提示来自宿主，只有本次核查需要读取。主聊天显示实际用户提交与可见答复，普通后续请求排除过去的内部核查指令。按持久恢复身份识别指令可保留用户自己输入的同文消息。原始执行和恢复记录继续用于审计。中断后组装后续请求时，工具消息必须与原调用配对，缺少回包不能推断业务成功或重新执行。日常 API 36 的原会话曾在工具请求后直接接入核查提示；服务端以 HTTP 400 拒绝了消息角色。

Codex 将用户消息与中断事件分别建模，并在构造模型历史时规范化工具调用和结果。其恢复路径可在请求投影中补 `aborted` 回包、移除孤立结果。Helix 依赖原执行的持久回执判定效果；请求格式修复不能替代这些回执。[Codex 事件类型](https://github.com/openai/codex/blob/b44f6e7ba9399162c5fd7d35c5d9d642cc1f1e19/codex-rs/protocol/src/protocol.rs#L1597-L1736) · [Codex 请求规范化](https://github.com/openai/codex/blob/b44f6e7ba9399162c5fd7d35c5d9d642cc1f1e19/codex-rs/core/src/context_manager/normalize.rs#L58-L171)

Claude Agent SDK 的 `UserMessage.origin` 明确区分注入事件和重放的用户消息，系统消息另有类型。这个来源字段说明模型侧角色本身不足以判断谁输入了内容。Helix 可利用持久核查身份与首条消息来源做同层判断。SDK 类型定义没有规定桌面端的具体气泡样式。[Claude Agent SDK 消息来源](https://github.com/anthropics/claude-agent-sdk-python/blob/42ade7e266dc906680383330d0b84c898f0e9e6b/src/claude_agent_sdk/types.py#L1424-L1474)

API 36 Developer Debug 已在日常模拟器的原故障会话覆盖复测。旧版中可见的英文核查气泡在新版消失，原用户提问与中断状态仍可见。通过聊天界面发送唯一校验词后，内置模型返回相同文字并显示在界面；本轮完成且工具调用为零。请求清单排除了两条内部核查消息，保留了包括本轮在内的五条真实用户提交。隔离 API 36 的重新打开会话回归也通过。

## Decision history — 2026-12-03：空闲会话的普通发送

队列面板展示提交准入结束后仍待投递或需处理的输入。空闲发送时，输入落盘与交给新 Turn 之间的短暂状态不属于用户可操作的队列；不等模型首字，也不设防闪延时。运行中确实排队的消息、停泊项及其原 revision 保持可见。[既有 Codex / Claude Code 交互调研](../../evidence/research-history/conversation-context-and-steering.md#4-codex-与-claude-code-的可借鉴机制)支持区分普通发送和运行中排队；读取准入结束后的 Room 状态是 Helix 的本地实现。

API 36 Developer Debug 回归 `SessionInputQueueDeviceTest.idleSubmissionIsNeverProjectedAsQueuedButBusySubmissionIs` 观察队列面板读取的同一数据源。空闲时发送的第一条消息直接进入新 Turn；回环模型收到请求、尚未回复时，第二条消息显示在队列中。观察期间的队列快照均未出现第一条消息。同一候选也通过了 `queueWaitsForFinalAnswerAndCreatesExactlyOneSuccessor` 和 `explicitStopParksTheOldQueueAndDoesNotDeliverItOnANewSend`，分别验证正常续发只创建一个后续 Turn，以及显式停止后新发送不会带出旧队列。

## Decision history — 2026-12-03：主聊天时间线按 Turn 收起已确认的执行过程

11 月 3 日的规则以可见消息为工具分组边界。Owner 描述了在 Claude Code 桌面端看到的正常执行过程：`Thinking` 和 `Reading` 在同一行原位刷新，展开后才看到过程。该行在 Owner 所用界面的原位刷新是直接观察，未记录当时版本；不能据此外推各版本的默认行为、并发计数或异常处理。Helix 据此将常规折叠提前到活跃 Turn，在手机上用一行更新阶段、动作及实际并发数，展开查看过程，搜索命中自动展开定位。审批、异常、未知效果、恢复操作及实时答复始终在行外；完成后可直接阅读最终答复。`RoomTurnRoundStore` 在一次事务中将工具响应所附可见文字写为 `TOOL_PROGRESS`，并把工具请求消息绑定到原 ModelCall；这是 Helix 可用于识别过程文字的本地依据。API 29 Standard 与 Developer Debug 的回环模型会话均已验证：经 Dispatcher 写入文件后，收起时可直接看到最终答复，展开后可见原始过程消息，产物预览可读取实际写入的内容。[Room 写入路径](../../../app/src/main/kotlin/com/hilex/app/infrastructure/agent/RoomTurnRoundStore.kt)

紧凑间距版本保留字号与点击区域。API 29、36 的 Standard 与 Developer 模拟器相关回归共通过 58/58。最终展开状态改用只读列表后，`scripts/check-all.sh --debug` 通过，API 29 Standard 的 `ConversationDisclosureDeviceTest` 复测同一次请求的执行中、完成收起、完成展开三态；日用 API 36 覆盖安装的 Developer APK 摘要与构建产物一致，主界面启动成功。最终候选未重跑四组全套，也未执行 Release 或真机验证。

- Codex TUI 的官方渲染快照显示运行中的 `Exploring` 和实际动作，探索记录可合并为 `Explored`，失败项仍带各自的退出码。最终答复快照中正文直接可见。这些快照分别证明当时的可见状态，不能据此推断 Codex 将任意中间文字、工具调用统一收进一个可点击的成功摘要。[运行中](https://github.com/openai/codex/blob/ec746e0366ab26dae37f3a24d46fc081238e4c05/codex-rs/tui/src/chatwidget/snapshots/codex_tui__chatwidget__tests__exploring_step1_start_ls.snap) · [混合结果](https://github.com/openai/codex/blob/ec746e0366ab26dae37f3a24d46fc081238e4c05/codex-rs/tui/src/chatwidget/tests/snapshots/codex_tui__chatwidget__tests__exec_flow__exploration_nonzero_exits_remain_visible_beside_successful_reads.snap) · [最终答复](https://github.com/openai/codex/blob/ec746e0366ab26dae37f3a24d46fc081238e4c05/codex-rs/tui/src/chatwidget/snapshots/codex_tui__chatwidget__tests__single_line_final_answer_hides_working_status.snap)
- Claude Code 全屏终端的 `/focus` 由用户开启，保留最近提示、一行工具摘要和最终答复。官方同时记录了权限提示可直接选择、折叠的工具调用与结果可点击展开、`Ctrl+O` 可查看详细执行记录。这些是各自视图的交互依据；文档没有说明 `/focus` 摘要本身可点击，或仅在 Turn 成功后自动启用。Helix 在活跃 Turn 默认收起普通过程，持续显示审批与效果未知项；成功结算后保留过程供回看。这些时机和边界由本机时间线决定。[全屏交互](https://code.claude.com/docs/en/fullscreen) · [交互快捷键](https://code.claude.com/docs/en/interactive-mode)

**运行时的动作说明从哪里来。** Codex 的模型指令要求在 `commentary` 中向用户说明当前工作；早期版本的 preamble 明确允许用一句话说明一组相关调用。这种文字可以表达“为什么查这个文件”。另一条路径直接读取 shell 命令参数：解析器识别读取、列目录、搜索等已知动作，TUI 按解析结果组合探索行，再随执行事件更新显示。`Exploring` 在命令开始时已可见，退出状态另行记录。模型指令证明特定模板要求这种沟通，TUI 源码证明命令行呈现；两者都不能保证每次调用都有前言，也不能证明桌面端默认使用同一布局。[模型指令模板](https://github.com/openai/codex/blob/ec746e0366ab26dae37f3a24d46fc081238e4c05/codex-rs/models-manager/models.json) · [历史 preamble 指令](https://github.com/openai/codex/blob/rust-v0.80.0/codex-rs/core/prompt_with_apply_patch_instructions.md#L31-L42) · [命令解析](https://github.com/openai/codex/blob/ec746e0366ab26dae37f3a24d46fc081238e4c05/codex-rs/shell-command/src/parse_command.rs) · [探索行分组](https://github.com/openai/codex/blob/ec746e0366ab26dae37f3a24d46fc081238e4c05/codex-rs/tui/src/exec_cell/model.rs#L254-L264)

Claude Code 的 Bash 调用允许模型在 `command` 之外给出可选的 `description`。终端文档确认默认转录视图为简短工具摘要，例如实际命令和输出行数；命令运行时可展开进度行查看输出。Agent SDK 另有 `tool_progress`，运行时可用工具身份和已用秒数发出心跳。心跳说明调用仍在进行，无法解释用户任务的目的。SDK 字段不能证明 CLI 或桌面端默认以 `description` 为标题、逐条展示心跳，也没有证据要求 Claude 每次调用前生成一段说明。[Bash 输入与工具进度事件](https://code.claude.com/docs/en/agent-sdk/typescript) · [终端默认摘要](https://code.claude.com/docs/en/settings-reference#verbose) · [终端实时输出](https://code.claude.com/docs/en/fullscreen)

Helix 的现有分工适合手机时间线：模型已给出的可见过程文字解释目的；`ToolPurpose` 用已知工具及实际目标生成动作标题（如读取某个文件）；`CommandTitle` 对命令启动优先采用经入口清理的说明，缺省时使用受限脚本首行，再回退本地化动作名。这个回退没有解析 shell 语义。原来的 `TurnProgressLabel` 只依据 Turn 状态和待审批标记展示阶段。现在单行在可定位到当前调用时采用其动作标题，并发时带实际运行数；点开可查看各调用和已确认的过程原文。模型未说明目的时保留已知动作和状态即可；无需另发模型请求为每次调用补写意图。审批继续展示实际请求，成功与否继续由执行记录给出。[ToolPurpose](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ToolPurpose.kt) · [CommandTitle](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/CommandTitle.kt) · [TurnProgressLabel](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/TurnProgressLabel.kt)

另以本机 Claude Desktop 7.37095.0 随包 Code 会话渲染资源 (`ion-dist.asar` 的 Bash 标题分支和 `TranscriptRenderer`) 核对普通前台单调用：可用说明优先；无说明时仍可从若干常见命令生成动作标题；都不可用时按状态回退为 `Running` / `Ran` 加命令摘要。特殊结果、失败、分组和后台执行另有分支。此项为版本化客户端观察，不证明远程加载版本。Helix 本次保留既有命令标题规则，不引入 shell 解析器或推测脚本效果。

## Decision history — 2026-12-04：中断后先由宿主核对，再决定是否调用模型

恢复会话不等于请求模型继续工作。[Claude Code 会话恢复](https://code.claude.com/docs/en/sessions)在恢复时提示未完成的后台任务，提示本身不启动模型轮次；[Cline v3.17.0](https://github.com/cline/cline/blob/v3.17.0/src/core/task/index.ts#L1006-L1033)先询问是否继续。[Gemini CLI 检查点](https://github.com/google-gemini/gemini-cli/blob/d2d10b90a3213704c77c31b58cbb5669cfdadecd/docs/cli/checkpointing.md)由用户显式恢复；这不表示 Android 可以回滚外部效果。[Codex 的请求历史规范化](https://github.com/openai/codex/blob/rust-v0.173.0/codex-rs/core/src/context_manager/normalize.rs#L61-L153)由宿主补齐缺失工具响应，是维护下一次请求格式的依据，不是效果回执，也不是自动启动核查模型的依据。

Helix 沿用 HXA-232 已接受的定向只读核查，不将它当作每次中断的默认后继。例如手机脚本超时，父调用待核查，子调用的回执写明「执行前取消」。这些事实宿主可直接读取；没有绑定到原执行的文件或界面对象，再问模型也无法确定手机上发生了什么。保留原调用及未知效果，在原任务下提示一次，不重放脚本。相反，若中断的文件移动或归档操作留下明确的目的路径，原模型请求的工具所有者与工作目录绑定仍可验证，且当前允许读取，则可按原快照与权限启动一次 Plan 核查。在原调用之后已有对同一目标的已验证观察时，不再为该目标核查。读到当前文件也不证明原操作成功。用户显式提交的新任务和已受理队列项仍分别按自己的身份与正常授权执行。

## Decision history — 2026-12-05：活跃过程行一次展开到工具调用

在活跃 Turn 中点击「正在等待模型回应」等过程行，按时间线顺序展示过程消息和每次工具调用。新增调用沿用当前展开状态。单个调用仍可展开查看参数和结果。成功结束后的历史分组和需立即处理的审批、异常沿用原有呈现。这个交互沿用上文记录的 Claude Code 运行中展开进度行查看执行过程的行为，减少手机上的一次重复点击。

## Decision history — 2026-12-06：原 Turn 拥有人工接管决策

人工接管的最近一次明确用户决策与记录时间保存在原 Turn（`humanHandoffState`、`humanHandoffAt`），不再从审计事件或可清理的诊断日志推断。`REQUESTED` 本身不授予执行：交回仍须属于当前会话的最新可见 Turn，且原 Turn 已终止或待复核；后续提交沿原有准入创建新 Turn。已提交、已完成、已取消、缺失或未知的决策不能交回。

删除会话时接管状态随原 Turn 删除；清理诊断日志不改变是否可以交回，删除会话也不隐式清理日志。可移植恢复不转移来源设备上尚待交回的 `REQUESTED` 决策。

## Decision history — 2026-12-07：Mobile Use 超时后的效果与核查

日常 API 36 实例的 `ui_snapshot` 和 `ui_click` 分别在 15.820 秒和 15.079 秒记录 `WATCHDOG_DEADLINE`，两份原始结果都要求复核。语义快照只读取当前界面，后续引用须使用新观察返回的节点；点击可能已经改变目标应用。新调用按本机执行器能证明的事实向模型和会话卡片报告结果。纯观察超时可以重新观察；动作派发或截图产物发布前能保证停止时，报告本次未发出；已经进入可能产生效果的步骤时，保留未知，先检查目标应用中的具体结果或已发布产物。普通等待条件未满足仍由 `ui_wait` 返回自己的观察结果。执行线程、原授权、历史记录及后继核查遵循上文既有规则。

OpenAI 与 Anthropic 的 computer-use 示例在输入动作之后把新的屏幕观察交给模型；Playwright 的动作可执行性检查可能在点击前超时。Helix 仅在能阻止迟到执行越过派发边界时承诺未发出。Android 界面动作回执无法证明消息已发送或记录已保存；已有授权和可识别目标允许时先读取业务事实，仅在后续动作依赖无法观察的结果时请用户核对。[OpenAI Computer use](https://developers.openai.com/api/docs/guides/tools-computer-use) · [Anthropic Computer use](https://platform.claude.com/docs/en/agents-and-tools/tool-use/computer-use-tool) · [Playwright actionability](https://playwright.dev/docs/actionability)

## Decision history — 2026-12-07：切换目标后重试后继请求

日常实例中，用户在点击结果未知后改为关闭应用。新请求因模型服务鉴权失败，显式重试仍以这条新指令为最后一条用户消息，却重新带入了先前中断任务的工具协议。模型随即复用了旧点击参数，宿主以 `STALE_TOKEN` 拒绝派发。重试应保留被重试请求对中断历史的可见范围，沿用其用户消息、按本次请求授权；对未知效果仍保留持久事实。模型按最新要求取舍未完成的操作及待办，用户仅要求继续时保留相容步骤，任务改向后需要操作应用时先观察当前界面。

OpenAI Model Spec 规定后来的同级指令在冲突处取代先前指令；含义相容的追问可沿用前文。Computer Use 指南要求根据当前屏幕选择下一步。Helix 用已记录的轮次关系复原历史范围，将自然语言的目标判断交给模型。[OpenAI Model Spec](https://model-spec.openai.com/2025-12-18.html#follow-all-applicable-instructions) · [OpenAI Computer use](https://developers.openai.com/api/docs/guides/tools-computer-use/)

## Decision history — 2026-12-10：从编辑点重新生成回复

用户报告编辑后仍沿用旧回复。原入口落实的是 10 月 22 日的仅保存正文决定。本次最初保留了仅保存选项，并增加显式重发，一次确认完成回退和新请求准入。[Open WebUI v0.6.18](https://github.com/open-webui/open-webui/blob/v0.6.18/src/lib/components/chat/Messages.svelte#L262-L303) 区分仅保存和修改后发送，后者从所选消息的父节点创建新用户输入并请求回复。它能携带编辑器传入的文件；Helix 的正文编辑器不充当附件与跨会话引用授权选择器。Codex 0.104.0 的终端允许选择更早的一条用户消息，把原输入带回编辑框，收到核心回退确认后才裁剪时间线。其 app-server 持久化被回退的轮次数，随后以 `turn/start` 接收输入并开始生成。[Claude Code 的 Restore conversation](https://code.claude.com/docs/en/checkpointing#rewind-and-summarize) 同样把所选原提示带回输入框供编辑重发，并明确保留当前代码。Helix 将确认放在手机编辑对话框内，不提供文件或设备状态回滚；使用 Room 中的执行身份保存原操作事实，继续使用 ContentStore 保存正文。[Codex 终端选择与回退](https://github.com/openai/codex/blob/rust-v0.104.0/codex-rs/tui/src/app_backtrack.rs#L185-L231) · [Codex app-server 回退与新请求](https://github.com/openai/codex/blob/rust-v0.104.0/codex-rs/app-server/README.md#L128-L129)

[OpenCode v1.2.0 的轮次组件](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/ui/src/components/session-turn.tsx#L294-L300) 从本轮助手消息取错误，并在[该轮内显示](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/ui/src/components/session-turn.tsx#L794-L798)。Helix 同样在出问题的轮次解释结果，而不是标记用户输入有错；Android 操作的执行回执和人工核查则仍由 Helix 原有的恢复服务处理。

工具卡的“已中断”说明原调用没有最终回执，并不承诺稍后续跑。“待复核”保留工具效果不确定的原记录；“部分操作结果待确认”是轮次级提示，只要还有未核查的原调用，即使重发替代了旧正文，仍可在原轮查询。“查询结果”重新读取持久事实，有原前台 PRoot 作业绑定时可只读检查原作业；没有新证据就保持未知。原“查看详情”只会再次显示同一轮文本或空结果，因此从会话通知移除，工具自身的详情和任务页结果入口不变。

保留两种提交方式时的候选通过 `scripts/check-all.sh --debug`。API 36 Developer Debug 模拟器逐方法通过 11 项，无跳过。从聊天界面编辑较早问题并重发后，回环服务只收到一次请求，消息顺序保留编辑点前的上下文，使用新问题并排除被替代的问答；新回复写入 Room 并出现在原会话。设备用例也覆盖提交失败的事务回滚、附件确认去重、旧轮次查询和明确重试。日用 Helix_API_36 已保数据覆盖安装，安装后的主 APK 与受验 APK 字节一致。[编辑界面用例](../../../app/src/androidTest/kotlin/com/hilex/app/ui/MessageEditFlowDeviceTest.kt) · [修订事务用例](../../../app/src/androidTest/kotlin/com/hilex/app/chat/MessageRevisionDeviceTest.kt)

同日，Owner 将编辑操作收敛为“修改并重新发送”和“取消”，移除“仅保存”。用户确认修改后即从编辑点取得新回复，取消则保留原问答。重发沿用上述 Codex 和 Claude Code 的交互先例；Open WebUI 的仅保存选项仍是竞品调研事实。

移除“仅保存”后，整仓 Debug 门禁通过。API 36 Developer Debug 的 11 项会话用例与 6 项隔离 Room 用例均通过，无跳过。界面用例验证编辑框不再提供保存，取消后原问答与输入草稿不变、没有模型请求，重发才替代旧问答并显示新回复。日用 Helix_API_36 已保数据覆盖安装，主 APK 与通过设备验收的候选字节一致。

## Decision history — 2026-12-10：活跃普通 Turn 的核查结算

只读观察有了答复时，用户仍需能从原任务查询效果未知的调用。Room 在终态提交时读取调用及其人工决定，原执行状态继续记录 `NEEDS_REVIEW`。同轮正常结束观察后，宿主结束本次自动核查，人工决定仍由原身份单独记录。后继恢复摘要在有限窗口中为较早的待核查调用保留位置。DeepSeek Harness 的崩溃恢复已有按原身份向模型提供未知结果并将旧轮关闭为 interrupted 的先例；活跃 Android Turn 的最终结算是本地选择。[对应情形与版本证据](../../research/topics/agent-turn-stop-behavior-2026-12-10.md)

## Decision history — 2026-12-10：前台服务停止范围与模型流边界

普通聊天只在需要 dataSync 传输的阶段占用前台服务。启动或提升被拒、系统超时和运行中服务丢失按上述范围请求停止；仅余审批等待的普通轮保留原审批；同批仍有工具执行时继续占用服务，已结算的兄弟调用先持久化，批次按原序回填。以系统原因停止时，Room 在取消事务内复核原 Turn 的传输资格，再决定是否通知执行器和审批。通知栏显式停止仍遵守用户停止契约。停止受理与执行器退出独立。模型流必须交付明确终态才可派发已收齐的工具参数；输出截断保留原文和原因，缺终态的 EOF 按协议错误收口。参见[逐层对照](../../research/topics/agent-turn-stop-behavior-2026-12-10.md)。

## Decision history — 2026-12-11：工具卡片中的调用与内容身份

普通工具标题优先显示用户能辨认的目标，如 URL、查询词和脚本名。展开、全文、复制和会话搜索共用按内置工具及字段路径生成的可读文本，保留正文、命令输出、错误、分页状态和显式请求的文件校验和。外部工具和文档可以拥有同名业务字段。知识与会话读取仍用内容修订校验原文，创建与委派仍使用请求键匹配回执，浏览器操作仍绑定原标签页和节点。日志游标绑定内容修订，用户看到是否还有下一页。原始脱敏诊断保留在诊断入口。

同层依据见 [Codex 调用匹配](https://github.com/openai/codex/blob/b4123b7b1db22a3c0a8b133a23c7b30a477d7b65/codex-rs/tui/src/exec_cell/model.rs#L58-L68)、[命令渲染](https://github.com/openai/codex/blob/b4123b7b1db22a3c0a8b133a23c7b30a477d7b65/codex-rs/tui/src/exec_cell/render.rs#L326-L405)、[Gemini CLI 调用与审批匹配](https://github.com/google-gemini/gemini-cli/blob/5eb56494ea8f3e624fa549033672bf097309cd9c/packages/cli/src/ui/components/messages/ToolGroupMessage.tsx#L101-L135)、[工具名称和描述](https://github.com/google-gemini/gemini-cli/blob/5eb56494ea8f3e624fa549033672bf097309cd9c/packages/cli/src/ui/components/messages/ToolMessage.tsx#L264-L276) 与 [Cline 命令与输出](https://github.com/cline/cline/blob/3698d2356c3488a7bf7617ac1ac1fe17ef409778/webview-ui/src/components/chat/ChatRow.tsx#L1089-L1103)。

## Decision history — 2026-12-11：同一步骤共用重试额度

可恢复的空流和正文中断按同一请求计数，错误类型或预览内容改变不会恢复额度。最终失败的残文只供展示，后续模型历史和摘要排除该行。[固定版本实现与设备验收场景](../../research/topics/agent-turn-stop-behavior-2026-12-10.md)
