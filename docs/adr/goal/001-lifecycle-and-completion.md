# ADR-GOAL-001: 目标生命周期、连续执行、预算与完成

Status: accepted
Date: 2026-09-22
HXA: HXA-013, HXA-102, HXA-177, HXA-178, HXA-208, HXA-216, HXA-232, HXA-303, HXA-309, HXA-314
Deciders: Project owner（当前有效决定；授权按需求合并重编，不新增功能接受范围）

## Context

移动端目标需要连续推进，同时允许用户抢占、系统中断和真实恢复。完成判断、持久状态、运行资格和预算必须各自有明确所有者。

## Decision

### 自动核查的用量归属

HXA-232 的恢复核查绑定原 Goal，不能通过未绑定 Turn 绕过累计账本。先保守结算旧 run 未结分配（包括时间 reservation，不视作执行器已退出），然后 `RecoveryInspection` 仅在原 Goal 非终态且原身份/恢复门禁允许时准入；普通 `Continued` 仍不能越过 BLOCKED。核查不因历史资源用量拒绝，保留只读权限和禁止递归核查；核查不计入 Goal 自动轮数。核查结束将未完成 Goal 如实结束为 FAILED，不将诊断回复当作完成证据。原外部执行所有权、未知副作用和原工具结果保留。

### 目标、运行与激活

Goal 是持久目标；Turn/run 是一次执行；激活是独立的进程内运行资格，不由持久状态自动恢复。用户以 Goal 模式发送或显式选择连续继续时激活同会话 Driver。普通 Chat/Act 不推断持续运行授权。

Driver 复用 AgentRuntime.submit 与现有 Turn/GoalRunCoordinator。每个 GoalRun/Turn 都是一次 execution attempt：前轮先持久结算，下一轮绑定激活标识和前轮 ID，准入时重验，重复通知不能重复启动。正常结束且仍有工作、自动轮数未用尽、无未决副作用时可以创建下一 Run。完成、阻塞、等待输入、取消、不可衔接异常、截断、容量不足或自动轮数耗尽时解除激活。显式停止先解除旧激活，再安全结算当前轮；普通 Queue/Steer 不解除激活、不暂停或取消当前轮。终局后同会话已就绪用户队列优先，普通用户后继结束再重验保留的 Goal 激活；不能因页面处于 Goal 模式创建第二个目标。切换会话本身不取消任务。具体交付与停止停泊按 [ADR-AGENT-001](../agent/001-turn-coordination.md)。

用户启动的连续任务通过有效前台服务路径衔接下一轮，Activity 退后台不解除激活。等待审批/输入不维持空转服务；系统拒绝、超时、进程死亡或强停后不自动恢复旧 Run。当前 GoalRun 随旧 Turn 结束为 interrupted/blocked outcome；正常任务恢复仍需新的运行准入并创建新 GoalRun/Turn，不恢复死亡前的激活。HXA-232 的有界只读 RecoveryInspection 使用下述独立准入，并非旧任务自动续跑。普通 Goal 的 WorkManager/checkpoint 只提醒，不自动调用模型；未知副作用不得重放。

### 定时 Agent 执行的准入与归属

Owner 2026-10-19 要求明确后续定时执行生命周期；以下为定时执行契约；HXA-314 已接入的 PLAN 只读首版与普通通知保持独立，实际验收查对应完成记录，不由设计接受推定。普通备忘/通知和 Goal checkpoint 都不能触发模型。调度时钟事件只唤醒核查，必须有用户明确创建/启用的执行规则，包含稳定 rule ID/revision、创建用户、动作内容、权限/工作目录/模型范围、固定时区与重复/错过策略、结果目标会话。来源文本、模型解析、远程消息和知识库材料不提供授权；自然语言解析必须先展示实际时间、时区、重复与动作并由用户确认规则。

每次发生用 `(ruleId, revision, scheduledInstant)` 持久去重，重复广播不创建第二次执行。准入冻结规则、触发身份、动作与目标会话快照，并按当前 schema → capability/policy → authorization → limits → audit 路径创建新 Turn/GoalRun。规则编辑/关闭只影响未来发生项；不重定向已运行调用。发生项的每个重试是新的 attempt ID，仍归原 occurrence、原授权和结果目标，重新检查权限；不复活死亡前的激活或让调度事件扩权。结果、日志和产物明确归触发规则、发生项、attempt 及该快照绑定的会话，不能投给当时碰巧前台的会话。

取消规则与取消当前执行是两个明确动作；取消执行沿原 turn/call 身份发停止请求，executor 实际退出后才释放物理槽位，外部效果不视作回滚。进程死亡、超时和发布/执行确认缺失记录 INTERRUPTED/UNKNOWN；未决发送、支付、文件或其他外部副作用先按 ADR-AGENT-001 审核事实，不自动重放。只读或已证实幂等动作也必须有具体重试策略和原授权，不能靠“定时”默认无限重试。错过项默认记录并跳过，无并发追赶风暴；需要补跑必须是用户明确规则或操作；旧结果保持原状态。通知与既有悬浮窗仅投影这些事实，不建立另一套执行状态机。

HXA-314 首版采用单独 `scheduled-agents.db` 规则/发生/attempt 账本与 WorkManager 近似唤醒，经现有 AgentRuntime 提交 PLAN 只读分析/检索 Turn，不启动连续 Goal 激活或任意 ACT 副作用。用户保存前核对会话、任务、日历、模型目标/发送范围和工具范围；会话当时历史、现有上下文及读取结果可能发送至选定模型，规则本地保存不代表本地推理。模型/传输、固定工作区、权限配置或工具持久身份变化需重新确认；每次实际模型请求及压缩都核对冻结目标和实际记录的工作区/工具绑定，不能只在 UI 保存时核对。进程内工具 incarnation 不作为跨启动授权身份，但执行仍经正常精确绑定检查。

最大运行时长由用户在每条规则编辑页设置，初始 120 秒仅是可编辑默认值，没有统一两分钟硬上限（审批等待仍计入该规则预算），每次模型请求输出最多 2048 token，最多启用 32 条规则；不承诺累计模型调用次数上限。OS 延迟超过 15 分钟合并记录错过并推进未来日历，不自动补跑；绑定会话忙则记录跳过。暂停未来规则与停止原 attempt 分离，早到唤醒顺序投影，不替换/取消正在执行的 Worker。恢复先等待原 Turn 恢复，再按实际 Turn、审批及未决效果核对，缺失 ACK 用 attempt 的稳定 clientRequestId 查原 Turn，不重新提交。用户显式再次执行创建新身份，重新核验范围和实际运行占用。上次已成功、已取消或效果未知均可再次执行，未知结果仍归旧 attempt。通知型提醒和 Goal checkpoint 仍不执行模型。

预算是触发停止的期限，不是执行器必定退出或后台持续运行的承诺。普通 [CoroutineWorker](https://developer.android.com/reference/androidx/work/CoroutineWorker) 有平台执行窗口，官方说明约十分钟后会被通知停止；省电/配额/进程回收也可更早中断。规则不据此静默截成十分钟或两分钟，不新建长运行前台服务/配置系统；实际中断按原生命周期记录，不自动重试。将来若要保证更长后台工作，需要独立平台执行方案与验收，不能从可编辑最大值推定已实现。

参考 [n8n Schedule Trigger](https://docs.n8n.io/integrations/builtin/core-nodes/n8n-nodes-base.scheduletrigger) 的显式保存/启用、时区及默认跳过错过执行，以及 [Android WorkManager](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work) 的最小延迟而非精确时点。仅参考官方行为，不引入其服务、框架或代码；Helix 月末/DST 日历继续复用既有 ReminderTime。

### 状态与阻塞

保留 DRAFT/READY/RUNNING/INPUT_REQUIRED/PAUSED/BLOCKED/COMPLETED/FAILED/CANCELLED。PAUSED 记录可重新准入的停泊原因；BLOCKED 记录必须处理的具体阻碍。未知副作用使 Goal BLOCKED。现有 effect review 正式解决事实后，Goal 才进入 PAUSED/READY 的可重新准入语义，由新 GoalRun/Turn 继续，不把旧 Run 从 BLOCKED 直接复活为 RUNNING。自动只读 RecoveryInspection 不等于 effect review 通过，不解除 UNKNOWN；其预算与失败收尾见“自动核查的用量归属”。平台已证实的轮数/容量/未知副作用立即门控，不等待模型重复报告。测试失败但 Agent 仍能修复，不应仅因此 blocked。没有全局三轮门槛。

普通 Goal 轮的最终 ModelCall 若在允许重发的纯推理中实际用尽恢复次数，且持久失败为 `TIMEOUT` 或缺少终止事件的 `PROTOCOL`，则 Turn 保留 `FAILED` 与原错误码，run 记录 `FAILED(TIMEOUT)` 或 `FAILED(PROTOCOL)`，Goal 进入 `BLOCKED`。用户显式解决阻碍并继续后，按原权限和剩余轮数准入新 run。未决副作用、暂停、恢复核查按各自契约优先结算。仅当 reducer 产生预算耗尽效果时才写预算原因。

任务列表投影持久 Turn，不另建执行器；取消针对精确 turn ID，结果回收只标记已查看，不重跑或自动转发。暂停请求、阻塞原因、run outcome 与审计持久化；副作用未知优先于“已暂停”展示。

重复无进展在策略警告后持续发生时，不再产生 INPUT_REQUIRED；给模型一次禁止工具的收尾回复机会，然后以失败事实结束。无法调用模型时由 Harness 如实结算。这是 HXA-232 已接受的收尾策略，不是业务目标不可能完成的证明。

### 自动续跑轮数与恢复

参考 DSH 固定版本 `0d1f50007f9bca3f52b06e1c3074fa14d5fb0720`：默认最多 256 个自动 Goal round，人工消息和恢复核查不消耗自动轮数。一个 round 是一个持久化准入的自动提示 Turn，不是一次模型调用或工具调用。既有 `goal_runs` 与 Turn 绑定是计数事实；重启、取消和重复通知不清零或重复记轮。

普通 Turn 和 Goal 不再由累计 token、模型/工具调用数或累计/单轮运行时间停泊。持久配置只保存自动续跑轮数，用量仍独立准确记账；新 Goal 默认 256，当前版本重载保留已保存轮数与自动轮记录。不接受缺少轮数或含旧资源字段的内部存储 shape，旧预览库按当前基线重建，不做兼容解码。轮数耗尽记录 `BLOCKED(round-limit)`，最后已准入轮可以完整结算；用户调整轮数并明确解决阻塞/继续后才恢复。完成结果优先，不将最后一轮的成功改成失败。

异常、截断、取消、进程死亡和未知副作用不自动开始下一轮；恢复保持原权限和未知事实。模型窗口、单次输出、工具执行期限、物理容量、后台 Job 租期及 crash heartbeat 窗口是独立边界，不因移除累计预算取消。Room 继续保存用量与身份，不引入第二套日志引擎。

### 模型工具与完成

提供 `goal_create`、`goal_get`、`goal_update`。已有未结束目标或绑定执行轮时直接提供后两项。`goal_update` 统一处理用户要求的 `edit`、`pause`、`resume` 和绑定执行轮的 `in_progress`、`complete`、`blocked`。创建/编辑绑定可信 session/Goal 身份与 revision，冲突不覆盖，不能借编辑重置累计用量、恢复激活或绕过用户设定的限制。创建不扩展工具授权，活动目标不重复创建。用户目标与验收文字可保留，模型对自然语言是否完成作判断。

`goal_get` 返回 `goal.id`、`goal.revision`、待结算修改和累计用量。每次 `goal_update`（含报告）必须把同一快照的两项值分别传入 `goal_id` 和 `revision`。执行事务用原参数核对会话、原 Turn 对应目标、当前修订及待结算状态；修订推进或目标被替换后须重读。暂存编辑仍使用原修订作 CAS 条件。创建、编辑、暂停及恢复需要宿主确认当前直接用户输入的来源。模型通过 `action` 指定更新操作，编辑时仅提交用户要求变更的 `objective` 或顶层 `max_goal_rounds`，可同时修改两者。创建时也可指定顶层 `max_goal_rounds`。自动轮和重试不继承直接用户来源。Steer 的新增直接用户来源绑定独立 input/message ID，只有该输入真正进入当前模型请求后才可用于本请求；不把会话历史或原目标原文冒充新指令。模型解释用户意图、字段和数值。宿主检查来源与参数合法性，无法独立判定自然语言是否要求该数值。Plan 模式不开放 Goal 创建或激活，已绑定批准 Plan 的目标不能绕过 Plan 审阅修改。

创建/编辑属于闭合的会话 METADATA 操作，使用持久控制记录保存归属、版本与待结算修改。编辑在当前 Turn 成功结算后原子生效，不中途扩大当前预算；取消、失败及进程恢复清理未生效修改。创建的首个自动 Goal run 在当前 Turn 结算后启动并消耗自动轮数；当前普通 Turn 不消耗自动轮数。UI 与模型编辑共用版本冲突规则。暂停解除激活，READY/BLOCKED/INPUT_REQUIRED 不被强改成可继续状态；运行中的一轮结算后停泊。

有效报告必须绑定当前 Goal/Turn；Harness 校验归属、状态、正常结算及未决副作用，再持久化 complete/in_progress/blocked 与摘要。普通文本结束不等于 Goal 完成；不设置通用的 criterion/verifier 证据绑定。可选确定性工作流验收不能伪装成所有 Goal 的必需门禁。结构化报告是可追溯判断，不是独立正确性认证。

## Alternatives considered

- 每轮都必须手动继续：长目标交互过碎，不采用；保留用户明确选择的单轮运行入口。
- 恢复后自动重新激活旧 Run：无法表达新的执行意图，也容易重放未知副作用，不采用；恢复通过重新准入创建新 Run。
- 全局强制 verifier 绑定：将开放目标变成预配置流程，不采用；任务特定验收可以独立配置。
- 预算耗尽记成功或永久失败：掩盖剩余工作或关闭可恢复路径，不采用。
- crash/review 后 same-run resurrection：需要恢复旧 Turn/Run control state，复杂度高且不利于审计；改为新 GoalRun continuation。

## Consequences

连续执行减少逐轮干预，但驱动需要精确激活标识、持久结算和预算账本。完成判断仍可能误判；系统回收不复活旧 Run/激活。有界自动只读核查与正常任务重新准入是两条不同路径，不能据核查完成宣称恢复成功，也不承诺后台无限存活。

## Verification

回归覆盖模型 CRUD、revision 冲突、跨轮预算、双 flavor/API 29 和 36、真实进程死亡、后台衔接和未知副作用。

## Decision history

- 2026-10-19：Owner 授权明确未来定时 Agent 的触发身份、发生去重、取消/中断/重试与结果归属；补充以上准入契约，普通本机提醒不执行模型或自动重放副作用。

- 2026-10-17：Owner 要求落实可独立优化并无旧实现兼容负担；303 删除不再执行的预算/重试字段及默认迁移。仅配置契约与预览基线变化，累计记账、自动轮门禁、输出/物理限制及同版本恢复不变。验证见 [303](../../completion-records/HXA-303.md)。

- 2026-10-07：所有者要求预算实现参考 DSH，采用默认 256 自动轮的独立 allowance；撤销历史 Goal 资源总额和异常自动重试契约，保留用量事实与权限/恢复边界。

- 2026-09-30（文档收敛）：将已接受的局部额度续跑、无进展收尾和只读核查边界合入所属 Decision 正文；移除需读者叠加解释的旧宽泛描述。未新增状态、扩大授权或改变自动核查收尾策略。

- 2026-09-30：追加只读恢复核查的可信事件、原 Goal 累计预算归属和明确失败终态；不是恢复进程死亡前的连续激活，也不是自动提高预算。

- **2026-09-29**：所有者授权 HXA-232 自主恢复；局部额度边界可以沿原激活续跑，无进展不再要求用户维修。由“任何预算停止均解除激活”改为局部窗口与总额度分别处理；有效规则已合入正文，总额度与用户停止不变。

- **2026-09-28**：所有者要求减少默认预算对真实目标的阻挡；提高未自定义的新 Goal 默认额度，保留显式限额、既有 Goal、调用平台限制及恢复/审批边界。

- **2026-09-22**：接受 Goal 持久生命周期、连续执行、激活、预算与结构化完成报告。
- **2026-09-25**：恢复模型与 ADR-AGENT-001 对齐：Goal 仍是长期 intent，但 crash/review 后旧 GoalRun 不再 same-run resume；后续 continuation 创建新的 GoalRun/Turn，累计 Goal usage 保留。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

- 2026-10-19：Owner 授权继续最小定时 Agent 实现；细化 HXA-314 的 PLAN 范围、持久发生/attempt、每请求范围核对、初始运行预算、近似唤醒及显式重试边界。实现/验收不从本 ADR 状态推定。

- 2026-10-19：Owner 审查要求取消任意固定两分钟产品上限，改为规则级显式确认的最大运行时长。预算写入现有授权 scopeJson 并参与 hash/发生快照，编辑只影响未来 revision；原固定默认值确认保留 120 秒语义，不改 Room 表、不删用户数据。输入需为可精确表示的正毫秒时长，只有数值表示边界，没有新增业务上限。补真实会话权限和工具资格变化后的下一模型请求出网拒绝测试。


## Decision history — 2026-10-21：Goal 工具成组命名

Owner 授权统一成组工具命名，采用 `goal_create/get/update/report`，旧注册名直接移除。用户请求、原会话/Goal 身份、修订校验、预算和轮次结算契约不变；持久用户禁用选择一次性迁移，历史调用和单次批准不改写。工具参数不因外观统一而混淆身份、版本和权限。

2026-11-15 Owner 再次明确不兼容旧内部版本：上述旧名称可用性迁移已移除，当前直接使用 `goal_create/get/update/report` 注册名称与原作用域；不改 Goal 生命周期、历史调用或批准边界。详见 [执行与审计决定](../permissions/003-dispatch-and-audit.md#decision-history--2026-11-15移除旧内部身份迁移)。

## Decision history — 2026-10-30：受限外部审阅入口

`ACTION_VIEW helix://automation/<rule UUID>?requestId=<UUID>` 仅在本机打开已有定时任务的审阅/编辑页，不执行任务、不接受 prompt、shell、权限或模型目标。冷启动与 onNewIntent 共用闭合参数校验；取消不写规则，编辑仍经现有范围预览与明确保存。无效/删除规则不可执行。Intent requestId 仅是导航身份，不是授权或恰好一次执行凭据。已有 WorkManager 与规则/occurrence/attempt 账本继续拥有调度及未知结果处理，不另建执行器。

## Decision history — 2026-10-30：定时结果通知

定时 Worker 在原 occurrence/attempt 持久结算后，可投影一条无任务正文的本地结果通知；查看结果时按该次执行的持久身份导航。通知权限关闭、渠道禁用或发送失败不改变任务结算、不触发自动重试。通知不提供准点或永久后台承诺；记录始终以任务账本为准，UNKNOWN 仅提示需要关注。

## Decision history — 2026-11-20：按会话状态提供 Goal 工具

普通 ACT 会话没有未结束的 Goal 时，用户可以直接用自然语言请求创建持久目标。模型按需发现 `goal_create`，宿主同时提供已准入的 `goal_get`，可先查当前目标再决定是否创建。明确选择 Goal 模式且无未结束目标时，直接提供这两个工具。已有未结束目标时直接提供 `goal_get` 和 `goal_update`，当前 Turn 绑定尚未结束的 GoalRun 时再直接提供 `goal_report`。`goal_update` 的按需发现也携带 `goal_get`。

每次组装请求读取当前会话的持久状态。PLAN、只读恢复、禁用选择和调用时的真实用户请求、修订及结算检查继续生效。普通任务提到“目标”不会自动创建持久记录。

验证：Developer Debug / API 36 的真实模型从普通 ACT 发现工具，随后读取并创建指定的一轮 Goal。另一次确定性生命周期测试中，模拟服务曾把 `goal_get` 结果后的 `Delivery facts` 说明当作 JSON 解析，导致后继轮失败；修正测试对业务载荷的读取后，[设备回归](../../../app/src/androidTest/kotlin/com/hilex/app/ui/GoalLifecycleFlowDeviceTest.kt)验证了绑定后继轮可将 Goal 结算为 `COMPLETED`。这是测试夹具修复，不是生产授权或结算逻辑变更。

## Decision history — 2026-11-26：由宿主绑定请求可见的 Goal 读取

[DSH 的 Goal 工具](../../references/deepseek-harness-goal.md#42-get_goal)要求模型复制读取的 ID 和修订，版本冲突时重新读取。Helix 保留读后更新和乐观并发语义。提供方的工具结果通过调用 ID 配对，Helix 另有持久本地调用引用，可在实际模型请求中确认读取来源并保存观察。这样可省去模型回填，也能拒绝同批次尚未回传的读取、压缩摘要、其他 Turn 和旧修订。恢复和审批继续使用原调用所属的模型请求，原会话、模式、报告归属和用户授权检查仍适用。

## Decision history — 2026-11-26：串行重读与并行观察

DSH 的 `update_goal` 要求模型提交 ID 和修订，服务在任一不匹配时拒绝更新。Codex 也在存储层核对预期目标身份，防止旧操作落到替换后的目标。Helix 在原模型请求里拥有工具批次边界和本地读取回执，因此由宿主绑定这两个值，省去模型在串行重读后选择回执的步骤。并行结果按调用顺序回填；只有身份一致时才可比较修订。执行时按 `goal_get` 的同一规则解析原 Turn 的目标：已绑定 GoalRun 的 Turn 使用该 Run 的目标，普通 Turn 使用会话当前目标。即使旧目标仍存在且两个目标的修订相同，目标替换也会使普通 Turn 已发出的更新失效。用户从界面编辑目标或预算导致 Room 修订推进后，同样须重新读取才能提交更新。[DSH 工具](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/tool-goal/src/index.ts#L239-L240) · [DSH 并发检查](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/goal/src/index.ts#L458-L465) · [Codex 目标身份检查](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/state/src/runtime/goals.rs#L876-L890)

## Decision history — 2026-11-26：采用 DSH 显式 Goal 引用

逐行复核 DSH `4b399c39`：`update_goal` 要求 `goal_id` 和 `revision`，从原参数构造引用，服务对当前目标同时比较 ID 与修订。Codex `af719423` 提供读取、创建和状态更新；模型只提交 `status`（完成、阻塞、应用户明确要求暂停），更新存储时传 `expected_goal_id: None`。后台记账才传快照的目标 ID。在这两个实现中未找到 Helix 原先按模型请求内最后一批读取自动选择 ID 与修订的组合，故采用 DSH 的显式传参。Helix 初始修订为 0，模型照录实际值。继续由宿主验证直接用户来源、活动 Turn/Run、待结算修改及恢复结果。[DSH 参数与执行](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/tool-goal/src/index.ts#L235-L267) · [DSH 身份与修订检查](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/goal/src/index.ts#L458-L466) · [Codex 模型 schema](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/ext/goal/src/spec.rs#L13-L90) · [Codex 模型更新与后台记账](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/ext/goal/src/tool.rs#L280-L393)

## Decision history — 2026-11-27：自然语言调整 Goal 轮数

采用 DSH 的模型可见 `action`、`goal_id`、`revision` 和 `max_goal_rounds`。只改轮数时，`goal_update` 例如 `{"goal_id":"g1","revision":3,"action":"edit","max_goal_rounds":7}`。DSH 从当前运行和顶层用户事件取得编辑资格。Helix 对应使用当前会话、Turn 和实际送入模型的直接输入，取消由模型在 `user_request` 中复述用户原文的步骤。原先的子串比较无法区分“改为 7”与误填的 70。轮数表示总上限，保留已用轮数、冲突重读及结算规则。Codex 的更新工具仅接收状态；Helix 采用 DSH 的编辑方式，以保留用户通过聊天调整轮数的能力。[DSH 更新工具](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/tool-goal/src/index.ts) · [DSH 来源检查](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/tool-goal/src/authority.ts) · [Codex Goal 工具](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/ext/goal/src/spec.rs)

## Decision history — 2026-11-29：容量复查采用发送投影

[DeepSeek Harness token meter](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/llm/token-meter/src/index.ts#L130-L181) 以请求头、工具和当前消息估算占用；仅在请求条件匹配时沿用提供方用量。[OpenCode 的溢出判断](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/session/compaction.ts#L32-L47) 也在比较用量前预留输出空间，但缓冲算法不同。Helix 的窗口阻塞复查使用当前会话模型、同一工具/原生搜索筛选、历史、目标要求和计划，以目标正文作为默认继续输入，按发送时的内容裁剪、输出预留、硬上限和同模型历史用量下限判断。它没有新 Turn，也不借用旧 Turn 的权限或 Job 观察。通过只允许解除该阻塞，不启动模型或试做压缩；用户改写的输入、实际 Turn 绑定、恢复上下文及发送时的配置仍须重新准入。该估算不是提供方已接收请求的证明。

## Decision history — 2026-12-01 手动再次执行

用户可在原发生项上再次运行任务。确认页绑定当时显示的 attempt，同一次确认的重复投递不能增加运行次数。模型目标、权限与工作区范围重新核验。时钟和恢复继续使用原发生身份去重。[Claude Code Desktop](https://code.claude.com/docs/en/desktop-scheduled-tasks.md#manage-scheduled-tasks) 的 Run now 由用户选择启动；[GitHub Actions](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/re-run-workflows-and-jobs) 允许手动重跑完成的工作流，并保留原事件的授权和引用。Helix 保留原 attempt 的未知效果记录。恢复时如果已查不到对应 Turn，仍保留原有 UNKNOWN 和 Turn 身份，直至有新的结果依据。

测试逐次核对提交数、旧 attempt 的状态和绑定：重复时钟、恢复及陈旧确认不会增加执行，主动再次执行产生新 attempt。停止测试在物理退出前拒绝重跑，退出后接受。

## Decision history — 2026-12-01 自动续跑的交付核对

自动续跑提示让模型读取目标，逐项对照已有结果，再执行尚未完成的工作。只有结果足以验证每项交付时才报告完成。宿主沿用既有的身份、权限和结算检查，业务判断仍由模型负责。此前交接单用例中，首轮只列出文件名，续跑轮读取 Goal 后便报告完成，缺少读取正文和核实差额的步骤。Codex 的自动续跑模板同样要求模型按原目标核实结果，证据不足时继续工作。Anthropic 的长任务实验也由后续会话选择未完成项并实际检查结果。[Codex 续跑模板](https://github.com/openai/codex/blob/8703d32bd0ea5cf26768859a3dd476df906ba053/codex-rs/ext/goal/templates/goals/continuation.md) · [Anthropic 实验](https://www.anthropic.com/engineering/effective-harnesses-for-long-running-agents)

提示对照沿用相同业务判据，核对两份单据的读取和差额，并覆盖缺失输入后的恢复及审批写入。

## Decision history — 2026-12-02：当前内部格式边界

单个 Goal 的提醒发布与撤销共用 goalId 标签和整数通知 ID。撤销仅作用于这对标识，同整数 ID 的无标签通知或其他 Goal 的提醒保留。

## Decision history — 2026-12-03：复核 Goal 更新的修订参数

工具参数精简时重新核对了 [DeepSeek Harness 的 `update_goal`](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/tool-goal/src/index.ts#L235-L267) 和 [Codex 的目标更新输入](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/ext/goal/src/spec.rs#L62-L90)。Codex 此入口只修改目标状态，Helix 还允许修改目标文字与轮数。沿用 DSH 的精确读取引用：即使目标 ID 相同，编辑后旧轮次也不能把新目标标为完成。冲突返回后重新读取当前目标。

## Decision history — 2026-12-07：定时规则确认与单次结果导航

确认时展示频率、固定时区、启用状态和预计下次执行时间；列表采用持久规则当前的下次执行时间。WorkManager 近似唤醒，界面显示日历计划时间。结果通知和历史记录打开对应执行，沿持久记录核对绑定会话和 Turn。没有 Turn 的发生项显示该次状态；查看记录本身不触发任务、重试或审批。原有外部规则审阅链接继续打开规则。Codex Automations 提供运行结果审阅入口；Claude Desktop 的 History 可打开选中运行。Helix 多次执行可共享一个会话，因此定位粒度需要到会话中的具体 Turn。[Codex App](https://openai.com/index/introducing-the-codex-app/) · [Claude Desktop 运行历史](https://code.claude.com/docs/en/desktop-scheduled-tasks#find-a-runs-session)

## Decision history — 2026-12-07：会话入口与立即运行

会话内创建默认选中发起会话，仍由用户在同一个表单核对任务、日历与授权范围；全局入口保留会话选择。手机上用日期/时间选择器和互斥的频率选项，预算与日历细节可展开。运行历史按规则查看；审批、失败和范围变化应分别引导到原审批、该次详情和范围确认，而不是一律打开聊天。

“立即运行一次”是用户对当前已确认范围发起的一次新执行，不是重试历史结果，也不推进日历或恢复已暂停的周期。范围不匹配仍须重新确认。界面观察持久状态，不因为停留在空列表或编辑器就每秒查库；状态观察不能替代进程恢复时的核对。参照 [Codex 会话内自动化，第 16 页](https://cdn.openai.com/pdf/8a9f00cf-d379-4e20-b06f-dd7ba5196a11/OAI_WhitePaper_Codex-maxxing26.pdf#page=16) 及 [Claude Desktop 任务管理和 Run now](https://code.claude.com/docs/en/desktop-scheduled-tasks#manage-scheduled-tasks)。

## Decision history — 2026-12-10 纯推理恢复耗尽

DeepSeek Harness 依据终止原因解除自动续跑，后继轮重新检查激活与剩余轮数。Helix 在 Room 终局事务中先保存最终模型调用状态，再读取同一 Turn 最后一次调用的故障、适用请求类型和耗尽决定。用户可以在服务恢复后显式继续，已结算的调用仍保留原结果。参见[驱动证据及实施边界](../../research/topics/agent-turn-stop-behavior-2026-12-10.md#四项实施边界与反例)。

## Decision history — 2026-12-14：统一目标更新与执行报告

[Codex](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/ext/goal/src/spec.rs#L60-L90) 和 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/tool-goal/src/index.ts#L235-L297) 都通过创建、读取、更新三个工具管理目标，完成和阻塞由更新入口提交。沿用 DSH 的显式 ID、修订和动作，以及[直接请求和自动轮的授权区分](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/tool-goal/src/authority.ts)。移除独立报告入口，使发现、执行提示与修订检查一致。保留原有工具禁用选择，不改写历史调用和批准。更新仍属非幂等元数据操作，只读恢复核查不得调用。

每次更新从同一 `goal_get` 读取 `goal.id` 和 `goal.revision`，冲突后重新读取。编辑至少提供正文或总轮数之一，暂停和恢复不带业务字段。报告只附非空 `summary`，限同会话、当前轮绑定且尚未结束的运行中目标，不允许存在待结算修改。保留 Hilex 原有进度和结构化摘要，供目标详情显示最近一轮的判断，避免从自由文本推断状态。未收取后台任务时仍可描述进展，不能提前完成。只有最后一项成功且已验证的工具调用可作为报告，实际状态由轮次结算决定。继续使用现有阻塞和恢复规则。
