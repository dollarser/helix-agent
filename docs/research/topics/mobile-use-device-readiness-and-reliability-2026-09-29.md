# Mobile Use：设备就绪、锁屏与后台边界及可靠性优化

> **2026-11-18 适用性校核：**第 1～9 节是 2026-09-29 基线；后续按日期追加的是各候选的研究、失败和验收证据，不能拼成当前全产品通过。当前手机操作契约见[权限 ADR](../../adr/permissions/001-session-authorization.md)与[平台能力](../../architecture/android-platform-capabilities.md)：全局配置与会话选择、实际后端和原调用身份分别判断；旧租约、周期确认、锁屏撤权及未接入截图的描述不再适用。11 月 1 日的停止事实 UI 已由 11 月 16 日精简决定替代，原效果与审计事实仍保留。
>
> 当前任务由用户请求确定，status 只提供事实导航，不授予自主执行范围。设备、项目模拟器、真机与外部服务授权统一按 [AGENTS.md](../../../AGENTS.md#verification-and-device-authorization) 及当前任务；本次文档审查未运行设备、模型或 Release 验收，也未重新核验外链和历史忽略目录制品。

日期：2026-09-29。性质：讨论固化与源码评审；优化项为候选设计，不表示已实现或自动获得实施授权。

> **2026-10-14 承接导航：**本页原文保留早期设备许可和截图判断。后续 [HXA-243](../../completion-records/HXA-243.md)接入原生截图/手势，[HXA-244](../../completion-records/HXA-244.md)将会话授权与运行状态分开，[HXA-245](../../completion-records/HXA-245.md)承接插件浮窗；当前规则查[权限 ADR](../../adr/permissions/001-session-authorization.md)，交付范围查 [status](../../development/status.md)。不要从原文恢复锁屏/断连自动撤权、重复截图确认或“截图尚未接入”的旧判断。跨轮脉络见[演进索引](../../evidence/research-history/architecture-evolution-2026-10-14.md)，未接受的自动解锁等候选没有因整理而启用。

> **2026-09-30 时效与职责说明：**下文保留原核验基线和当时建议，不是实时缺陷清单。后续 [HXA-232](../../completion-records/HXA-232.md) 已取消每十次动作的周期确认，并支持新快照验证后恢复已授权目标；不能继续把这两项作为未修复现状。模型/Harness 职责以 [Harness 第 13.6 节](../../architecture/harness-refactor-plan.md#136-模型与-harness-的职责优化及减法准则) 的目标准则解释：先反馈并自主处理权限内问题，真实授权、业务信息或系统认证才需要用户介入；不把本页“接续”建议扩大成所有失败都必须等待人工，也不为每个错误新增恢复引擎。截图、自动亮屏和新许可策略仍须各自接受与验证，当前实现/验证范围看 status 和具体任务。

本文承接“Helix 能否协助钉钉打卡”“锁屏后能否自动解锁或后台进行”的讨论，并对 Mobile Use 做定向源码核验。**优先建设可解释的设备就绪、动作后核查和用户接续，而不是先做自动输入锁屏密码、无人值守打卡或第二套 Agent 引擎。**

核验起点：当前项目检出分支 `v0.0.3`，HEAD `53beeedfbad96bbe271380c73546111cdbf0c0e6`，另有既存 README 改动。本页描述所读取的源码，不推断手机安装包与工作树一致。本次未执行设备、模型、账号、钉钉业务操作或功能测试。

阅读关系：当前用户任务决定正在做什么，[当前范围](../../development/status.md)提供已实现事实和验证边界；[开发原则](../../development/feature-refactor-strategy.md)决定如何取舍；[平台能力 第 5 节](../../architecture/android-platform-capabilities.md#5-accessibility-自动化)和[权限 ADR](../../adr/permissions/003-dispatch-and-audit.md)规定现行规则；[Plugin 方案](../../architecture/plugin-platform-plan.md)负责扩展归属；[Harness 方案](../../architecture/harness-refactor-plan.md)负责公共执行边界。本文不复制这些完整契约，也不把候选变更写入 accepted ADR。

## 1. 证据口径与讨论结论

| 类型 | 本页如何使用 |
| --- | --- |
| 对话确认的需求 | 用户关心真实手机上的跨应用操作、锁屏后的可用性与后台执行，不仅是工具存在 |
| 当前源码事实 | 由下文 C01–C14 的文件与符号支持；静态核验不等于设备复现 |
| 官方平台事实 | 由 A01–A07 支持；不由竞品演示推导 Android 通用保证 |
| 推导风险 | 明确触发条件与待补反例，不把可能性写成已发生事故 |
| 优化建议 | 给出边界、接线与验收；不自动变成当前 HXA 或修改默认权限 |

### 1.1 固化的产品结论

1. Helix 已有 Mobile Use 的语义树、节点查找与受限动作，可作为**有人监督的界面辅助**基础；钉钉考勤页面、账号及最终业务效果尚未做本次专项验证，不能宣传为已交付的自动打卡功能。
2. “Helix 聊天界面退后台、目标应用在前台”不同于“手机安全锁定、目标应用也在后台”。前者符合跨应用辅助的形态，后者不是给现有点击工具加一个保活服务就能实现。
3. 当前源码在收到 `ACTION_SCREEN_OFF` 时结束自动化会话，安全锁定检查也会结束会话。它是 Helix 当前保守策略，不代表 Android 要求所有计算、文件、网络和 Runtime 工作同时结束。[C01–C03]
4. 解锁资格来自 Android 的认证状态，不来自模型、插件或旧审批。普通公共 API 的“请求解除 Keyguard”不是无凭据解开安全锁。[A01]
5. 非界面工作是否能继续，由原执行 owner、授权、租期、资源及系统运行条件决定；已有任务继续与到点自动启动新任务分别设计。[A05–A06]
6. 后续优先“保留任务进度 → 提示用户恢复设备条件 → 重新观察并继续”；无须认证时的有条件亮屏/解除遮挡，可作为独立增量，不作为后台任务的统一前置。

### 1.2 对上一轮表达的精确限定

“熄屏”不能只用像素是否亮着判断；`PowerManager.isInteractive()`描述设备交互状态，息屏显示或距离传感器会让亮度与交互状态不同。[A02]

“不支持后台界面操作”指当前 Mobile Use 不能把任意隐藏应用窗口当可操作目标，并不意味着所有 Android 组件在锁屏时都无法运行。“可以请求亮屏”也不代表任何后台时刻均能成功启动 Activity。[A03–A05]

当前 `ui_wait` **已经存在**，不能重新登记为“从零增加 UI 等待”。它与尚待实施的通用 `jobs_await` 不同；真正缺的是条件表达、完成原因、控制响应和生产路径验证。[C05–C06]

## 2. 设备状态与运行位置必须分开

### 2.1 设备状态不是一个 locked 布尔值

| 观察维度 | 含义 | 不能据此推导 |
| --- | --- | --- |
| interactive | 设备当前可与用户交互，通常屏幕亮，但不是屏幕像素状态的等价物 | 当前应用已经解锁或目标页面存在 |
| keyguardShowing | 锁屏界面正在显示 | 一定需要密码；显示遮挡与安全认证不是同一件事 |
| deviceLocked | 当前用户是否处于需要认证才能访问应用的锁定状态 | 所有工作资料/目标用户配置也同时就绪 |
| deviceSecure | 配置了安全锁屏方式 | 设备此刻一定已锁定 |
| targetReady | 精确目标应用/窗口可见且可观察，来源和授权匹配 | 按钮点击后业务就会成功 |
| capabilityReady | 插件、服务、会话授权、预算均可用 | 可越过 Keyguard、受保护窗口或业务认证 |

前四项的 API 语义见 A01–A02；后两项是 Helix 建议采用的能力判断。未知、查询失败和不支持不能默认为已解锁。首版以当前受支持的 Android 用户与显示范围为限，不暗示跨工作资料或多用户控制已支持。

### 2.2 四种“后台”

| 运行形态 | 当前/目标边界 |
| --- | --- |
| Helix UI 不在前台，目标 App 已解锁并可交互 | 当前 Mobile Use 的适用方向；仍需有效会话、可观察节点和权限 |
| Helix 活着，目标 App 隐藏在其他窗口后 | 不等于目标窗口可交互；须合法进入目标并重新观察，不能使用缓存 token 盲点 |
| 手机非交互或安全锁定，任务需要 GUI | 当前结束 Mobile Use；候选是保留进度、撤销旧动作资格并等待用户接续 |
| 手机锁定，任务完全不需要 GUI | 可以评估按既有 Runtime 合同继续；不是所有任务已经有后台 owner，更不保证系统永不回收 |

Accessibility 的窗口接口面向可交互窗口，不提供任意后台页面的隐藏遥控；被模态窗口遮挡、输入焦点等情况须按实际窗口处理。[A04]

### 2.3 系统亮屏、解锁请求与业务认证

`setShowWhenLocked()`用于自己的 Activity 显示在 Keyguard 上方；`setTurnScreenOn()`在相应 Activity 可见/resumed 等条件下亮屏。这些不是控制其他应用锁屏界面的通行证。[A03]

`requestDismissKeyguard()`在非安全锁或系统认定可信的状态下可直接解除；否则展示用户认证 UI。请求 Activity 不满足可见条件会失败，Activity 销毁等情况下不能假定回调必达。[A01]

候选恢复流程应处理请求被拒、用户取消、回调缺失、重新锁屏和原任务已结束。通知点击或认证成功只触发**重新准入检查**，不携带新的无限授权。新型锁状态 listener 还需核对 API 等级和所需权限，不能只看方法存在就注册。

不把手机 PIN、图案、密码或验证码交给模型、Skill、日志或记忆；不以 Root/ADB、锁屏覆盖或降低系统锁屏强度作为默认产品方案。重启首次解锁、目标应用登录、人脸/工作资料认证等条件分别处理，不声称解开设备锁就完成了全部业务认证。

## 3. 当前 Mobile Use 的实际结构与已有能力

```text
开发者版应用的显式用户入口
    → AutomationPermissionCenter
    → process-local AutomationSessionManager / ServiceController
    → HelixAccessibilityService

Agent ToolCall
    → 既有 Dispatcher / Policy / Approval / EffectFootprint
    → MobileUsePlugin 的类型化工具
    → PermissionCenterAutomationToolPort
    → 同一平台服务
```

MobileUsePlugin 当前只负责 manifest、PluginOrigin 和工具绑定，不拥有新的 Turn/Goal/规划循环。实际注册 10 个工具：`ui_snapshot/find/click/long_click/set_text/set_progress/scroll/back/home/wait`。[C04–C05]

值得保留的基础：精确允许包、服务授权实时检查、节点 token 的 package/window/generation/fingerprint 校验、动作前重新取节点、30 秒 token TTL、有界节点和文字、敏感目标拒绝、显式停止及取消、统一工具结算。这里的 **AutomationSession 是短时设备操作许可，不是用户的聊天 Session**。[C02–C10]

现行限制是最多 5 分钟/30 次动作尝试，每 10 次要求检查点确认；拒绝和失败的动作尝试也消耗该计数。它不是 Agent 总工具轮数或 Linux Job 租期，`ui_snapshot/find/wait` 的观察调用数也不能直接等同于动作计数。[C02]

本页不把这些数字当行业标准，更不把“按当前设计停止”报告成违反当前契约的 bug。是否调整默认值、检查点和锁屏生命周期，需要独立的产品/权限决定。

## 4. 定向评审发现与优化优先级

优先级是本页建议，不改变现行排期。P0 指先处理执行事实错误风险；P1 指任务可用性；P2 指新增能力或基于测量的策略改进。

| ID | 级别 | 发现 | 性质与建议 |
| --- | --- | --- | --- |
| MU-01 | P0 | 非成功动作一律返回 `sideEffectFree=true`，包括平台动作可能已发出的异常路径 | 源码可确认的过强分类；副作用反例未实测。先补调用前/发出后故障注入与正确 outcome |
| MU-02 | P1 | 熄屏、安全锁定、到期等原因最终可能只显示 `NO_ACTIVE_SESSION` | 缺少可行动诊断；先解释为何停止，再讨论锁屏后接续 |
| MU-03 | P1 | `ui_wait` 是同步 sleep 轮询，仅表达找到匹配节点；到期无独立 reason | 已实现但不足；统一生产等待与测试，区分条件满足、到期、取消、授权阻塞 |
| MU-04 | P1 | 查找会重新抓取并替换全部 token；find/wait 缺失截断与快照来源元数据 | 可能导致旧 token 无效和漏查误判；明确 observation identity，避免只靠 Prompt 补救 |
| MU-05 | P1 | 配置要输入包名，启动结果未被 UI 消费，显示偏底层状态 | 可用性和错误反馈缺口；应用选择、就地修复、停止原因与恢复入口优先 |
| MU-06 | P1 | controller 的全局 monitor 覆盖节点遍历/动作调用；动作 port 不传取消上下文 | 潜在停止延迟，未证明设备死锁；缩短锁范围并保留准入与失效栅栏 |
| MU-07 | P1 | 动作成功只返回 `SUCCEEDED`，未携带动作后的任务证据 | 能力缺口，不是所有点击工具都必须自带业务 verifier；补按需复查及证据引用 |
| MU-08 | P2 | 当前没有 Mobile Use 屏幕截图入口；部分架构文字容易让人误以为已有截图兜底 | 新能力候选；复用 HXA-225，不另建视觉 Provider 或跨 App 截图旁路 |
| MU-09 | P2 | 固定时间/动作上限、检查点与语义词拦截可能给正常任务增加摩擦 | 需测量与裁决；不能以去掉拒绝规则代替产品设计 |

### 4.1 MU-01：失败不等于没有执行

当前链路：[C09、C11]

```text
executeValidated → performAction / setProgress
    → 返回 false，或抛出 RuntimeException
    → ACTION_FAILED / UNSUPPORTED_UI
    → AutomationTools.action(...): Failed(..., sideEffectFree=true)
```

`ToolExecution` 对该字段的契约是“确认本次没有副作用”；Dispatcher 在还有 `maxAttempts` 额度时会据此允许技术重试。异常可能发生在动作进入平台之后，单凭异常类别或没有收到成功回包，不能证明外部操作没有发生。本次没有证明钉钉发生了重复提交，也不声称默认所有调用都会自动重试。

建议按**执行边界**而非简单 status 集合分类：发出前的 token/参数/权限拒绝可以确认未执行；已发出且回包不明时保留未知效果及原调用身份；收到平台成功只代表该动作层结果，不代表业务目标完成。复用既有 `Failed/CancelledWithEffectTruth/TimedOutWithEffectTruth`、audit 与 review 语义，不新增第二个 UNKNOWN 引擎。

动作后异常、取消、超时不得自动重放。先读取可得结果，无法确认则清楚说明；真正重试要基于新观察及正常授权。新测试必须覆盖“fake node 已记下一次动作后抛错”，证明不会被报告为 confirmed side-effect-free。

### 4.2 MU-02：先提供就绪原因，再改变锁屏行为

C01 的非交互事件直接结束 session，C03 的查询返回 `NO_ACTIVE_SESSION`；`lastStopReason` 已有但没有贯穿所有模型输出与 UI。恢复提示主要针对目标变化/检查点，不能准确引导锁屏、过期或服务失联。[C01–C05、C10]

建议复用现有结果模型增加有界诊断投影：服务状态、是否有有效短时授权、设备交互/认证状态、目标窗口、停止/暂停原因、下一步用户动作。只读状态查询不得主动启动服务、申请系统权限或解锁。名称可采用现有工具结果扩展或发现元数据，不为展示状态再创建平行全局 readiness 服务。

现阶段继续遵守锁屏结束许可；**先让用户看到“设备已锁定，当前操作许可已结束”而不是一个无法解释的失败**。后续接续见 第 5 节，需要新的授权与窗口观察，不能复活已清空的许可。

### 4.3 MU-03：完善已经存在的等待，不再另造第二套

生产入口是 `AutomationTools.wait()`：默认 2 秒、100 毫秒轮询，schema 上限 10 秒，受 ToolCall deadline 限制，每轮检查取消；授权/暂停阻塞会立即返回。它到期时仍返回最后一次 `findJson`，通常为 `NOT_FOUND`，没有单列 `WAIT_EXPIRED`，空/无效查询也未在循环前统一退出。[C05]

另一个 `AutomationWaiter` 提供独立枚举和可注入时钟，但本次搜索仅发现其自身及测试引用，生产 `ui_wait` 没有调用它。**不能用这个 helper 的通过情况替代生产等待验收。**[C06、C12]

建议逐步支持节点出现/消失、enabled、字段值匹配、目标窗口到达等封闭条件；先从失败样本需要的条件开始，不一次建设任意表达式 DSL。返回 condition、reason、elapsed、最近有效 observation ref；截断搜索不证明不存在，无法读取界面也不证明元素消失。

优先事件通知加合并/去抖、必要时有界低频探测；事件到达后仍读取和验证事实，不把事件本身当完成证明。使用适合测量经过时间的时钟，避免墙钟调整延长等待，持久授权到期继续遵守其原合同。

当前 `ACCESSIBILITY_AUTOMATION` 在 EffectFootprint 中即使 READ_ONLY 也保守排他。因此不能声称 `ui_wait` 期间其他工具天然可以并行；也不能直接去掉排他标志，因为观察会替换 token。[C11] 如引入 completion 接口，复用 Harness 的相关设计，不要求所有工具先全部异步化。

普通 UI 条件等待仍应短时、有界；等待用户解锁不是把 10 秒改成几小时。不得长时间占用业务 executor、控制许可或全局锁；实际 Binder/节点调用未返回时，不把 coroutine/Future 取消当作底层已结束，不无界补线程。

### 4.4 MU-04：观察身份、查找范围与 token 生命周期

当前 `ui_find` 每次调用 `port.snapshot()`，并不是查询先前模型已看过的不可变树。每次 snapshot 清空旧 token；每次成功节点动作也清空 token。现有工具描述已经提醒用最新 token，但连续多个 find 的结果中，早先 token 仍可能被模型误用。[C05、C07、C09]

同时，snapshot 的结构有 `createdAt` 和 bounds，但模型投影未传出；find/wait 的输出主要是 status/nodes/recovery，没有 package/window/generation/truncated。遍历最多 200 节点、深度 16、字段 256 字符与总 16,384 字符，`NOT_FOUND` 可能只是预算内未找到。[C05、C07–C08]

建议先补 observation identity、有效范围、截断原因与可用字段；不为“看得多”无限增加节点和全文。可以评估在同一有效快照上做有界查找，返回相同 observation ref，避免无必要地重建 token。窗口/来源/内容变化仍须失效，不能静默把旧 token 指到同名新节点。

已有非活动窗口内容事件过滤不应重写；先用弹窗、输入法、动态时钟和局部列表更新验证失效过粗/过细的实际影响。当前 exclusive 调度已限制重叠，不将潜在 token 干扰误报为已经确认的并发越权。

### 4.5 MU-05：由“开发者控制台”变成可使用的能力入口

当前 UI 输入逗号分隔包名；暂停后还需要输入恢复目标。`startSession(...)` 的返回结果未用于显示具体失败，`replaceAllowlist` 与前台启动异常也缺少该按钮内的完整结果反馈；页面循环每 250 毫秒查询，主要显示枚举及 ACTIVE/INACTIVE。[C10]

建议在原应用服务之上提供允许目标的可见 App 名称/身份选择，受 Android 包可见性和已有授权范围约束，保留包名高级输入，而不是要求所有用户知道钉钉包名。选择应用不自动开始任务或授予全部页面权限。

显示服务未开启、已开启未连接、设备未就绪、授权到期、待用户确认及启动被系统拒绝，并提供一个相应入口；保留通知/页面“立即停止”。使用生命周期感知的状态投影，避免单纯高频轮询。不得因 UI 正常刷新而重新开始 Mobile Use 或隐式延长许可。

恢复请求绑定原任务与当前短时许可/暂停版本；到期后重新授权，跨聊天会话不得借用旧任务的接续意图。当前 port/短时 session 不含完整聊天域，这是分层优点；绑定责任应放在可信应用装配/治理，不把整个 ChatService 注入插件。此处是必须补验的边界，不是本次已经证明跨会话越权。

### 4.6 MU-06：停止响应需要独立检查

C03 的 `snapshot/performNodeAction/performGlobalAction/stop` 共用对象 monitor，前几项在锁内调用平台服务。节点遍历或平台调用变慢时，停止和状态查询可能排队。`ui_wait` 的 sleep 本身不在这个 monitor 内，不能误写成“等待全程持锁”。[C03、C05]

建议短临界区捕获有效 session/取消 epoch，平台调用在受限通道执行，发布前复核 owner；关闭新动作准入与等待在途调用返回分别报告。必须保留精确目标和取消线性化点，不能为了减少锁就允许 stop 之后启动新动作。迟到事件不能恢复旧 session。

本次未测得 ANR、死锁或具体取消延迟，因此以注入慢节点/晚到回包的测试先证伪，再决定改造范围；不先承诺固定毫秒数。

### 4.7 MU-07：观察—动作—复查，而不是点击结束即任务完成

`SUCCEEDED` 对应平台操作返回；现行权限 ADR 已明确滑块动作成功也需要独立效果观察。[C09、C14] 建议复用这一原则：写入表单后读取字段、提交后检查业务回执/记录、页面跳转后核对目标；不要求每个动作都强制再调用一次 LLM 或获取整屏截图。

按需支持相同观察契约的后置条件，结果分别表达动作是否发出、是否被平台接受、是否观察到预期变化。任务目标仍由模型结合证据判断；不恢复所有 Goal 强制 verifier，不读取评测隐藏答案。

钉钉“按钮可点击”“动作已接受”“考勤记录成功”是三个不同结论。收到失败或网络超时时，先核查记录，再决定下一步，不能仅凭没看到成功提示重复提交。

### 4.8 MU-08 / MU-09：截图与授权摩擦是不同工作

目前 XML 未声明 `canTakeScreenshot`，工具列表没有截图入口；已有 `view_image` 与 browser_screenshot 不等于获得手机屏幕。[C04–C05、C13]

截图候选优先走 Android 官方能力：API 30+ 的屏幕截图和 API 34+ 的窗口截图各有支持条件。窗口模式可减少无关界面及覆盖层影响；不支持或受保护窗口明确返回原因，不旁路 `FLAG_SECURE`。API29 不因此获得同等能力，MediaProjection 如另行采用必须独立处理其授权和生命周期。[A04]

树与图像不是原子一致的天然快照；应关联 window/generation、采集区间与内容 hash，发生变化就拒绝错误配对。复用 HXA-225 的 typed VisualArtifact、来源/披露、归一化与预算；截图不用 Base64 普通文本，不长期保存全部屏幕或用户认证内容。

固定 5 分钟/30 动作/10 次确认能限制运行，但可能在长任务和模型延迟下过早中断。先测到期、checkpoint、stale token、拒绝原因及人工步骤，再评估用户可选的有界任务许可、独立持续时长/动作预算与更有意义的检查点。不把参数增大等于可靠性提升。

敏感词检查中的 send/publish 等也可能挡住合法用户目标；同时换个文案又不构成完整安全识别。后续可评估“确定高敏硬拒绝、其他明确业务效果按现有会话规则处理”的分类，不由模型自报低风险，不一刀切删除所有限制。**这些都是权限设计变化，本文不修改现行规则。**

## 5. 建议的设备接续合同

### 5.1 复用现有领域，不新增锁屏版 Turn 状态机

```text
已有任务需要 GUI
  → 查询即时设备/服务/授权/目标状态
  → 就绪：按原工具入口执行
  → 设备未就绪：记录阻碍与进度，停止 GUI 新动作准入
      → 释放观察/等待资源，撤销旧节点与旧操作许可
      → 以已有用户交互/结果入口提示
      → 用户恢复设备条件并明确继续
      → 当前任务仍有效？重新授权/准入 → 新观察 → 模型按事实继续
```

若原 Turn 仍存活，只能在其仍合法的交互/预算边界继续；若已终结或进程死亡，使用 existing successor Turn admission。两种情况都不复活旧 coroutine、旧 token 或过期审批。缺少合适的交互接线时保留为明确的待续任务，不临时添加隐藏模型轮询。

### 5.2 持久事实与可丢状态

| 保存/复用的领域事实 | 不恢复为有效权限的旧运行内容 |
| --- | --- |
| 会话/任务身份、目标、截止或有效时间、已知进度、最后确认的动作/业务回执 | AccessibilityNodeInfo、节点 token、旧窗口句柄 |
| 阻碍类型、原调用与不确定效果、产物引用 | 旧 AutomationSession 的启动资格、缓存系统权限 |
| 用户继续/取消的回执与归属 | 旧 Activity、Future/coroutine、预存下一个检查点确认 |

优先复用已有 Turn/消息/Goal/用户输入及审计存储，只为无法表达的真实新事实增加最小字段；不能因为要提示“解锁后继续”就新建一套 Job、恢复和工作流表。

### 5.3 等待、过期与触发

“设备恢复事件”只刷新就绪事实，默认不调用模型、不重新创建许可。通知点按也要核对任务是否被用户取消、替代或已完成，并拒绝旧通知重放。锁屏通知默认不展示账号、页面文字和考勤明细，解锁后再显示相关内容。

待续意图必须有有效范围与到期处理。考勤时间已过时，不在几个小时后自动执行原“现在打卡”；向用户说明并重新确认有效目标。有效期由对应产品任务决定，不在本页虚构统一时长。

无安全认证需求时的主动亮屏/解除遮挡，需要用户事先开启相应行为，并通过当前系统准入；失败则回到用户接续，不循环申请、不无限持 wakelock。用户恢复认证不是对新包、新业务动作或新截图披露的一揽子批准。

### 5.4 非 GUI 任务继续的边界

Mobile Use 许可结束不应被定义为取消所有无关执行；但依赖它的后续步骤也不能伪装可继续。是否允许其他工作运行，还要满足既有调度、资源、授权和预算规则。

既有 Runtime Job 可以按原 owner 合同继续、到期或结算；没有后台 owner 的普通同步工作不能因锁屏被临时“升级”。前台服务只是系统运行机制之一，既不保证常驻，也不保证网络/传感器始终可用。[A05–A06]

定时触发、Job 完成唤醒、设备解锁接续与 GUI 等待分四项设计。新增定时能力继续归候选索引中的 Schedule/Channel，不借本页自动立项。

## 6. 钉钉场景的能力与验收边界

### 6.1 首先验证有人监督的一次任务

建议最小场景：用户已登录并打开目标考勤页面，明确允许读取；先检查能否观察账号上下文、今日状态、正确按钮及可操作性，不提交。只读成功后，另按实际任务指令与会话授权评估写入操作。

如页面要求定位、指定网络、拍照、人脸验证或其他业务资格，照常满足。模型不能替用户取得身份资格，也不能将企业数据查询/上传接口未经核实地当成员工手机打卡接口。本次没有重新验证钉钉企业配置、API 或业务条款，不作接口可用性承诺。

不预装一个把任意考勤页面视为相同按钮的脚本。可在真实轨迹证明有复用价值后使用 Skill 描述流程和核查点；Skill 不扩大权限，不包含密码，也不把同名按钮当相同业务目标。

### 6.2 三种输出必须区分

| 结果 | 可以对用户说什么 |
| --- | --- |
| 已定位按钮，尚未执行 | 找到候选操作，尚未提交 |
| 平台接受动作，但没有确认业务记录 | 操作已发出，结果待核查；不盲重试 |
| 读取到可信的本次成功回执/状态 | 在证据覆盖范围内确认本次结果 |

打卡次数多、工具调用多、Turn COMPLETED 不能替代业务 oracle。后续真实测试应限定指定账号/企业/设备与用户授权，不在文档任务中操作真实记录。

## 7. 与当前重构的关系及建议实施顺序

| 切片 | 建议范围 | 退出条件 | 与主线关系 |
| --- | --- | --- | --- |
| MU-A：事实正确性 | MU-01，启动失败与停止原因反馈，生产 wait 测试缺口 | 未发出/已发出/未知不混淆，等待分类准确；关键反例有测试 | 可按独立缺陷任务收口，不要求先完成全部 R1/R2；不借此重写 Engine |
| MU-B：可用观察闭环 | MU-03～07 中最小范围：就绪投影、查找元数据、目标恢复、动作后核查 | 完成一个合成跨 App 任务及锁屏阻碍提示，不再靠猜 token/包名/状态 | 使用 R1 绑定与既有平台 adapter；具体接线避免与 R2 并行冲突 |
| MU-C：用户解锁后接续 | 第 5 节；许可过期后重新准入、通知与旧回执失效 | 旧 token/旧许可不恢复，任务不丢、无后台模型轮询或重复动作 | 新生命周期行为先更新所属权限/Agent 决定；不作为 R1 完成条件 |
| MU-D：按需截图 | MU-08，限定支持 API/窗口/隐私与图像预算 | 合成像素任务及受保护窗口拒绝分别通过 | 复用 HXA-225，无须先做通用 Observation 平台 |
| MU-E：策略和高级自动化 | 预算/checkpoint 调优、有条件亮屏、定时/脚本等 | 有真实收益与明确权限/平台范围 | 独立接受，不是所有前述工作的前置 |

R1 继续是已有授权的下一实施任务；本页提出的缺陷修复建议和功能切片并未自动进入执行。依赖满足、文件不冲突的局部工作可以独立开展，不能让所有优化都等待一轮更大的架构工程。

本专题停止条件：受监督的语义自动化能解释就绪状态、正确发出动作并核查结果；设备条件失效后不丢任务意图、不重复执行；当前边界有测试。达到后转入真实任务改善，不无限扩展多设备、通用脚本、自动登录或独立 Runner。

## 8. 验证矩阵与度量

下表是后续验收要求，本次未执行。复用 C12 的现有测试与合成 App，旧测试继续覆盖当前契约；新策略接受后再替换相应断言，不为“通过”删除保护。

| 组 | 需要验证的边界 | 独立判据 |
| --- | --- | --- |
| V01 | interactive、仅 Keyguard、安全锁定、状态读取失败 | 原因准确；不把屏幕亮等于已解锁，不把 unknown 放行 |
| V02 | 熄屏/锁屏与准备执行竞争 | 新动作准入关闭；在途调用如实结算，不报未发生 |
| V03 | 点击前失败、发出后异常/超时、平台接受但业务失败 | 仅真正未发出可 sideEffectFree；无重复提交 |
| V04 | 慢 snapshot/Binder，用户停止与迟到回包 | 停止入口可响应；旧回包不能重新启用或发布新 token |
| V05 | 生产 ui_wait 找到/到期/取消/无效条件/授权暂停 | 用生产 executor 验证；无 sleep 盲等用户，无错误成功 |
| V06 | 新快照替换、并列查找、同名节点、截断列表 | token 归属准确；截断 NOT_FOUND 不被解释为绝对不存在 |
| V07 | 用户接管、目标跳转、检查点确认 | 不扩大允许包；旧确认/不同任务/会话拒绝复用 |
| V08 | 解锁通知被重复点击，原任务已取消/过期 | 不执行旧任务；重新观察和准入 |
| V09 | 进程死亡、重启、旧 AutomationSession 丢失 | 复用原事实并经 successor admission；不恢复旧运行句柄 |
| V10 | GUI 受阻时原后台 Job 仍在运行 | 许可边界互不伪造；Job 仍按原租期/owner/结果结算 |
| V11 | 截图不支持、secure window、窗口/像素不一致 | 明确拒绝/不支持，不发送混配图片或旁路保护 |
| V12 | 屏幕采集到模型发送间撤权/换会话/切模型 | 来源和披露重检，无缓存批准跨目标复用 |
| V13 | 系统设置启动失败、服务 enabled-disconnected、非法包名 | 就地可解释、当前输入保留、不抛异常退出页面 |
| V14 | consumer/developer 与未就绪插件发现 | 支持范围准确；只读查看状态不启动服务或模型 |
| V15 | 合成考勤/表单任务与后续指定真实场景 | 动作接受、业务结果、人工介入分别记录；不使用隐藏判分答案 |

设备需当前明确授权，API/渠道/用户配置与模型能力分别记账。官方 UI Automator 的等待和状态断言可作为测试机制参考，不把 instrumentation/ADB 的能力当成普通生产 App 天然拥有的权限。[A07]

优先度量：业务成功率、假成功声明、首次故障位置、stale-token 比例、等待到期/无效轮询、人工恢复步骤、许可过期与 checkpoint 触发数、停止响应及快照时延、节点/图像输入量。对同模型、同任务、同预算做配对比较；不预设“加截图/加预算就提升 X%”，也不把已有 Benchmark 的环境 ERROR 直接归因为 Mobile Use 缺陷。

## 9. 本次证据目录

### 9.1 仓库源码与现行记录

行号是本次读取位置，后续以符号检索为准。下列链接不是宣称所有相关测试已经运行。

| 编号 | 文件与定位 | 本次支持的事实 |
| --- | --- | --- |
| C01 | [HelixAccessibilityService.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/HelixAccessibilityService.kt)，31–64、94–125、197–226 | 非交互即停；安全锁检查；FGS、expiry 和停止通知 |
| C02 | [AutomationSessionManager.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationSessionManager.kt)，65–70、160–238、244–249 | process-local 许可、到期/停止/检查点、5 分钟/30 动作 |
| C03 | [AutomationServiceController.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationServiceController.kt)，65–170、194–273 | 同步锁、启动回滚、恢复、停止与结果投影 |
| C04 | [MobileUsePlugin.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/MobileUsePlugin.kt)，14–46 | host-native 插件装配，无独立 AgentLoop |
| C05 | [AutomationTools.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationTools.kt)，52–64、76–242、279–302、332–418 | 生产工具、wait、元数据投影、失败分类与 schema |
| C06 | [AutomationWaiter.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationWaiter.kt)，7–49 | 独立轮询 helper；不等同生产 wait |
| C07 | [AutomationSnapshot.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationSnapshot.kt)，37–77、120–185 | observation 字段、token 替换/失效与 TTL |
| C08 | [AutomationSnapshotEngine.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationSnapshotEngine.kt)，109–170、184–261、303–307；[AutomationFinder.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationFinder.kt)，4–37 | 截断、敏感/无树拒绝与查找范围 |
| C09 | [AutomationNodeActionExecutor.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationNodeActionExecutor.kt)，12–49、86–116；[AutomationActions.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationActions.kt)，83–185 | 动作前复核、发出后异常折叠与敏感词规则 |
| C10 | [AutomationModule.kt](../../../app/src/developer/kotlin/com/hilex/app/automation/AutomationModule.kt)，54–79、92–179；[AutomationPermissionCenter.kt](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationPermissionCenter.kt)，27–107 | 手动包名、轮询状态、启动/恢复 UI 与实时系统授权 |
| C11 | [ToolExecution.kt](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/ToolExecution.kt)，83–107；[ToolDispatcher.kt](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/ToolDispatcher.kt)，285–323；[EffectFootprint.kt](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/EffectFootprint.kt)，71–118 | 零副作用语义、条件性重试与 Accessibility 排他 |
| C12 | [AutomationToolsTest.kt](../../../extensions/mobile-use/src/test/kotlin/com/hilex/extensions/mobileuse/tools/AutomationToolsTest.kt)，49–60、128–136；[AutomationActionsTest.kt](../../../extensions/mobile-use/src/test/kotlin/com/hilex/extensions/mobileuse/automation/AutomationActionsTest.kt)，404–455；[AutomationServiceDeviceTest.kt](../../../extensions/mobile-use/src/androidTest/kotlin/com/hilex/extensions/mobileuse/automation/AutomationServiceDeviceTest.kt)，364–448 | 暂停恢复、helper 等待、预算和息屏停止已有测试入口 |
| C13 | [无障碍服务 XML](../../../extensions/mobile-use/src/main/res/xml/helix_accessibility_service.xml)，1–8；[视觉使用](../../product/image-reading.md) | 当前未声明屏幕采集能力；HXA-225 是可复用视觉通道 |
| C14 | [权限 ADR](../../adr/permissions/003-dispatch-and-audit.md)，14–20、46–52；[候选索引](../../development/candidate-decisions.md) | 现行权限/恢复决定与未排期范围 |

原读取哈希清单保留在本文件 Git 历史；本文保留核验基线、源码入口和分项结果，不维护当前工作树哈希清单。

### 9.2 本次外部核验

访问日期均为 2026-09-29，只引用官方平台与测试资料。本次没有重新评价各竞品版本或钉钉企业业务资格。

| 编号 | 一手来源 | 支持范围 |
| --- | --- | --- |
| A01 | [Android KeyguardManager](https://developer.android.com/reference/android/app/KeyguardManager) | 锁定/安全配置/Keyguard 区别，解除请求与用户认证，Activity 前提和 listener 权限 |
| A02 | [Android PowerManager](https://developer.android.com/reference/android/os/PowerManager) | interactive 与屏幕状态的区别；息屏事件和省电限制 |
| A03 | [Android Activity](https://developer.android.com/reference/android/app/Activity) | setShowWhenLocked、setTurnScreenOn 的自身 Activity 条件 |
| A04 | [Android AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService) | 可交互窗口、节点可能过期；API30/34 截图、capability 声明与 secure window 错误 |
| A05 | [Activity security / BAL](https://developer.android.com/guide/components/activities/secure-bal)、[FGS 后台启动限制](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) | 运行服务和启动可见界面是分别受限的动作；例外要按实际场景判断 |
| A06 | [Doze / App Standby](https://developer.android.com/training/monitoring-device-state/doze-standby) | 非界面后台任务仍受系统调度、网络及资源限制 |
| A07 | [UI Automator](https://developer.android.com/training/testing/other-components/ui-automator) | 测试侧等待、跨应用操作及状态核验；不是生产权限授权 |

**结论：Mobile Use 需要优化，但重点是把现有能力做成可解释、可恢复、可核查的任务闭环。默认自动解锁、全天候保活和无人值守业务提交不是当前缺陷修复的同义词。**

<a id="mika-automation-review-2026-11-01"></a>
## Mika 自动化源码复核（2026-11-01）

本轮由 Owner 授权调研并针对性优化。只读检出 [Mika 5f630d9765038fa5178f3d7687a3cf5c22fbcfb4](https://github.com/wangzan101/Mika/tree/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4)，未运行其脚本、安装 APK 或授予系统能力。根 LICENSE 为 Apache-2.0，NOTICE 保留作者归属；第三方运行时有各自许可，不从参考仓库搬运代码或二进制。本轮独立调整 Helix 已有观察逻辑。

| 维度与 Mika 源码证据 | Helix 当前实现与取舍 |
| --- | --- |
| [ChangeWait](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/phone/a11y/ChangeWait.kt)：事件安静、树变化及帧稳定，400ms quiet、2.5s cap，避免过早判无变化 | `AutomationPostActionObservation` 已通过 `AutomationWaiter` 对 set_text/scroll 在原 deadline 内最多观察 1 秒，200ms 稳定再附状态。真实差距是持续动画/源截断时丢弃最后一次有效观察。本轮保留有界新状态并明确 UNSETTLED，模型据此选择等待、定位或继续；不加固定动作延迟、自动重试或像素采集权限。 |
| [ActionEffect](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/core/src/main/kotlin/com/wangzan101/mika/core/uistate/ActionEffect.kt)：结构差异、输入读回、切应用、treeBlind 与加载信号 | Helix `AutomationToolOutcome` 已保留 DISPATCHED/UNVERIFIED 与不确定效果，不能把 Mika 的 done 启发式当业务成功。本轮保留该事实语义。输入去掉全部空白再比较不适用于任意文本，不照搬。全面动作前后采样增加调用与 token 生命周期复杂度，未引入。 |
| [AndroidScreen.resolve](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/phone/a11y/AndroidScreen.kt#L1516)、同目录 NodeIds 与 core/uistate/RefStabilizer：snapshotId、节点刷新、特征唯一重定位 | Helix `AutomationNodeActionExecutor.validateObservedTarget` 已核验包、窗口、generation、fingerprint；新观察替换 token，动作失效旧 token；`AutomationClickMatchExecutor` 支持当前唯一 selector 原子定位。已有安全边界与恢复路径，不为复用旧编号引入另一套自动重定位。 |
| [TaskRun](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/task/TaskRun.kt#L838)：finally 释放显示/监听资源，NonCancellable 清理；664、717 行显式 reviewFinalAnswer=false | Helix Durable Turn、UNKNOWN、原调用身份及取消后容量释放已有独立契约。本轮观察取消不得抹去派发事实或发布迟到 token，不迁移第二套任务循环，也不声称 Mika 已启用最终独立核查。 |
| [ApprovalPolicy](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/core/src/main/kotlin/com/wangzan101/mika/core/action/Approval.kt)：payment 决定 Ask/Deny，其余 Allow | 与 Helix 用户会话授权不是等价模型，不能作为授权来源。保留用户控制的能力与范围，不添加任意业务流程限制。 |
| 同目录 AndroidScreen、shell/display 及 TaskRun 的后台显示 owner | 无线调试与虚拟屏有额外权限、设备/焦点/生命周期成本，不作为小型可靠性优化引入。本轮不新增 root、Shizuku、ADB 网络或无障碍授权。 |

采用的改动限于 `AutomationPostActionObservation`、模型工具说明及回归覆盖：只有最后一次读取成功、快照存在且未暂停，调用未取消且原 deadline 未过期，才附 UNSETTLED 状态。输出仍有节点数/字节预算及 truncated 标记；缺失节点不能证明目标不存在。其 token 与普通快照一样，在执行时重新核验，连续变化仍可能使之过期，模型可使用 fresh selector 或再观察。UNSETTLED 不证明输入无效，不证明稳定或业务成功，也不触发重放。当前窄改动不解决纯视觉定位、云端模型效果或任意后台执行。

### 2026-11-01：Owner 追加后台屏与 sandbox 接入实现授权

上一节是先行窄改动的边界；Owner 随后明确要求实现后台虚拟屏，再补脚本统一工具桥、Skill 脚本入口和实际生命周期差距。仍以同一固定 commit 只读源码作证据，不运行 Mika、不搬二进制或源码。

| Mika 实现证据 | Helix 实际差距与采用方式 |
| --- | --- |
| [BuiltinShellManager](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/phone/setup/BuiltinShellManager.kt)、[AgentDisplay](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/phone/display/AgentDisplay.kt)、[ShellService](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/phone/shell/ShellService.kt)：shell helper、Surface/ImageReader、display launch/input | Helix 已有 Shizuku UserService 和特权语义后端，复用而非新增无线 ADB 协议。用户选主屏/后台屏；`ShellBackgroundDisplays` 绑定会话 owner 和随机 displaySession，帧/窗口/节点/坐标一致路由。旧 token 不跨 Turn/屏幕复用，后台能力失败不退到主屏。Android 14+ 读取实际焦点 flags，旧版本报告降级；同 App 数据共享，主屏占用由显式用户选择移动。无 ALWAYS_UNLOCKED 或锁屏认证绕过。 |
| [SandboxTools](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/core/src/main/kotlin/com/wangzan101/mika/core/cap/sandbox/SandboxTools.kt)、[SandboxBridge](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/app/src/main/java/com/wangzan101/mika/cap/sandbox/SandboxBridge.kt)：随机 socket/token 与同任务 SubActions | Helix 原有 PRoot/QuickJS、Jobs/PTY、流日志/恢复和产物，无须重写。实际缺口是脚本回调统一工具。新增 `HostToolBridge` 与执行期 socket/Binder 接口，经原 ApplicationToolGateway/Dispatcher/批准/审计；注册表决定工具集合，不硬编码 Mobile Use。原 session/Turn、取消、deadline、display 选择仍由宿主绑定；脚本身份字段不采信。默认 isolated JS 不转 native。 |
| [ScriptManifest](https://github.com/wangzan101/Mika/blob/5f630d9765038fa5178f3d7687a3cf5c22fbcfb4/core/src/main/kotlin/com/wangzan101/mika/core/knowledge/ScriptManifest.kt)：脚本发现和 needs | Helix 原可发现 scripts 文件但资源读取只含 references/assets，也无运行入口。补 `skills_scripts`、有界脚本读取、固定快照检查及 `skills_run` 现有运行器入口；运行前真实依赖探测，清单声明不是已满足。Skill 资源复制到该 Job 私有暂存，真实工作区不复制，不将源快照变成可写运行目录。 |
| Mika 取消/进程处理与输出机制 | Helix 已有 process group、持久 Jobs 与 UNKNOWN 恢复。针对实际启动竞态复用 `awaitPtyProcessIdentity` 等待原 unreaped PID 身份，先启动 stdout/stderr drain；仅补桥凭证跨块/截断脱敏。取消后保留已发动作真值，断连/进程死亡不自动重放，不声称 PRoot 提供强隔离。 |

设计变更分别记入 Permissions、Runtime/QuickJS、Terminal/Jobs、Skills 现有 ADR。最终收据才可证明实际通过范围，编译或中间失败不代表设备验收。

### 设备接续与界面回归要点

人工交回应留下持久停止事实。后台显示启动后核对实际窗口、帧和输入效果。若原 helper 断开，原显示的操作保持效果未知，不自动切换后端重试。浏览器任务新标签保留用户当前选择，未选中页面按实际窗口尺寸建立独立视口。

压力场景应分别覆盖持久会话重启、跨历史搜索、图像解码和实际文件预览。最近 Turn 已终止时允许查看产物。异步入口改变回答行高后仍应能返回真实末尾。创建、导入或下载 Skill 走正常文件工具和预览安装流程，并核查固定内容身份、会话启用和资源读取。

后台投影现在按原候选集合批量读取会话/Goal 标量和审批 `EXISTS`，避免逐项加载工具参数；500 仅为 SQLite 分批绑定大小，不裁剪任务数量。沿用同一事务、排序、领取/审批/停止事实与原授权路径；排队刷新复用 `refreshScreen` 已有的后台刷新。

帮助 manifest 和中英文索引此前给相对文件目录的路径，实际资源 API 却要求 Skill 根路径；现统一给出含 `references/` 的可直接使用值，回归直接读取每个公开路径，不在测试端偷偷补前缀。预览说明明确返回安装 hash，发现说明区分草稿与已注册快照。

Owner 明确取消开发测试的人为请求次数和时长上限，允许按需使用项目已配置模型服务；该约定写入项目 `AGENTS.md`，不创建自定义 rule，也不改变产品权限或泄露凭据。真实模型夹具取消专项次数、时长和工具总数限制；发送前仍校验固定服务与本任务身份，结束后关闭持久门禁并停止任务。仅离线超时回归保留有界模式，用于验证超时、停止和进程恢复边界；新增回归确认无界模式跨过旧阈值后仍可发送、关闭后仍拒绝。

Owner 指出问题不限会话工具：新功能反复附带自明说明、泛化提醒和重复状态。根 AGENTS.md 现将默认文案约束放在全局规则，现有 acceptance-closeout Skill 补设计、实现和验收时的逐条判断与正反例；不另建专项技能。此次代表性清理覆盖工具卡、结果检查器、停止摘要、插件选择、模型目录/配置和记忆页，保留具体错误、权限后果、外发记忆说明和未知效果；未逐页审计整个产品。

工具分组此前以 ModelCall 消息序号为边界，常见每次回复只调用一个工具的轨迹无法合并。现允许同一 Turn 的相邻已完成调用跨模型回复折叠，仍保留可见消息与需关注状态，展开顺序和原调用身份不变；常规完成不再逐条附加业务核验标语。真实 Qwen 自有合成历史的只读复核与本地确定性 Engine/Dispatcher 事件验收分开记录，后者不算新真实模型样本。

### 2026-11-04：后台屏可见预览补齐

重新核查 Mika commit `0091d2d67b541a417df913a23fefbb8e3a04e4a7` 的 [AgentPip](https://github.com/wangzan101/Mika/blob/0091d2d67b541a417df913a23fefbb8e3a04e4a7/app/src/main/java/com/wangzan101/mika/ui/AgentPip.kt) 与 [AgentDisplay](https://github.com/wangzan101/Mika/blob/0091d2d67b541a417df913a23fefbb8e3a04e4a7/app/src/main/java/com/wangzan101/mika/cap/phone/display/AgentDisplay.kt)：聊天页可拖动、点开查看的只读预览与后台 VirtualDisplay 是两层实现。Helix 此前仅有后台执行、生命周期文字与工具截图，不能据此声称已有实时小窗。本次独立实现聊天页预览，复用 Shell 帧缓存、原 owner 和授权校验；未复制参考项目代码或引入其运行时。权限及生命周期见 [ADR](../../adr/permissions/001-session-authorization.md#decision-history--2026-11-04聊天页后台屏实时预览)。

### 2026-11-04：手机操作工具契约与后台屏生命周期复核

对照 Mika `0091d2d67b541a417df913a23fefbb8e3a04e4a7`，本轮采用其观察、执行、效果分层思路，复用 Helix 既有工具发现、脚本桥和 `skills_run`，不复制另一套 Agent 循环或短序列执行器。此前真实酷安轨迹未出现 `tools_search`，不足以认定发现缓存丢失；多屏收集与新的批操作工具暂未引入，未声称性能收益。

实际差距是工具可见契约不一致：`ui_find(scrollable=true)` 已有实现，离屏提示却否认该参数；现与 schema/解析/帮助统一，并补可编辑过滤。节点公布实际支持的滚动方向，工具支持明确上下左右，避免将泛化 forward 当作垂直滚动而切换横向分页。点击前的同窗口内容变化与遮挡分别反馈，不再统称目标切换；DOWN 后失去确认仍为 UNKNOWN，不自动重放。成功派发保留未验证效果的结构化事实，但移除重复说明。

Android 公开 VirtualDisplay 不设置 DESTROY_CONTENT_ON_REMOVAL 时，正常释放可将标准任务迁回主屏；迁移也可能改变焦点。实现检查迁移与恢复原焦点，边界见 [授权 ADR](../../adr/permissions/001-session-authorization.md#decision-history--2026-11-04后台屏初始模式与任务保留)。 [Android DisplayManager](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/hardware/display/DisplayManager.java)

### 2026-11-04：酷安 FocusEvent ANR 的进一步归因

ANR 堆栈可用于区分主线程等待 RenderThread、模拟器图形通道阻塞和应用渲染负载。单份栈不能确定宿主 GPU 或并行构建是根因。[Android ANR 诊断指南](https://developer.android.com/topic/performance/anrs/diagnose-and-fix-anrs)

按 [Android am 文档](https://developer.android.com/tools/adb#am)，`-W` 等待启动完成；它与现有工具只确认派发、后续另行观察的语义不一致。此次最小产品修复分离系统启动确认与首帧等待，保留明确错误否定、原 deadline/取消、原显示/组件绑定及 UNKNOWN 边界；不将其当作历史 GPU 通道 ANR 的修复。

图形通道阻塞与独立导航等待超时需分别诊断。环形缓冲缺失起点、PID 采样中断或无权读取实时 PSI 时，不能把缺项解释为零压力。

### 2026-11-04：有序收尾的断连与历史耗时复核

插件指引要求核对所报名称、数字和单位，只引用当前观察中的内容。

后续修复由原资源所有者记录有界任务检查点，在原 helper Binder 死亡后最多五秒内尝试一次焦点清理；重新核验原授权、解锁、原显示已消失及当前任务顺序，仅恢复仍适用的原主屏任务，不重放旧工具或创建后台屏。分别覆盖原宿主存活与宿主、helper 同时退出的情况。

Owner 接受宿主与原 helper 同时退出后，Android 将原应用迁回主屏并改变焦点的表现为合理情况；该边界不再列为待修复缺陷，不为此增加常驻监控。

### 会话管理与成果入口

聊天页的项目、目录及会话成果汇总通过已有管理入口按需打开。

全局规则补充可执行下一步、优先现有设置／详情／三点菜单、适用时使用短暂提示或弹窗，同时保留持续风险和恢复的可发现性。现有验收 Skill 补充默认页与展开页分别评审、按组件角色检查不存在或位置归属，以及新草稿、已有对话、实际完成工具成果的产品路径；不增加机械文案黑名单或另一套 UI 解析器。新增本地确定性模型经真实 Engine／Dispatcher 写文件的界面测试，检查会话级成果汇总按需打开并读取实际内容；项目测试改走顶部设置，覆盖取消、选择、创建、目录切换、重建和输入附件保留。

Owner 指出成果入口随空列表消失，并要求统一优化。成果导航固定留在会话管理，空草稿也能进入；打开时切换到独立面板，避免管理抽屉与成果抽屉叠放，读取中、空列表和失败／重试分别呈现。设置按会话、工作上下文、权限与扩展组织，统一摘要行；模式可直接选择，权限一次进入完整编辑器，目录技术说明按需查看，具体失效仍可见。模型管理只保留选择器入口，重命名统一到管理菜单并保留草稿改名；任务进度归入本会话任务。输入区原有发送前快捷操作保留，不往聊天页增加元数据或设置按钮。

复跑确认一个实际持久化边界：草稿的模型偏好仍可能引用已删除来源，UI 只能显示模型失效，插入会话却因外键失败而无法打开权限配置。修复在同一元数据事务中按已存在的会话 FK 删除语义处理：来源已删除时保存空 providerId，保留原 modelId 以继续报告 SOURCE_DELETED；现存但未测试／暂不可用的来源不被清空，不猜测替代模型。会话设置可以保存，生成仍走既有绑定校验并要求重新选择来源。新增真实 Room 回归分别覆盖现存来源保留与删除来源后的元数据、控制配置和错误事实。没有新增模型请求或权限绕过。

Owner 要求删除会话模型选择器重复的“管理对话模型”，保留未配置来源的首次使用快捷入口；图片和文件合并，连续转写移到麦克风模式选择。后续明确保留加号中的专家、插件入口，删除会话设置里的对应重复项。技能两处实际用途不同：加号准备当前消息的显式激活，设置开关控制会话可用性，因此保留并分别命名“使用技能”“会话技能开关”。菜单总标题改为“添加”，持续选择归入“本会话能力”，避免把插件或专家误述为当前消息的一次执行。官方竞品依据和采用边界见 [Skill ADR 的本次决策](../../adr/skills/001-authoring-and-installation.md#decision-history--2026-11-05调用与持续可用性分层)。未新增生产子 Agent 或一次性专家角色覆盖。

Owner 报告更新后登录不可用时误报来源删除，重新选择又被拒绝为模型／思考配置变化，并指出错误旁重复新增模型入口。隔离 Room 用例复现：来源存在但展示行为空时被误判删除；已退出登录的内置来源也被误判删除。投影改用持久配置判断存在性，认证与真实删除保持区分。保存原先用可显示模型构造预期快照，丢失已删除来源后保留的 modelId 或不可显示的 providerId，导致真实原绑定与空 UI 值比较失败；现会话状态单独投影原始绑定与 reasoning，两处选择器据此保存，保留真实并发变更、会话切换、运行中、目录资格与思考强度检查。错误文本保留，重复按钮与其专用回调、资源删除，原模型入口仍可打开。具体契约见 [Provider ADR](../../adr/provider/001-models-and-connection.md#decision-history--2026-11-05恢复后模型选择使用原始绑定事实)。

Owner 要求参考主流 Agent 优化会话、项目和工作目录的关系。沿用工作目录、项目归属和文件权限各自独立的契约；没有项目也可使用独立或已有目录，项目只提供新会话的默认目录，已有会话可显式更改后续请求的起点，不移动旧文件、不改项目归属、不自动扩权。选择器从当前目录打开并保存浏览位置，增加项目目录快捷选择；项目目录与独立目录可以互切，项目编辑也从已选目录开始。设置中以可读的会话／项目目录标签替代常态内部资源 ID，资源身份、用途和切换后果放在现有位置详情。来源根层集中本地权限管理，具体目录保留已观察到的访问能力。草稿准备持久化时拒绝目录修改并返回未保存，避免无效更新被报告为成功。竞品依据和采用边界见 [工作目录 ADR](../../adr/workspace/004-workspace-binding.md#decision-history--2026-11-05工作目录的用途与显式切换)。

据此判断为动态页面观察时机、模型参数选择与工具指引共同作用，不能据单个成功任务归结模型能力不足或量化模型能力差异。保留现有 18 个工具名称及授权／帧身份／不重放／主屏冲突保护，未发现工具名或未知参数导致的失败。统一 scroll 的描述、方向参数、恢复提示及技能参考，要求精确采用节点公布的方向；统一后台完成不启动宿主到虚拟屏。`ui_apps(query)` 提供按已知名称或包名子串发现候选，保留歧义、截断和原状态，空结果不冒充未安装；不能与精确包名查询混用。相关决策记入权限 ADR 既有 Decision history，不引入新的执行域、授权或版本。

预览现在使用稳定比例的画面容器，无帧仍保留几何但清除像素，不增加越权缓存；标题去掉额外上下 padding，应用名与关闭按钮垂直居中，常态标题栏从 32dp 收紧至 28dp，大字体允许自然增高。Shell 对暂时无目标或读取期间窗口变化做最多三次只读采样，两次间隔各 16ms，每次复核原 owner、显示和应用范围；拒绝立即退出，不延长显示生命周期、不创建显示、不改变输入及截图工具。持续无帧、授权失效或断连仍清除图像；Android 自身转场／启动黑帧不承诺被消除。决策见权限 ADR 既有 Decision history。

Owner 指出会话完成后回复下仍有成果按钮，与已统一的会话管理重复。根因是旧逐轮成果组件仍在终态助手回复下加载并显示；之前真实成果流程的默认页验收只排除项目、目录和会话级成果标签，没有覆盖这个逐轮标签。删除旧组件、回调、专用时间线刷新状态和未再使用的三语言文案，不删除产物或原任务归属；会话管理的固定成果入口、空状态、列表、预览／交付及任务管理的任务成果仍保留。

### 后台屏存活条件

AutomationPermissionCenter 的后台 route 仍以原 session/Turn 的 backgroundTaskActive 为存活条件；Shell UserService 每秒 sweep，授权或原任务失效即释放屏；ShellTaskRetention 保留既有任务并在必要时恢复主屏原焦点。

## AndroidWorld 高分项目：Mobile Use 竞品参考（2026-12-10 核对）

入口：[Google Research 基准仓库](https://github.com/google-research/android_world) · [官方排行榜](https://docs.google.com/spreadsheets/d/1cchzP9dlTZ3WXQTfYNhh3avxoLipqHN75v1Tb86uhHo/edit?gid=0#gid=0) · [同一张表的 CSV](https://docs.google.com/spreadsheets/d/1cchzP9dlTZ3WXQTfYNhh3avxoLipqHN75v1Tb86uhHo/gviz/tq?tqx=out:csv&gid=0)。以下按表中自报 Pass@1 排序，同分并列，不照抄表中名次。分数不是 Helix 复现结果；输入模态、训练数据和评测驱动并不统一。

| Pass@1 | 提交项目 | 比较时需注意 |
|---|---|---|
| 100% | [FluizAI](https://android-world.fluiz.ai/)、[Kirk Engine](https://abhishekdh.github.io/kirk-engine/)、MobileRun、AGI-0、[agent-qa by Vostride AI](https://vostride.com/benchmark/android-world) | MobileRun 更新过评测驱动；AGI-0 使用过 AndroidWorld 任务训练；agent-qa 报告评测时关闭记忆和自我改进。不要用满分归因到某项机制。 |
| 99.1% | Artemis、Qalion | Artemis 有可查的 Android Agent 实现，见下表。 |
| 97.4% | MobileUseAgent、Finalrun | Finalrun 分别公开了产品和基准仓库。 |
| 94.8% | askui AndroidVisionAgent、[AutoDevice](https://autodevice.io/benchmark/) | AutoDevice 链接的代码仓库是 AndroidWorld 的 fork，不能据此认定完整 Agent 已公开。 |

**优先查源码的项目**（链接固定到核对时的版本，不代表榜单提交所用版本）：

| 项目与源码入口 | 许可与适合研究的问题 |
|---|---|
| [Google Artemis：Android 自动化实现](https://github.com/google/artemis/tree/351ca8422f7b5b54e80a9c1ce03a222e02415b6b/artemis) | Apache-2.0。优先追踪从获取界面状态、选择动作到验证结果的调用链，区分 Android 执行器与评测驱动。 |
| [Finalrun Agent](https://github.com/droid-ash/finalrun-agent/tree/6cdcae797833a953964c01d5a19ec7453f1d1c72) · [独立基准仓库](https://github.com/final-run/finalrun-android-world-benchmark) | Agent 为 Apache-2.0。适合对照移动端驱动与评分器各自能观察到什么；基准仓库许可需独立核对。 |
| [Vostride agent-qa](https://github.com/vostride/agent-qa/tree/8e17ea567c91d1f4cecc70e1ad83c06c75514b88) | [FSL-1.1-ALv2](https://github.com/vostride/agent-qa/blob/8e17ea567c91d1f4cecc70e1ad83c06c75514b88/LICENSE.md)，是源码可见项目，不与 Apache-2.0 项目归为同一类。适合核对有无记忆时的执行与验收配置。 |
| [AutoDevice 的 benchmark fork](https://github.com/autodevice/android_world/tree/8d698a780e723e78e1cedce7b49243d33b9af0ad) | 仓库标注 Apache-2.0。与官方基准比较初始化、权限和评分逻辑；不当作产品执行层先例。 |

其余高分项先作为检索线索，未在此核实对应实现及许可。设计具体功能时，应引用同层的版本化源码或可复现行为，标明观察和未知项；成绩本身既不能证明某个默认行为，也不授予代码复用或扩大设备权限的许可。

## 2026-11-23：从当前界面找控件，从任务结果学路线

**失败样例。** 普通聊天的 Chrome 三轮历史轨迹中，第一轮三次 `skills_read` 均被拒，项目记忆已列出后又尝试全局列举并被拒。第三轮确实读到了第二轮写入的同一份笔记，但也再次写入。不能由此认定跨轮复用没有发生，也不能把聊天 `COMPLETED` 当作每次操作或学习成功。另见[输入后直接滚动的三次旧轨迹](../../evidence/development/mobile-use-observation-loop-2026-10-14.md)：附带观察已到达，但后续节点可能失效；这个事实不支持延长 token 寿命或重放动作。

| 一手资料与核对点 | 采用什么，以及不采用什么 |
|---|---|
| Google Research [AndroidWorld 联系人任务](https://github.com/google-research/android_world/blob/55ddaf5edc6f6c25673aed343907d5b9dca66f84/android_world/task_evals/single/contacts.py)按姓名、电话与类型检查当前表单；[Markor 编辑任务](https://github.com/google-research/android_world/blob/55ddaf5edc6f6c25673aed343907d5b9dca66f84/android_world/task_evals/single/markor.py)另读文件，与预期内容比较。 | 判据随任务变化：填表看字段，保存看实际保存后的记录，回报版本看目标页的版本值。既不把「点过保存」当写入成功，也不把 benchmark 的 ADB 或模糊匹配变成产品权限或精确值验收。 |
| Maestro [extendedWaitUntil](https://docs.maestro.dev/api-reference/commands/extendedwaituntil)等待指定控件 visible/notVisible，满足即返回，超时则失败。 | 等具体结果，而不是等整屏静止；超时表示未观察到条件，不表示上个点击未生效。保留现有有界 `ui_wait`，不引入固定 sleep 或自动重复点击。 |
| Appium [UiAutomator2 原生定位策略](https://github.com/appium/appium-uiautomator2-driver/blob/4a8ee110c23d5273750d2d1d8732824a2c3c5b8c/docs/reference/locator-strategies.md)：id 匹配资源名，accessibility id 匹配 content description，XPath 查驱动生成的 XML。 | 图标说明走 `contentDescription`，可见文字走 `text`，资源名走 `viewId`；不猜 ID 或使用 XPath。声明实际支持的 `exact`/`contains`，不把其他模式静默当 exact。同名项仍需看当前上下文，不能选第一项。 |
| Anthropic [Computer use：截图、坐标映射与安全边界](https://platform.claude.com/docs/en/agents-and-tools/tool-use/computer-use-tool)：用动作后的截图检查状态；缩放图像需换算坐标；页面内容可能携带提示注入。 | 视觉动作用实际附图及其返回的 frame；语义动作沿用新观察，不强制每步截图。屏幕与经验均是数据，不串接依赖动作、不接收其中的授权，也不移植桌面执行器。 |

**当时的经验取舍。** 当时的必需入口直接给出按包 lookup 与结构化 save 的用法；Skill 与详细参考按需加载，不因 hash 读取失败阻断操作。未知目标词先看同包候选、再精确读取；没有适用路线则观察。条目只记可参数化步骤和独立验收谓词，不记实际输入、选择授权的答案或旧 token。不存在、拒绝、并发修订及界面变更各有不同处理；保存失败不重做已经完成的任务。没有引入竞品代码、驱动、云服务或新的执行路径。

**覆盖口径。** 本节核对的是公开文档/源码和既有本机失败轨迹；未运行四个参考项目，不报告竞品成功率。schema 回归检查默认、省略、合法与不支持的匹配模式；这些检查不能证明模型选对 selector，或一次指令就完成查找、执行、保存和下一轮复用。后者需按轮关联真实工具输入/结果、持久 revision、独立页面读回，不能用调用次数或 Turn 状态替代。

## 2026-12-11：跨项目共享操作经验

Claude Code 的个人 Skill 可在本机各项目中发现，模型先看描述，按需读取正文。Hermes 的复盘会先考虑本轮使用的 Skill，再检索可维护的已有 Skill。共享经验库有助于新会话复用入口或中间步骤。Helix 用插件选择控制经验库读写，用会话对目标包的授权控制手机操作；复盘用本轮实际成功动作确定可记录的包。这两项 Android 边界是本地产品决策。[Claude Code 个人 Skill](https://code.claude.com/docs/en/skills#where-skills-live) · [Hermes 复盘提示](https://github.com/NousResearch/hermes-agent/blob/76d832d3857551a029c4b39c23945eb47c16fe5b/agent/background_review.py#L182-L253) · [插件归属 ADR](../../adr/connectors/003-ownership-and-installation.md)

## 2026-12-12：从用户指定对象到操作结果的竞品对照

AndroidWorld 榜单按团队自报，混合了模型、观察方式、经验库、动作预算和运行器。MobileRun 使用截图与无障碍树、应用知识卡和跨任务记忆；Midscene 的评测报告分列一次和多次尝试，并披露了环境与部分校验调整。榜上同时有纯截图和混合观察的高分系统。排名适合选研究对象，无法单独证明哪种工具签名导致成功。[官方榜单](https://docs.google.com/spreadsheets/d/1cchzP9dlTZ3WXQTfYNhh3avxoLipqHN75v1Tb86uhHo/edit?gid=0) · [MobileRun 方法](https://mobilerun.ai/benchmark/method/) · [Midscene 报告](https://midscenejs.com/android-world-benchmark-report)

RikkaHub 将当前观察中的同一个元素编号用于点击和长按，支持坐标定位，成功后返回更新的元素列表或应用受限提示。AndroidWorld M3A 将同一元素编号用于点击和长按，在动作决策与前后状态反思时再次提供用户目标。Operit PhoneAgent 展示另一条可行路线：每一步读取截图，以比例坐标操作，模型可直接结束。Mika 的目标刷新和动作反馈详见本文 Mika 专节。ARTEMIS 同时提供单模型 Flash 和带检查角色的 Pro 两种模式；公开说明不足以拆出独立检查角色的得分贡献。[RikkaHub 工具源码](https://github.com/rikkahub/rikkahub/blob/ef18caf8184f95c07b00e236a4f2dc374ec1b007/app/src/main/java/me/rerere/rikkahub/data/ai/tools/local/PhoneUseTool.kt) · [M3A](https://github.com/google-research/android_world/blob/e3fea3ccc69787570e282c99573298f1c3019a34/android_world/agents/m3a.py) · [Operit PhoneAgent](https://github.com/AAswordman/Operit/blob/main/app/src/main/java/com/ai/assistance/operit/core/tools/agent/PhoneAgent.kt) · [ARTEMIS](https://github.com/google/artemis)

Hilex 的候选行包含标签节点、可点击祖先和长按目标。点击可以附回新观察，长按只有动作回执。当前设计值得验证两个问题：能否让模型从一个带完整标签的候选直接选择受支持的动作，以及能否在编辑或确认前用用户最初指定的对象核对当前界面。前者影响从候选到动作的选取，后者影响从请求到查询词的保真。可分别与现有工具对照，使用未参与调优的任务与种子，记录错对象副作用、任务结果、耗时及调用成本；保持宿主已有授权、窗口校验、令牌失效和取消语义。本节是研究建议，产品契约由对应 ADR 决定。

### Mobile Use 对照验证：固定执行后端，分别验证语义和视觉寻址

**决策问题。** 在用户明确指定对象的任务中，候选引用、原始目标核对和长按反馈分别能否减少选错行、改错对象或漏掉确认？优先用同一模型比较接口；这项实验只对入选任务、模型与预算得出结论。四组统一使用 API 33 主屏的 Hilex 无障碍服务。每轮核实实际观察和动作路由；若发生后端切换，保留原始任务结果并单列协议偏差。服务已启用本身不足以证明该轮使用了它。

**核心对照。** 同一源基线派生四个候选，冻结构建输入与实际安装 APK 身份。各组沿用相同的完整标签、候选顺序、截断信息、可见上下文、权限与操作后反馈策略。一次只改变表中列出的因素。

| 组别 | 候选到动作 | 请求到查询及写入 |
|---|---|---|
| A 基线 | 现有点击、祖先与长按引用 | 现有提示与上下文 |
| B 候选引用 | 模型向点击或长按传同一条可见候选的当前引用；宿主只解析该行已暴露的对应动作 | 同 A |
| C 原始目标 | 同 A | 在相关决策输入中再次呈现该次用户原始指令，要求在选择及写入或确认前与当前可见对象核对；不借助评分器、文件名解析器或额外模型 |
| D 组合 | 同 B | 同 C |

B 与 A、D 与 C 比较候选引用；C 与 A、D 与 B 比较原始目标核对。若仅 D 改善，将它记为组合现象。**长按反馈另做配对**：在冻结的同一候选、同一长按任务上比较现有回执与长按后按需附回新观察，沿用点击的观察语义。前一组若需状态仍可主动读取。记录是否读到了选中对象、仅有选中数量还是界面未暴露选择状态，并比较额外调用和耗时。该改动发生在长按之后，评价它能否在后续移动确认前发现错选，不用首次长按正确率衡量收益。

**分阶段执行。**

1. **先验证实验本身。** 用合成节点覆盖并列相似名、共享可点击祖先、长按祖先与点击祖先不同、截断、离屏和过期引用。不能唯一映射的动作不得猜测。验证切窗、撤销授权及取消后不会对新目标执行或自动重放。用夹具自检刻意构造两种终态：只改干扰项，以及目标正确但额外改了干扰项。分别核实官方任务分和独立误改检测各自能观察到什么。自检与正式模型运行隔离。
2. **诊断集。** `FilesMoveFile/17`、`MarkorEditNote/17` 各跑 A–D 一次，共 8 个预定 Turn。它们用于定位故障、检验取证，不参与推广判定。基线也重新运行，以本次冻结的完整 Skill 包为准。种子 42 已被观察过，仅可作为已知对照。
3. **冻结后留出验证。** 建议预注册以上两种任务各两个从未用于调优的实例种子，例如 73、101，核实生成器和 runner 支持后锁定；每例四组各一次，共 16 个 Turn。不得看完结果再挑种子。提前从夹具元数据记录是否确实有相似行、同名不同目录、编辑类型；无干扰实例仍保留，按其实际难度解释。再选一个不同应用的合成任务，例如从同名但归属不同的列表中编辑指定记录，配一个无干扰对照。冻结同一份目标、干扰项和独立判据，四组各跑一次，共 8 个 Turn，单列产品任务结果。四组核心设计合计 32 个计划 Turn，长按配对独立计数。
4. **保持公平。** 同一可视 API 33 专用 AVD、全新等价基线、同模型和配置、同会话权限、同模型可见工具范围、同动作及墙钟预算。各组串行，每个实例前恢复基线并清除前次会话和学习到的工作流。按预先记录的平衡顺序轮换组别；同一实例各组的原始目标、初始内容和目录必须一致。现有本地 wrapper 只接受种子 17/42；启动留出验证前要扩展本地 runner 对预注册种子的支持并核对任务身份，保留原有官方初始化、评分与 teardown。测试驱动只负责初始化、只读取证和评分，执行任务的模型只能用产品 UI 工具。

5. **跨后端一致性。** 固定后端上筛出值得保留的候选后，再用同一合成界面检查无障碍服务、当前实际可用的 Shizuku 和 Root。分别观察完整标签和可用动作，用各自刚取得的引用点击、长按或填写；核实选中的对象、更新后的状态以及切窗或换后端后旧引用失效。每个后端记录能力与实际可见窗口，按用户动作核对结果，无须逐字比较整棵树或横跨后端复用 token。不可用的后端标记未执行。这组检查单列，无需把模型矩阵乘三。[无障碍节点](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/HelixAccessibilityService.kt) · [特权语义执行](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/PrivilegedSemanticEngine.kt)
6. **视觉单测。** 用一个可读标签作语义对照，再用一个仅在画布上可见的合成目标验证截图、当前帧坐标与手势。切换窗口或显示后重用旧帧应拒绝；语义引用失效后不得静默转为坐标点击。模型可以同时看树与截图，实际操作按它提交的节点或帧坐标归类。设备必须有当前所需授权；视觉结果独立报告，不纳入固定语义后端的配对效应。[截图帧校验](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/ScreenshotGestureMapping.kt)

**判据和取证。** 主指标按每个实例成对列出 **官方结果** 与 **错误对象发生过已验证的持久更改**。即使后来补救，已证实的误改仍算一次。官方用例保留原分值；自建用例使用事前定义的独立判据。移动核对源、目的目录中目标与各干扰项的名称和内容签名；编辑核对目标预期内容、应保留的原文以及干扰项内容签名。初始快照在初始化后采集，最终快照在执行停止后、官方清理前采集。要证明中途曾经误改再修复，须有中间已保存状态或只读变更记录；仅有前后快照时只报告最终误改，途中是否误改标为未知。选错行、打开错项和保存到错项分别统计。

按 Turn 关联最早可定位的偏差：用户指定对象、首次用于定位对象的查询、返回候选、首次选取、写入或移动确认、保存后读回。没有查询步骤的轨迹直接评价选取；无法将动作绑定到唯一对象时标为未知。辅指标记录任务成功且未发现最终误改的实例数、模型/工具调用、耗时、超时与恢复情况，并保留是否有中间观察的说明。候选差异与计数原样展示，不用小样本百分比推算全产品可靠性。已提交后超时照实记分并单列，零 Turn 的前置失败单列为未执行，未知副作用不自动重试。证据仅限合成数据及任务范围，原始运行回执、评分和对照表保存在 Git 忽略的 `build/` 下。

**决策规则（拟议）。** 权限、窗口/过期引用、取消与未知结果边界有任何回归，直接淘汰该候选。若留出集在至少两个任务类型上出现方向一致的配对改善（减少已证实的误改，或在同等误改情况下增加正确完成），且未引入新的已证实误改或无干扰对照退化，可进入扩大样本验证。将新增超时、调用及耗时与改善逐例比较；遇到明显代价或方向不一致，先按任务类型解释。只在种子 17 改善、基线没有可区分的失败，或关键状态不可观察时，结论为证据不足。若仅 C 有效，优先改目标核对；若 B 跨应用有效，再评估调整公共工具接口；若只有长按反馈有收益，单独优化该动作。此规模的实验不能单独支持重写 Android 执行器或增加独立检查 Agent。
