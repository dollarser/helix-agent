# 工具回执与 Turn 状态逐项分析

2026-12-10 源码核对。本文解释一次手机操作从派发、观察到工具和 Turn 结算时会遇到的状态。读日志时先确认字段、原调用 ID 和 Turn ID。同名的 `FAILED`、`COMPLETED` 或 `INTERRUPTED` 挂在不同记录上，能证明的事实不同。文中的设计评价供复审使用；当前执行契约见 [Turn 协调 ADR](../../adr/agent/001-turn-coordination.md)，竞品行为与验证建议见 [Agent 何时停轮](agent-turn-stop-behavior-2026-12-10.md)。

以下表格记录修复前的观测与设计判断。普通聊天对未知点击的有序回填、同轮只读核查、终态和循环保护收尾的修订见 [Turn 协调 ADR 第 4 节](../../adr/agent/001-turn-coordination.md#4-unknown-是-effect-uncertainty不是普通失败)。

## 先读懂一条点击记录

| 原点击发生了什么 | 对应记录 | 能得出的结论与下一步 |
| --- | --- | --- |
| 后端报告派发成功 | 后端 `SUCCEEDED` → 模型回执 `status=DISPATCHED`、`effectStatus=UNVERIFIED`、`observationRequired=true` → 工具 `COMPLETED` | 已得到输入回执。要判断目标页面是否打开，仍需观察。后续观察有自己的调用与时间。 |
| 旧快照不能再用于点击 | `STALE_TOKEN` → 工具 `FAILED` | 执行器可已进入，发给旧目标的 Android 点击为零。重新观察后再判断当前页面是否仍需点击。 |
| 可能已点击，缺少可信回执 | `ACTION_OUTCOME_UNKNOWN` → 工具 `NEEDS_REVIEW`、批内 `UNKNOWN` → 原 Turn `NEEDS_REVIEW` | 初次审查时原轮在此停放。修订后，指定点击满足活跃身份、完整批次及授权条件时，模型可收到原序回执并选择只读观察。旧点击不得自动重放。 |

[模型可见回执](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationToolOutcome.kt) · [特权点击返回路径](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationPrivilegedSemanticHost.kt) · [下一次模型调用前的判断](../../../core/agent/src/main/kotlin/com/hilex/core/agent/AgentLoop.kt)

## Mobile Use 动作状态

以下 32 项覆盖 `AutomationActionStatus`。判断一个错误是否允许重试，首先要看输入是否已派发，以及执行方能证明哪些外部效果。[动作枚举](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationActions.kt) · [平台动作映射](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationPlatformAction.kt) · [失败及部分成功的结算](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationToolOutcome.kt)

| 状态 | 使用条件 | 设计评价与理由 |
| --- | --- | --- |
| `SUCCEEDED` | 后端报告动作成功。 | 合理。转换成 `DISPATCHED` 后，模型可以区分输入回执与目标页面效果。 |
| `ACTION_NOT_DISPATCHED` | 执行方能确认输入没有发出。 | 有条件合理。需要派发前拒绝等积极证据；仅凭回包缺失无法作此判断。 |
| `ACTION_FAILED` | 平台动作报告失败，例如 Android 接口返回 `false`。 | 名称值得复审。Helix 对此仍保留效果不明的可能；仅显示“失败”容易诱导重复操作。 |
| `ACTION_OUTCOME_UNKNOWN` | 输入可能已生效，缺少可信最终回执。 | 合理。可防止重复提交；由单项未知推到整轮停放的策略应独立评估。 |
| `TOKEN_UNKNOWN` | 当前观察无法识别令牌。 | 合理。可能抄错或来自另一观察，应获取新令牌，无法仅凭此码断言过期。 |
| `STALE_TOKEN` | 所引用观察已失效，当前操作未派发。 | 合理。明确可以重新观察，再根据新目标决定是否操作。 |
| `TARGET_NOT_FOUND` | 当前选择条件没有找到目标。 | 合理。模型可检查页面或修改选择条件。 |
| `TARGET_AMBIGUOUS` | 匹配到多个候选。 | 合理。能避免宿主自行选择一个目标。 |
| `TARGET_CHANGED` | 从观察到执行之间目标变化。 | 合理。可防止输入落到新窗口或新控件。 |
| `TARGET_NOT_ALLOWLISTED` | 目标应用超出已授权范围。 | 合理。阻止该目标上的操作，其他工作仍须按各自权限判断。 |
| `SENSITIVE_UI` | 命中受保护的敏感界面。 | 合理。改用截图或坐标不会扩大权限。 |
| `UNSUPPORTED_UI` | 当前界面超过后端支持范围。 | 合理。帮助区分平台能力限制与可通过授权恢复的问题。 |
| `ACTION_NOT_SUPPORTED` | 节点或后端不支持请求的具体动作。 | 合理。找到节点并不能证明节点支持设置进度等操作。 |
| `INVALID_ARGUMENT` | 动作参数不满足要求。 | 合理。模型可以修正输入；通用派发层另有 `INVALID_ARGUMENTS`。 |
| `SERVICE_NOT_CONNECTED` | 所需自动化服务尚未连接。 | 合理。恢复点是连接；回执若指出具体服务更易诊断。 |
| `PRIVILEGED_SERVICE_UNAVAILABLE` | 特权服务当前不可用。 | 合理。可定位到特权后端，底层原因已知时应保留。 |
| `ROOT_UNAVAILABLE` | 选定后端需要的 root 能力不可用。 | 合理。说明当前路径受限，目标控件可能仍有效。 |
| `SHIZUKU_UNAVAILABLE` | Shizuku 服务不可用。 | 合理。可引导检查服务状态。 |
| `SHIZUKU_PERMISSION_REQUIRED` | Shizuku 缺少授权。 | 合理。反复连接或点击不能替代授权。 |
| `NO_ACTIVE_SESSION` | 没有可承载动作的自动化会话。 | 合理。避免旧动作借用新会话；聊天 Turn 可仍然存在。 |
| `SESSION_PAUSED` | 自动化会话存在但已暂停。 | 合理。恢复前可重新核对目标和权限。 |
| `ACTION_BUDGET_EXHAUSTED` | 自动化会话动作额度已耗尽。 | 合理。限制继续消耗该额度；聊天任务是否完成另有证据。 |
| `IME_ENTER_UNAVAILABLE` | 输入法提交动作不可用。 | 合理。可观察页面是否另有提交控件。 |
| `IME_ENTER_REJECTED` | 提交被拒绝，本次调用未插入文字。 | 合理。交代了这次调用的效果范围。 |
| `TEXT_SET_IME_REJECTED` | 设置文字已确认，后续提交被拒绝。 | 合理。保留部分成功事实，防止整段文字被重复输入。 |
| `TEXT_SET_IME_UNKNOWN` | 设置文字已确认，提交回执丢失。 | 合理。核查重点是提交效果，不能重做整个组合操作。 |
| `GESTURE_OCCLUDED` | 手势目标受到遮挡。 | 合理。与输入阶段一并解释；多段手势后段受阻不能证明前段未发生。 |
| `BACKGROUND_DISPLAY_UNAVAILABLE` | 所需后台显示环境不可用。 | 合理。可避免静默转到用户正在看的主屏。 |
| `BACKGROUND_ANDROID_UNSUPPORTED` | 当前后台执行路径要求 Android API 31 或以上，系统版本低于此门槛。 | 合理。明确平台限制，避免提示用户反复授权。 |
| `BACKGROUND_BACKEND_UNAVAILABLE` | 后台执行所需的 shell 后端未就绪。 | 合理。在系统版本受支持时，能够定位可恢复的后端条件。 |
| `BACKGROUND_DISPLAY_STALE` | 先前引用的后台显示环境失效。 | 合理。指向重新获取环境和核对目标的恢复路径。 |
| `MAIN_DISPLAY_IN_USE` | 目标已在主屏占用相关窗口或任务。 | 合理。迁移可能打断用户操作，应当明确交代。 |

`DISPATCHED` 是模型可见的派发回执，`UNVERIFIED` 是效果字段，两者搭配合理。`observationRequired=true` 说明还需取证；当时的回执可以保留原值，后来读到的页面是新的事实。

## 工具调用与 Turn 生命周期

| 对象与状态 | 使用条件 | 设计评价与理由 |
| --- | --- | --- |
| 工具 `PENDING` | 调用记录已建立，正常路径尚未越过执行开始边界。 | 合理。恢复时可区分未开始与可能已产生效果。 |
| 工具 `AWAITING_APPROVAL` | 等待工具授权。 | 合理。授权和普通问题的答案具有不同效力。 |
| 工具 `RUNNING` | 已持久记录执行开始，执行器可进入。 | 合理。建立恢复边界，此时外部动作仍可能尚未完成。 |
| 工具 `DENIED` | 策略或用户拒绝，目标调用未执行。 | 合理。归因要结合原因码，尤其不能把策略拒绝归给用户。 |
| 工具 `CANCELLED` | 调用按取消结算。 | 有条件合理。外部效果要结合执行前后边界解释。 |
| 工具 `INTERRUPTED` | 已开始的执行因进程死亡失去连续性。 | 合理。工具记录停放待处理，不自动重放。 |
| 工具 `NEEDS_REVIEW` | 原调用效果不明，需要核查。 | 合理。按调用 ID 保留不确定性。 |
| 工具 `COMPLETED` | 正常交回工具结果。 | 合理。模型此后仍可继续执行任务。 |
| 工具 `FAILED` | 该调用按失败结算。 | 合理。应保留原因，令牌失效和输出损坏需要不同处置。 |
| Turn `CREATED` | 已建立本轮身份。 | 合理。支撑准入、去重与恢复。 |
| Turn `BUILDING_CONTEXT` | 正在构造模型请求。 | 合理。可定位发送前的失败。 |
| Turn `WAITING_MODEL` | 正在等待模型响应。 | 合理。可与已接收部分内容区分。 |
| Turn `RECEIVING_MODEL` | 正在接收模型输出。 | 合理。流中断时可能已有应保留的内容。 |
| Turn `RUNNING_TOOL` | 正等待工具执行或批次结算。 | 合理。单项完成不能代表整轮结束。 |
| Turn `RECORDING_TOOL_RESULT` | 正在记录工具结果。 | 合理。外部执行、持久化、下一次模型消费能分别取证。 |
| Turn `CANCELLING` | 停止请求已受理，执行仍在收尾。 | 合理。物理容量要等执行器退出才能释放。 |
| Turn `CANCELLED` | 本轮以取消结束。 | 合理。保留取消前已经发生或仍未知的效果。 |
| Turn `INTERRUPTED` | 原轮执行连续性结束，是 Turn 终态。 | 合理。旧轮已结束仍可有待核查的工具记录。 |
| Turn `NEEDS_REVIEW` | 宿主停放原轮，等待核查。 | 状态合理，触发范围值得收窄。活跃轮单项缺回执与原执行身份丢失，仍可做的工作不同。 |
| Turn `COMPLETED` | 原轮正常结束。 | 合理。用户目标是否达到仍应由任务对应的证据支持。 |
| Turn `FAILED` | 原轮以错误结束。 | 有条件合理。无法构造合法请求可支撑该结论；重复指纹本身不足以判定最终答复失败。 |

[工具状态与进程死亡处理](../../../core/model/src/main/kotlin/com/hilex/core/model/ToolCallState.kt) · [Turn 状态与终态](../../../core/model/src/main/kotlin/com/hilex/core/model/TurnState.kt)

## 通用派发审计原因

同样是没有执行，参数校验、策略、授权和取消对应不同责任方与恢复路径。以下 20 项覆盖 `DispatchOutcomeCode`。[定义及执行结果契约](../../../core/model/src/main/kotlin/com/hilex/core/model/ToolOutcome.kt)

| 原因码 | 使用条件 | 设计评价与理由 |
| --- | --- | --- |
| `UNKNOWN_TOOL` | 未注册该工具名。 | 合理。可检查实际可用工具。 |
| `NO_IMPLEMENTATION` | 有描述但无实现。 | 合理。指向发布或接线问题。 |
| `INVALID_ARGUMENTS` | 未通过通用参数校验。 | 合理。可按 schema 修正。 |
| `BUDGET_EXHAUSTED` | 本次派发所需预算耗尽。 | 合理。诊断应能定位具体额度。 |
| `POLICY_DENIED` | 派发策略拒绝。 | 通用归类合理，已知的具体策略原因应保留。 |
| `TOOL_DISABLED` | 工具被关闭。 | 合理。改变调用参数无助于恢复。 |
| `OPERATION_DENIED` | 已判定的操作命中拒绝规则。 | 合理。可归因到具体操作。 |
| `OPERATION_DENIED_DOMAIN` | 操作效果无法确定，涉及的范围命中拒绝规则。 | 合理。解释权限解析为何保守阻断。 |
| `SAME_TURN_DENIED` | 同轮命中已有拒绝约束。 | 合理。作用域应限定在匹配操作，避免反复申请。 |
| `APPROVAL_PENDING` | 审批仍待决定。 | 合理。等待不能解释成拒绝。 |
| `APPROVAL_DENIED` | 审批已拒绝。 | 合理。归因于用户需要真实的决定记录。 |
| `APPROVAL_EXPIRED` | 审批已过期。 | 合理。防止复用失效授权。 |
| `APPROVAL_CONSUMED` | 凭据已经使用。 | 合理。防止重复消费一次授权。 |
| `APPROVAL_NOT_FOUND` | 找不到匹配的审批。 | 合理。记录缺失无法证明用户意图。 |
| `CANCELLED_BEFORE_START` | 尚未执行即取消。 | 合理。可以确认本次没有执行效果。 |
| `CANCELLED_AFTER_START` | 开始执行后取消。 | 合理。保留外部效果可能已经发生的事实。 |
| `SUCCESS` | 正常返回符合契约的结果。 | 合理。业务含义由结果内容决定。 |
| `TIMEOUT` | 达到执行时限。 | 有条件合理。需另查是否已发出动作、执行器是否退出。 |
| `TOOL_FAILED` | 执行器报告失败。 | 通用归类合理，能否继续取决于原始原因和效果证据。 |
| `INVALID_OUTPUT` | 输出不符合契约。 | 合理。输出损坏可能发生在外部写入之后。 |

审批卡投递失败需要分别核对“卡片是否送达”和“目标执行器是否进入”。如果后者能确认为零，将目标操作记为副作用未知会阻断本可继续的工作。这是源码路径揭示的条件性问题，尚未通过设备故障注入复现。[审批异常路径及竞品证据](agent-turn-stop-behavior-2026-12-10.md#两条容易被当成策略的异常路径)

## 批次、循环、提问和人工核查

| 对象与值 | 使用条件 | 设计评价与理由 |
| --- | --- | --- |
| 批次 `PENDING` | 单个槽位尚未结算。 | 合理。同批可以有其他已完成的调用。 |
| 批次 `SETTLED` | 已得到确定的结算结果，包括已知失败。 | 合理。支撑按原顺序回填。 |
| 批次 `UNKNOWN` | 该项外部效果未知。 | 合理。将未知绑定原调用，兄弟结果仍然有效。 |
| 循环 `CONTINUE` | 没有触发保护。 | 合理。正常运行。 |
| 循环 `WARN` | 发现重复模式。 | 合理。让模型有机会改变策略。 |
| 循环 `REASSESS` | 观察节奏重复，需要重新评估。 | 合理。连续读屏可以获得持续变化的新信息。 |
| 循环 `STOP` | 重复指纹满足停止阈值。 | 有条件合理。宿主能限制资源使用，但指纹无法直接证明业务没有进展。 |
| Turn 原因 `TOOL_LOOP_NO_PROGRESS` | 循环保护触发，当前普通轮撤下工具并允许文字收尾。 | 原因码合理。正常文字收尾仍记为 `FAILED` 的做法值得复审。 |
| 提问回执 `AWAITING_ANSWER` | 问题已持久化，答案尚未到达。 | 合理。需要答案的决定应等待；问题回执不能充当授权。 |
| 核查 `CONFIRMED_APPLIED` | 用户确认效果已发生。 | 合理。保留结论来源。 |
| 核查 `CONFIRMED_NOT_APPLIED` | 用户确认效果未发生。 | 合理。若需执行，另经正常调用与授权。 |
| 核查 `ACKNOWLEDGED_UNKNOWN` | 用户已知悉结果仍不明。 | 合理。可结束核查交互，同时如实保留未知事实。 |

[批次槽位](../../../core/agent/src/main/kotlin/com/hilex/core/agent/BatchTurnRuntime.kt) · [循环保护](../../../core/agent/src/main/kotlin/com/hilex/core/agent/ToolLoopProgress.kt) · [提问工具](../../../app/src/main/kotlin/com/hilex/app/chat/UserQuestionTool.kt) · [人工核查结论](../../../core/model/src/main/kotlin/com/hilex/core/model/ToolEffectReviewDecision.kt)

## 查找、等待、快照与会话恢复

同一个观察结果在不同任务中的含义取决于等待条件。例如，等待加载遮罩消失时，`ABSENT` 就是成功。只读观察仍受当前权限与目标范围约束。[查找、等待与恢复枚举](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationActions.kt) · [快照枚举](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationSnapshot.kt)

| 使用位置 | 状态 | 使用条件与设计评价 |
| --- | --- | --- |
| 查找、等待 | `FOUND` | 找到匹配项或满足出现条件。合理，证据限于本次观察。 |
| 查找 | `NOT_FOUND` | 本次未找到匹配项。合理，不能推广成整个应用不存在此目标。 |
| 查找 | `INVALID_QUERY` | 查询无效。合理，避免与有效查询零结果混淆。 |
| 等待 | `ABSENT` | 满足缺席条件。合理，需要足够完整的观察。 |
| 等待 | `CHANGED` | 观察到所等的变化。合理，不能仅凭变化推断某个历史点击造成了变化。 |
| 等待 | `STABLE` | 满足指定稳定条件。合理，稳定本身不保证页面正确。 |
| 等待 | `CANCELLED` | 等待被取消。合理，取消的对象是本次等待。 |
| 等待 | `INCOMPLETE_SNAPSHOT` | 快照信息不足。合理，防止把未看全误记为目标缺席。 |
| 等待 | `TIMED_OUT` | 期限内未满足条件。合理，目标之后仍可能出现。 |
| 等待 | `PACKAGE_MISMATCH` | 观察到的应用包与等待指定的包不一致。合理，不能用其他应用的页面证明目标条件已满足。 |
| 等待 | `INVALID_ARGUMENT` | 等待参数无效。合理，修正参数后才能判断条件。 |
| 等待、恢复 | `SNAPSHOT_REFUSED` | 所需读取被拒绝。合理，不能绕过读取限制判断页面或恢复操作。 |
| 快照 | `SUCCESS` | 成功取得快照。合理，说明读取成功。 |
| 快照 | `TARGET_UNAVAILABLE` | 当前没有可读取的目标。合理，不能当作有效的空页面。 |
| 快照 | `BACKGROUND_DISPLAY_UNAVAILABLE` | 后台显示环境不可用。合理，读主屏会改变取证对象。 |
| 快照 | `BACKGROUND_DISPLAY_STALE` | 旧的后台显示引用失效。合理，需要重新定位读取对象。 |
| 快照 | `BACKGROUND_ANDROID_UNSUPPORTED` | 当前 Android 版本不支持这条后台读取路径。合理，能够解释平台边界。 |
| 快照 | `BACKGROUND_BACKEND_UNAVAILABLE` | 后台读取所需后端不可用。合理，恢复点是后端。 |
| 快照 | `TARGET_CHANGED` | 读取期间目标发生变化。合理，避免用错页面证据。 |
| 快照、恢复 | `SERVICE_NOT_CONNECTED` | 所需服务未连接。合理，恢复点为服务连接。 |
| 快照 | `PRIVILEGED_SERVICE_UNAVAILABLE` | 所需特权服务不可用。合理，定位到相关后端。 |
| 快照、恢复 | `NO_ACTIVE_SESSION` | 缺少当前自动化会话。合理，旧观察不能恢复执行身份。 |
| 快照、恢复 | `TARGET_NOT_ALLOWLISTED` | 当前目标不在授权范围。合理，读取和恢复都必须遵守。 |
| 快照 | `SENSITIVE_UI` | 读取命中敏感界面保护。合理，应保留明确拒绝原因。 |
| 快照 | `UNSUPPORTED_UI` | 后端无法读取该界面。合理，说明能力限制。 |
| 恢复 | `RESUMED` | 自动化会话已恢复。合理，表示恢复操作完成。 |
| 恢复 | `NOT_PAUSED` | 当前会话未暂停。合理，无需重复恢复。 |
| 恢复 | `TARGET_MISMATCH` | 当前目标与预期恢复目标不同。合理，防止把旧操作带到错误应用。 |

## 重构中的状态码取舍

### 上游如何编码错误与恢复

| 固定版本 | 源码中的区分 | 对 Helix 的意义 |
| --- | --- | --- |
| Codex `f0679a6` | `CodexErr::Timeout`、`Stream` 可重试，`TurnAborted`、`ContextWindowExceeded`、`RetryLimit` 不进入通用重试。对外投影把 `RetryLimit` 映射为尝试过多。等待 SSE 的 idle timeout 实际走 `Stream`。[错误分类](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/error.rs#L185-L214) · [对外映射](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/core/src/error.rs#L474-L489) · [SSE 空闲](https://github.com/openai/codex/blob/f0679a6ab2563135e01cc922698cb54921a1719f/codex-rs/codex-api/src/sse/responses.rs#L149-L186) | 保留原始故障与“次数已耗尽”两项事实，用户取消单独结算；不同适配器可以用不同内部异常表达同一恢复场景。 |
| Gemini CLI `b05fb54` | `InvalidStreamError` 带 `NO_FINISH_REASON`、`NO_RESPONSE_TEXT` 或 `MALFORMED_FUNCTION_CALL`；开始新尝试时另发 `StreamEventType.RETRY`，通知 UI 替换预览。[错误类型](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/geminiChat.ts#L181-L196) · [重试事件和分支](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/core/geminiChat.ts#L312-L352) | 缺结束原因与坏工具调用各自保留；UI 用实际重试事件驱动。Helix 对工具片段的重放边界取决于本地执行身份。 |
| OpenCode `ffc000d` | `SessionRetry.retryable` 先排除上下文溢出，再检查 API 错误的 `isRetryable`；`delay` 单独处理退避。工具错误则进入 session processor 的工具部件。[模型恢复策略](https://github.com/anomalyco/opencode/blob/ffc000de8e446c63d41a2e352d119d9ff43530d0/packages/opencode/src/session/retry.ts#L28-L71) · [工具错误归属](https://github.com/anomalyco/opencode/blob/ffc000de8e446c63d41a2e352d119d9ff43530d0/packages/opencode/src/session/processor.ts#L198-L227) | 上下文压缩、模型请求退避与工具结果回填由各自入口处理。工具失败码本身不能设置整个 Turn 的终态。 |

### 现行恢复决定与已移除的组合码

下表区分已移除的内部值、现行决定和保留的错误事实。`ModelRecoveryPolicy` 产出一次结构化决定供 `AgentLoop` 执行，`ModelFailureDiagnostics` 序列化同一个决定；UI 和 Goal 从各自身份关联的持久事实投影。

| 码族或改前值 | 当前处理 | 判定证据与用途 |
| --- | --- | --- |
| `PARTIAL_OR_TERMINAL_STREAM` | 删除组合值。复用 `hasText`、`hasToolFragments`、`streamCompleted` 等流事实；恢复决定单独记录。 | 半段纯文本可以获准重试，有工具片段则可能禁止重放，合法终态后的可选尾帧超时甚至无需产生失败。UI 应按实际内容和终态渲染。 |
| `TECHNICAL_RECOVERY_EXHAUSTED` | 收窄并改名为 `RETRY_LIMIT_REACHED`。 | 仅当同一恢复预算的已用次数达到上限时写入，同时保留最后一次的 `TIMEOUT` 或 `PROTOCOL`。摘要和终答复核的策略排除不得落到此码。 |
| `PROVIDER_RETRY_DISABLED`、`NOT_RETRYABLE` | `PROVIDER_RETRY_DISABLED` 表示 Provider 禁止重试，`REQUEST_EXCLUDED` 表示请求不适用，`NOT_RETRYABLE` 表示流错误未获准重试。另按流事实记录 `TERMINAL_STREAM`、`TOOL_FRAGMENTS` 或 `PARTIAL_OUTPUT_INELIGIBLE`。 | 例如已提交托管请求的读超时保留原始超时；以原始错误加重放边界解释停轮。认证拒绝引导处理凭据；不通过换 Provider 重发。 |
| `RETRY_PLANNED`、`PARTIAL_REPLACEMENT_PLANNED` | 原 ModelCall 保存策略决定。登记后继成功后，诊断档案记录 `model.retry_scheduled`。 | 关联原、新 ModelCall 及延时。取消发生在退避中时，下一次实际网络请求数仍为零；审计不得把已安排计作已发送。 |
| `TIMEOUT`、`HTTP_STATUS`、`MISSING_TERMINAL` | 保留。修正 `ModelErrorCode.TIMEOUT` 只描述响应前超时的注释；HTTP 408/504 记录状态码，本地超时只记录传输层确知的阶段。 | 允许同一错误在纯生成和托管执行中有不同处置。适配器只能确认 I/O 中断时保留其原始证据，不虚构建连或首字节时限。 |
| `ACTION_FAILED` 与 `ACTION_OUTCOME_UNKNOWN` | 保留不同的后端原因，模型回执继续单列效果是否可验证。 | Android 明确返回 false 与最终回执缺失是两种事实。两者都不能证明外部动作未发生；保留已结算兄弟结果让模型选择核查。 |
| Turn `FAILED`、Goal `BLOCKED` / `FAILED` | 保留枚举，改变有证据的生产者映射。已实现：最终 ModelCall 的持久记录证实纯生成恢复耗尽时，run 保留失败与原原因，Goal 进入 `BLOCKED`；专门的恢复核查结束仍按现有 ADR。 | 用上游可继续与结束调度的差异校验映射，在 Room 验证事件来源与新 run 的准入。普通聊天不产生 Goal 事件。 |

`ModelFailureLabels` 读取原调用的 `hasText`、`hasToolFragments`、`reason`、`httpStatus` 和 `attempt`，区分回复中断与请求失败，并显示实际重试次数。Goal 审计另行判断 `RETRY_LIMIT_REACHED` 及纯生成证据。设备就绪测试检查现行决定值。[诊断生产者](../../../core/agent/src/main/kotlin/com/hilex/core/agent/ModelFailureDiagnostics.kt) · [UI 消费者](../../../app/src/main/kotlin/com/hilex/app/chat/ModelFailureLabels.kt) · [审计投影](../../../app/src/main/kotlin/com/hilex/app/infrastructure/agent/ModelFailureAuditPayload.kt) · [设备消费者断言](../../../app/src/androidTest/kotlin/com/hilex/app/voice/ExistingAccountCloudReadinessDeviceTest.kt)

部分输出后的重试即使返回空流，也继续累计同一步骤的重试次数；`RETRY_LIMIT_REACHED` 必须能关联适用的上限、原尝试和最后一次实际故障。Goal 结算仅在真实预算耗尽效果出现时记录预算原因；远端 MCP 只读提示不能清除原调用的未知状态。四种反例及其观测点见[四项实施边界与反例](agent-turn-stop-behavior-2026-12-10.md#四项实施边界与反例)。

### 其余状态的作用域

模型 `TIMEOUT` 要保留来源：服务端 HTTP 408/504 附状态码，本地读取或调用时限附可观测阶段及已接收的内容类型；流正常关闭但缺协议终态继续用 `PROTOCOL` 与具体原因。重试资格由原请求的提交与效果边界决定。分别验证空响应、半段正文、工具片段、终态后的可选尾帧和取消，详见[网络超时的处置与验收](agent-turn-stop-behavior-2026-12-10.md#网络超时的处置与验收)。

绑定 Goal 的 `Turn.FAILED / PROTOCOL` 目前在普通未分类路径可进一步产生 `WakeFailed → Goal.FAILED`。当前结算保留 Turn 与 ModelCall 的原始失败事实。若最终调用记录了符合条件的纯生成重试耗尽，Goal 会阻塞；既有无进展保护和恢复核查仍按各自原因结算。上游证据、适用条件和生产者级用例见[从主流实现到 Helix 的处置决定](agent-turn-stop-behavior-2026-12-10.md#从主流实现到-helix-的处置决定)。

使用这些码时先定位原始记录，再查[两类错误的处置矩阵](agent-turn-stop-behavior-2026-12-10.md#两类错误的处置矩阵)。例如，同一个 `TIMEOUT`，模型尚未产生可执行内容时可进入有限恢复；写工具已开始时要保留效果未知；等待控件超时时则是一次可供模型判断的观察结果。记录应能还原“哪一步发生了什么”及“为何选择同轮重试、模型修正、等待、结束本轮或改变 Goal 状态”。无需为这些组合逐一添加错误码。

结合[全流程审查与实施顺序](agent-turn-stop-behavior-2026-12-10.md#agent-loop-全流程审查与重构计划)，现行实现保留 Turn、工具及批次各自的生命周期。下表列出当前判定和消费入口；改前行为以历史观察标注。

| 字段及码族 | 取舍 | 消费端怎样判断 |
| --- | --- | --- |
| Turn `WAITING_MODEL`、`RECEIVING_MODEL`、`COMPLETED`、`FAILED` 等生命周期 | 保留。复用同一 Turn 下的独立 ModelCall 记录失败尝试；退避时间及下一次尝试写入已有诊断。 | UI 展示正在重试或最终失败；失败尝试保留原始原因。只有恢复已经用尽或被具体条件阻止，才按相应原因结算原轮。显式停止优先。 |
| 模型 `PROTOCOL` 与诊断 `MISSING_TERMINAL`、`INVALID_JSON`、`INVALID_TOOL_CALL`、`INVALID_FINISH_REASON`、`INCOMPLETE_TOOL_OUTPUT_LIMIT` | 保留通用错误和具体原因。现有枚举已能表示缺终态，无需再加“断流”同义码。 | 只将证据充分的提前断流交给相应恢复分支。错误阶段、工具片段、有效终态、Provider 能力和预算都参与决定。`TIMEOUT` 和 `TRANSPORT` 保留各自事实。 |
| 模型诊断 `recoveryDecision` | `ModelFailureDiagnostics.record` 将策略决定写入原调用。`RETRY_PLANNED` 和 `PARTIAL_REPLACEMENT_PLANNED` 表示计划重试，`RETRY_LIMIT_REACHED` 表示本步骤预算已耗尽。 | 按原调用 ID 查询 `model.retry_scheduled`，按其中的 `nextModelCallId` 查询后继尝试。会话导出的 `model_call` 保留各调用自身的失败事实。 |
| 工具 `FAILED`、`COMPLETED`、`NEEDS_REVIEW`，批次 `PENDING`、`SETTLED`、`UNKNOWN` | 保留各自作用域。普通活跃轮可以接收单项未知结果。Turn `NEEDS_REVIEW` 保留给符合持久停放条件的整轮。 | 原调用效果未知时回填原 ID、兄弟结果和顺序；有授权时再观察。进程死亡或持久结算不明走原身份恢复。 |
| Mobile Use 的 32 个动作状态和查找、等待、快照、恢复状态 | 保留。`ACTION_FAILED` 保留 Android 返回 false 的来源，`ACTION_OUTCOME_UNKNOWN` 保留回执不确定；两者的效果都可能未知。`DISPATCHED`、`UNVERIFIED` 和部分输入成功也保留。 | 工具输出、Skill 和用户提示分别说明已知输入与待验证效果。`STALE_TOKEN` 允许重新观察；`ABSENT` 是否成功取决于等待条件。没有依据将这些枚举上提为 Turn 终因。 |
| 20 项派发原因、审批和 `AWAITING_ANSWER` | 保留。拒绝、过期、审批投递失败、用户答题、取消发生在不同阶段。 | 投递异常只有真实决定记录才能归因为用户拒绝；执行器未进入应能证明零派发。`CANCELLED_AFTER_START`、执行 `TIMEOUT` 继续独立核对外部效果与物理退出。 |
| 循环 `WARN`、`REASSESS`、`STOP`、`TOOL_LOOP_NO_PROGRESS` | 保留保护信号与终因。当前主循环已允许合法最终正文正常完成，最后一次模型流真实失败则保留其错误。 | 用例分别断言撤下工具、最终答复是否送达、Turn 结算结果。用户提问与人工核查的决定保留各自来源。 |

[模型失败事实定义](../../../core/model/src/main/kotlin/com/hilex/core/model/ModelFailureDiagnostic.kt) · [当前恢复诊断](../../../core/agent/src/main/kotlin/com/hilex/core/agent/ModelFailureDiagnostics.kt) · [当前主循环](../../../core/agent/src/main/kotlin/com/hilex/core/agent/AgentLoop.kt) · [Mobile Use 动作回执说明](../../../extensions/mobile-use/src/main/assets/plugins/mobile-use/required.md)

## MCP 回执的证据与处置

2026-12-11 的 MCP 回归覆盖两个容易混淆的窗口。宿主测试先观察到一次远端写入，随后客户端以 `requestSent=true` 取消退出，服务端才尝试回复；业务请求共一次。API 36 Developer Debug 设备测试中，客户端已经读到写入回执，SQLite 拒绝插入结果行。此时工具仍为 `RUNNING`；重开 Room 并恢复两次后，原工具和 Turn 均为 `INTERRUPTED`，结果行仍为空，远端写入总数仍为一次。[取消后的回执](../../../extensions/mcp/src/test/kotlin/com/hilex/extensions/mcp/McpToolCancellationTest.kt) · [回执入库失败](../../../app/src/androidTest/kotlin/com/hilex/app/chat/ToolSettlementRecoveryDeviceTest.kt)

以下是动态 `tools/call` 的当前映射。`NOT_SENT`、`REPLIED` 和 `UNKNOWN` 描述工具请求的证据；`requiresReview` 决定是否需要效果核查。建议保留这两个维度以及原调用 ID，避免从异常名直接推导 Turn 或 Goal 的终态。[竞品、策略与验收](agent-turn-stop-behavior-2026-12-10.md#mcp-工具调用失败和超时)

| 发生点 | Helix 回执与可知事实 | 处置含义 |
| --- | --- | --- |
| 执行器入口已取消或已到期；或握手终未成功 | 入口直接返回 `Cancelled` / `TimedOut`。运行时有显式未发送证据的通用异常带 `NOT_SENT`。此证据只覆盖业务请求，凭据刷新可能已发生。 | 只在发送前、有预算且授权仍有效时重试瞬态建连。区分用户取消和工具期限。 |
| 服务端返回合法 `isError=true` | `FailedWithOutput` 保留有界结果内容与 `mcpServerResultError`。 | 回填原调用，供模型修正。远端报错本身不证明零副作用。 |
| 收到可关联的 JSON-RPC 错误 | `REPLIED / JSON_RPC_ERROR` 及 `protocolErrorCode`。例如 `-32602` 可指引模型改参数，`-32601` 可指引检查服务能力。 | 保留数值与请求关联。任意内部错误都不能作为写入已回滚的依据。 |
| SDK 调用开始后超时、断连或取消，缺少可关联回执 | 通用分支分别产生 `TimedOutWithEffectTruth`、`Failed` 或 `CancelledWithEffectTruth`，记录 `UNKNOWN` 并要求核查。未知传递进度也保守按可能已发出处理。 | 未知描述远端效果。保留本地失败原因，禁止自动重复写入。仅凭错误文本不能认定收到了远端响应。 |
| 有响应但内容超限，或捕获结果时取消 | 前者为 `REPLIED / RESULT_CONTENT_REJECTED`，后者为带 `REPLIED` 详情的超时或取消；两者均要求核查。 | 回执存在、本地内容可用和结果已持久化分别记录。连接清理失败也可单记 `connectionClosed=false`。 |
| 服务端已执行，本地结果未持久化即退出 | 恢复只能使用原调用的持久记录。进程内见过回执不足以在重启后重建成功事实。 | 保留原身份核查；自动重放原调用可能重复产生效果。 |

实现入口包括 `McpToolRuntime.caller`、`SdkMcpClientSession.callTool`、`McpDynamicToolBridge` 的 `mcpFailure`、`McpResourceFailureFeedback` 和 `ApplicationToolGateway.dispatch` 所在批次结算路径。建议保留已有协议码和业务错误内容，优先让模型读取已结算事实；增加新的 Turn 终态无法解决回填缺失。

## 初次审查的三个判断

1. **单项未知是否必须停整轮。** 活跃轮仍有执行身份与读取权限时，候选方案是按原调用 ID 将未知结果与已结算的兄弟结果交给模型，由模型选择是否只读核查。验收应捕获下一次模型请求，并独立断言原点击只派发一次。权限撤销后应拒绝新的读屏。
2. **`ACTION_FAILED` 应向用户和模型传达什么。** 平台报告失败且效果无法确认时，应同时表达这两项事实。不能仅凭 `FAILED` 提示重试。
3. **循环保护如何影响最终结算。** 可单独记录宿主为何停止继续派发工具，并独立判断最终答复是否正常交付。竞品的循环中断先例和各自边界见[停轮调研](agent-turn-stop-behavior-2026-12-10.md)。
