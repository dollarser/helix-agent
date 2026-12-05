# ADR-PERMISSIONS-003: 工具执行准入、精确审批与持久审计

Status: accepted
Date: 2026-09-16
HXA: HXA-020, HXA-028, HXA-033, HXA-066, HXA-068, HXA-200, HXA-201
Deciders: Project owner（当前有效决定；授权按需求合并重编，不新增功能接受范围）

## Decision history — 2026-11-03：诊断留存与执行事实分离

Owner 授权实施分层清理，并允许修正不合理的 Room 设计。执行审计、会话、工具返回值、审批及恢复账本不属于可淘汰日志；不按诊断期限删除这些事实或用户文件。新增诊断存储只拥有 App 私有 `noBackup` 下的专用目录，正文与有界索引分开，复用原子文件发布；不将原工具结果、整份模型上下文或凭据复制到普通日志。主库 schema/version 保持 1，不以本任务为由重建数据库。

默认普通诊断 14 天、故障 90 天、运行日志 7 天/32 MiB、普通附件 7 天、故障附件 30 天、临时诊断 24 小时。诊断预算默认 256 MiB，80% 水位启动清理并尽量回落到 70%；先清临时和普通内容，再清故障内容。容量压力可提前淘汰未保护详情。正文淘汰保留“详情已清理”索引，索引再保留最多 90 天；达到条数预算时可提前回收已清理索引。未识别文件计入占用但不据猜测删除。

用户可调整普通/故障期限及总预算，按原任务关联标记保留排查；同任务普通上下文随故障延长留存。Room 专用只读保护查询覆盖未收取结果/非终态 Turn，以及终态 Turn 下仍排队、运行、待审批、待核查、中断、缺失结果或未验证结果的工具调用。保护读取失败停止删除。保护数据占满预算时拒绝新增可选详情并记录缺失，不限制 Agent 执行，不删除恢复事实凑容量。

仅主进程启动补查；进程存活时每日机会性检查，并在写入达到水位时处理。强停/进程不在时不保证每天执行；不常驻唤醒，不触发模型或工具。每批最多处理 256 条，可中断重做；写入、保留标记、读取和清理共用一个存储所有者。导出暂存沿原 export mutex，只回收超过 24 小时且不属于未解决操作的本地 UUID 目录，不操作 SAF 目标、授权或重新导出。用户已保存的导出、备份、产物与源文件不在范围内。

“日志与审计”页的“日志存储”显示占用、期限/预算、过期清理及按需展开的最近记录和保留操作。详情缺失、容量拒绝、损坏或存储失败如实展示。现行接入包括模型失败、宿主操作故障、下一次启动归档的最近崩溃摘要、诊断预览及用户主动读取的日志快照；不是持续 logcat 采集。附件分类/TTL 已覆盖主机测试，不新增自动截图采集。原 Room 历史诊断不批量搬迁或删除。

参考 [Claude Code cleanupPeriodDays](https://code.claude.com/docs/en/settings-reference#cleanupperioddays) 的可配置后台留存及 [LangSmith TTL](https://docs.langchain.com/langsmith/self-host-ttl) 的普通/重要追踪分层。移动端预算为本项目选择，不照搬云端天数或引入远程遥测。设计接受不代表设备验收，具体证据与边界记录在本轮 ignored 收据。

## Context

免确认是一种用户授权来源，不是跳过执行准入、取消结算或恢复的理由。

## Decision

- 2026-09-29 HXA-232：已授权自动化会话取消每十次动作的人工确认。越出允许目标仍暂停、旧 token 失效；新快照通过原包范围/敏感目标规则后可恢复已有授权，不扩大包列表、不续期、不重置动作预算。工具反馈需要新授权或无法继续的事实，不要求用户到设置页做技术恢复。配置修改与模型请求前外发使用下述统一授权交互。

- 每个调用经 schema、可信工具身份、Capability、当前会话规则、执行限制和审计。系统权限只满足实际能力，不让模型或外部内容修改用户授权。
- 原生、别名、MCP、A2A 以平台登记的来源主体和准确工具身份识别，不能凭同名工具共享授权。持久用户权限/禁用意图按稳定来源、工具及用户批准的权限/目标范围解析；普通软件/包版本或安装 revision 变化不引入新的授权询问。权限扩大、来源替换、目标变化仍重新按当前事实解析。曝光过滤与执行时复检同时存在。
- 单次调用证明仍绑定本调用的规范参数、scope、执行目标、会话、准确合同及捕获的执行 binding；这是审批期间替换的并发保护，不是持久权限的版本键。ASK 每次调用只批准一次，ALLOW 不因版本更新额外弹卡；更新后的新调用仍经过原 schema、capability、policy、范围与准入检查。失效旧 binding 不转向新实现执行，不将一次批准扩展成未来批准。
- 需要确认的调用呈现实际参数、效果范围与原因；只消费对应调用的 APPROVED proof，DENIED 仅为拒绝事实。proof 在执行开始的线性化点一次性消费，不在出卡或点击时提前消费。精确批次为每个调用生成独立绑定，不能授予通配写权限。
- 等待卡不持有设置写锁。取消、工具禁用、scope/契约变化及当前操作 DENY 在执行开始前复检；迟到决定不重复执行，旧批准不能覆盖新禁止。
- 自动授权记录具体模式/规则来源，不能伪造用户点击。每个排队槽位均持久结算成功、失败、开始前取消/拒绝或未知副作用；一个调用的异常不能替代同批兄弟调用的结果。
- 进程死亡恢复历史、审计与实际结果。已失去 live wait 的卡不伪装成可继续执行；用户恢复必须经当前准入，不自动重放未知副作用。审批记录、执行 audit 与用户可见恢复摘要需可关联。
- UI 经应用服务读写设置，Room 写入在合适 dispatcher 串行执行；全局/Workspace/会话来源清楚显示。工具只有 ENABLED/DISABLED，ASK 只属于操作规则，不建立第二套有效偏好来源。

### 本机工具目录迁移

本机系统工具统一为 `device.*`，旧 `android.*`、`clipboard.*`、`notifications.query`、`calendar.*` 的对应注册入口直接移除，不保留别名、调用转发或旧历史调用重写。设备工具的 schema、Capability、当前用户规则、执行绑定和审计仍走原链路。当前 ENABLED/DISABLED 用户选择按现行工具名、稳定来源与作用域直接保存；不在启动时迁移旧名称或旧带版本来源键，不迁移单次批准或改写调用身份。MCP/插件的同名条目不受影响。

系统分享和外部备忘录保存只能报告 chooser-opened，不能报告已发送、已落库。文件分享/打开同时保留逐文件作用域读取分类和设备外部动作授权，受控快照经临时只读内容 URI 交付；打开本应用页面只请求导航，不授予登录或设置变更权限。云端连接器直接保存仍使用其独立受治理工具，未接入不能冒充支持或退化成分享。详细目录见 [设备工具接入说明](../../development/device-tools-integration.md)。

## Alternatives considered


仅隐藏 schema 不足以阻止历史调用；点击即消费 proof 无法处理停止竞态；给自动放行伪造 APPROVED 会破坏审计。均不采用。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

复用已有 HXA-200/201 的身份、审计与恢复证据；HXA-209 已重新验证新授权矩阵与竞态（见 HXA-209 完成记录），未沿用工具三态断言作为新模式验收。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history

- 2026-11-12：工具参数准备保留 JSON 对象错误、资源上限和非法文件路径三类有界反馈，不再把合法 JSON 中的路径问题报告为 JSON 语法错误。可信工作目录读取故障继续传播，不归责于模型参数；参数不猜测修补，schema、scope、policy、approval 与原调用持久结算保持原入口。会话分页字段明确首轮省略和跨会话 cursor／当前或共享历史 beforeSequence 的适用条件，不改变字段可选性或执行授权。采纳 [Anthropic 工具设计](https://www.anthropic.com/research/writing-tools-for-agents)的可操作错误反馈原则；不采用隐式参数改写或自动重放动作，模型行为收益仍需实模验证。

- 2026-10-30：所有者授权日志关键词检索。审计页按稳定游标有界扫描历史，关键词只匹配允许显示的脱敏投影，不搜索原始 payload、参数、输出正文或凭据。每批最多检查 1000 条、展示 200 条匹配；未到末尾时明确可继续，不把本批无命中或读取异常说成全库无记录。筛选改变取消旧查询，迟到结果不得覆盖新筛选；不增加授权或数据库版本。

- 2026-10-10：HXA-255 将外发规则页面的精确目标/端点/固定期限校验与读写收敛到 EgressRuleService，界面消费窄读模型，不传递规则仓储。取消及致命错误传播；普通读取失败可重试，不冒充成功空列表或持续加载。已提交的授权写入不因随后读取/协程取消而声称回滚。Advanced入口、APP scope、固定TTL、PolicyEngine的live读取及逐次审批保持原owner和契约。

- 2026-09-30：外发确认收敛为数据外发审批，复用工具审批动作组件；实际 Provider/endpoint、内容与附件哈希仍由原边界重新校验。统一的是授权交互，不合并不同授权对象或静默放行；变更目标/内容不能复用旧批准。

- 2026-09-30：HXA-232 的 `helix.settings.apply` 将当前会话未来输入的模式、已有 Provider/模型及思考强度修改接入正常工具授权。它是 LOCAL_MUTATION，可信 footprint 为 DEVICE_SYSTEM_MUTATION，不使用 METADATA 豁免，Plan/Chat 不因此获得模式升级通路。执行时绑定当前 live Turn，重新检查取消、时限、配置可用性与排队输入；不能更改权限、QuickJS 原生开关、运行档位或凭据。旧 `propose` 仅保留页面导航；配置参数明确拒绝并指向 `apply`，不再工具返回成功后等待配置弹窗。数据外发保留原内容/目标绑定，和工具审批共用“本次批准/拒绝”交互。外发发生在模型调用前，继续由原外发准入服务负责，不伪造 ToolCall；两类授权 proof 不互换。

- 2026-09-29：所有者接受自主恢复分工，周期检查不再需要人工；已授权目标的有效新快照取代旧人工恢复确认。用户 Stop、到期、系统授权撤销及新目标授权保持原门控。

- 2026-09-28：owner 明确要求正式系统设置授权入口。Advanced Accessibility 权限中心在启动自动化会话前提供默认关闭的“系统设置和快捷设置”选择，只在该 process-local session 内允许 `com.android.settings` / `com.android.systemui` 越过默认 package 拒绝。仍须包含在用户目标 allowlist；停止、到期、服务断开或进程重建不继承授权。没有模型可调用的授权接口，不改变 Dispatcher、审批或 effect 分类。其他敏感包、密码/敏感节点、危险动作语义及锁屏检查仍生效。此选择允许设备设置更改，不声称能逐页识别 Settings 内全部安全设置；OEM 包名不做通配放行。

- 2026-09-28 后续修复：owner 要求解决已授权 Settings 任务的跨目标/暂停失败。正式授权选项列出本机已安装且标记为系统应用的精确 Settings/SystemUI/Settings Intelligence 包（`com.android.settings.intelligence`、`com.google.android.settings.intelligence`），用户勾选并启动时一并纳入 allowlist；不做包名前缀或任意 Intent 跟随授权。权限中心增加暂停确认：用户选择当前 session 已授权且非禁止的目标，确认只绑定当前 pause/session；返回该包后再次检查 live snapshot、敏感节点和锁屏，再消费确认。停止/到期/恢复会清除待恢复确认，不预存下次 checkpoint 授权。snapshot/find/wait 增加 pause/recovery metadata，wait 遇授权阻塞立即返回，不自动批准或盲目重试。

- 2026-09-28 同轮滑块修复：授权/恢复修复后的真实轨迹已到达滑块，但节点不支持 click/set-text/container-scroll。新增 `ui_set_progress(token,value)`，仅接受节点声明支持 `ACTION_SET_PROGRESS`、有限且在原生 range 内的数值；范围/能力纳入 token fingerprint，执行前重新核验。该动作按 EXTERNAL_ACTION 走原有 capability、scope、审批与敏感语义检查，不提供坐标、盲拖或系统 settings 写 API；执行返回成功仅表示平台动作接受，任务效果仍须独立观察。

- 2026-09-28：owner 授权按操作类型收敛权限。移除注册、Policy、审批与新审计中的 baseRisk/dynamicRisk/L0–L3；展示 READ_ONLY、METADATA、LOCAL_MUTATION、NETWORK、EXTERNAL_ACTION、CODE_EXECUTION、PRIVILEGED 对应操作及实际范围/询问原因。等级不再是权限来源或默认拒绝依据。已接入会话的调用按可信 effect footprint 与当前 ALLOW/ASK/DENY 解析；未接入会话时，非只读/闭合元数据操作要求精确批准。凭据、SSRF、Capability、模式、未知副作用与执行前复检不变。旧审计缺少 operationClass 时保留其他事实，不从旧等级推断新类别；工具契约 hash 变化使旧批准失效。

## Decision history — 2026-09-30：真实执行容量

超时/取消不证明执行已退出。宿主执行池使用有限线程和零排队饱和拒绝，拒绝须证明本次未提交执行；可信停止/对账包装保留独立有界容量，资格不从外部 metadata 推导。实际存活数量与超时/取消后未退出数量按 executor 进入/退出计数，effect owner 仍在真实执行线程中释放。本轮只是异常资源收口，不替代 HXA-231 原子绑定，见[审查记录](../../bug-fixes/2026-09-30-historical-correctness-audit.md)。

## Decision history — 2026-10-18：升级、持久权限与单次执行分离

Owner 明确普通工具版本变化不应导致同一权限重新批准。持久授权按稳定来源/工具、权限和目标范围解释；原生可用性来源移除包版本，已有明确禁用以一次性事务规范化保留。Mobile Use 的配置/选择授权身份不读取包版本或安装 revision。`ApprovalBinding` 的精确合同与原执行 ref 继续服务于本次调用，替换后不得执行，不能借本次批准扩大到下一次。Dispatcher 回归覆盖 ALLOW 下更新不弹新卡、旧 ref 不可执行；ASK/消耗/撤权与范围变化回归沿既有 suite 保留。

参考 [OpenCode 权限规则](https://docs.opencode.ai/docs/permissions/)按工具输入配置 allow/ask/deny，[Chrome 权限更新](https://developer.chrome.com/docs/extensions/develop/concepts/permission-warnings#update_permissions)按新增警告权限重新确认；采用的是以实际权限变化为界的取舍，不宣称竞品使用相同的内部 revision/fingerprint。实现和验收由 HXA-307 承接。

## Decision history — 2026-10-21：本机工具统一命名

Owner 授权参考 WorkBuddy 迁移且删除旧工具入口。采用 `device.*`、一次性保留用户禁用选择而不转授调用批准、系统面板交接与实际保存分开，以及文件读取/外发效果共同治理；第三方直存不以分享代替。详见本文本机工具目录迁移与接入说明。


## Decision history — 2026-10-21：成组工具与独立短名

Owner 进一步授权整理其他工具，并明确离散工具可无命名空间。Goal 使用 `goal.*`，设置使用 `settings_inspect/apply`，结果读取使用 `tools_read_result`；`ask_user/read/write/edit/bash/view_image` 保留短名。旧设置提案/页面弹窗移除，`settings_inspect` 为只读，实际配置修改保持原 DEVICE_SYSTEM_MUTATION 分类、当前 live 调用/Turn 校验与未来输入生效边界。一次性迁移用户可用性选择，不转授单次批准或重写审计。见 [工具契约整理](../../development/tool-contracts.md)。

## Decision history — 2026-10-31：本机输出检索

Owner 授权补命令与应用日志关键词检索。审计元数据查询保持独立；新增只读 keyset 分页扫描已核验命令 stdout/stderr，每页至多 50 条、单条检索至多 200 万字符，标明截断/缺失/未核验覆盖边界，不启动或确认命令。当前 Helix PID 的近期 logcat 快照按 500 行/256 KiB 限制，4 秒读取预算，关闭/取消销毁读取进程；不申请 READ_LOGS/root，不读取其他 App 或旧进程日志，不持久化或上传。已知凭据格式先遮蔽再匹配；任意未标识私密文本不保证自动识别，不自动导出。参照 [Android Logcat](https://developer.android.com/tools/logcat) 的循环缓冲与平台限制，不承诺全设备历史。

### Decision history — 2026-11-12：供应商托管搜索的请求级授权

Owner 明确 OpenAI 服务端原生公开网页搜索在模型请求前决定是否允许，无需逐搜索词审批。此能力使用明确 opt-in、请求前会话搜索可用性过滤和供应商协议检查，不作为本地待执行 function_call。服务端生成的搜索词只在已授权请求范围内用于检索，不授予其他工具、本地文件或远端业务修改权限。禁用搜索时不发送能力；原生搜索调用、引用和失败保持真实可追溯，未知计费不自动重试。既有 Dispatcher 精确审批契约仍适用于本地执行工具。具体范围见工具 ADR 同日决定。

## Decision history — 2026-11-15：移除旧内部身份迁移

Owner 要求全项目以当前最优和未来兼容为准、不兼容旧 Helix 版本。移除旧工具名与带版本插件来源键的启动迁移，以及仅为这些转换存在的存储接口和测试；所有当前消费者直接使用现行名称与稳定来源。保留当前来源/作用域隔离、外层禁用优先、旧执行引用与旧批准不得复用的反例。启动不删除或改写旧行、历史调用或用户资料；不同版本生产数据策略与实际数据清理不由此次代码删减自动授权。

## Decision history — 2026-11-28：审批中的代码与运行限制

审批卡按已注册工具身份和执行目标说明代码的含义。内置 JavaScript 执行器显示实际源码、QuickJS 限制及网络设置；内置 Linux 启动入口显示实际 `script` 和 PRoot 运行信息。其他工具的 `code`、`command` 等业务字段保留在完整参数中。这样用户可以根据实际运行环境作决定。OpenCode 的 `bash` 工具在自身实现中从实际命令计算权限匹配，并单独用 `description` 作展示标题；Gemini CLI 的 Shell 工具也由该工具生成执行确认详情。[OpenCode v1.2.0](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/tool/bash.ts) · [Gemini CLI v0.24.0](https://github.com/google-gemini/gemini-cli/blob/v0.24.0/packages/core/src/tools/shell.ts)

## Decision history — 2026-12-02：当前内部格式边界

调度审计读取要求顶层字段集合与当前写入端一致，起止时间取自调度事件。带已退役偏好字段或缺字段的行不用于审计展示、未启动证明、观察回填或工作流保存纠错。会话权限子记录仅展示当前模式。读取失败保留原行。

## Decision history — 2026-12-05：后台屏本机诊断试点

后台屏生命周期、会话授权失效、预览宿主和用户显式窗口操作写入本机 LOG 归档，复用其容量、保留期、固定和清理机制。进程实例与显示 generation 共同标识一次显示，观测序号决定展示顺序，时间取自观测端。日志页统一列出全部保留索引，显示来源、事件、时间和可用的实例关联。可以按来源、事件或实例搜索；同一后台屏实例按观测顺序展示。索引不加载正文，清理过的正文单独标识。连接丢失只证明当前连接不可用。进程终止、队列丢弃和清理可能造成缺口，不能据此推断上游原因。事件使用封闭字段，不含画面、应用包名、提示词或工具正文。诊断不授予权限、不参与执行恢复。

关联事件与默认隐藏内容的参考：[Codex 高级配置](https://developers.openai.com/codex/config-advanced/)、[Claude Code 监控](https://code.claude.com/docs/en/monitoring-usage)、[Gemini CLI 遥测](https://geminicli.com/docs/cli/telemetry/)。本试点只写设备私有归档。

API 36 Developer Debug 已验证跨进程读取。`BackgroundDisplayDeviceTest` 产生真实撤权或辅助连接断开事件，`DisplayDiagnosticReadbackDeviceTest` 在新进程从「浏览日志」按原实例搜索。撤权时先看到 `owner_invalid.grant_missing`，随后是 `display.RELEASED`。主动断连时先看到 `display.CONNECTION_LOST`，随后才看到测试清理引起的授权缺失。

## Decision history — 2026-12-05：从会话查看单轮调用

消息操作和「浏览日志」的完整 Turn ID 搜索共用一个只读视图。按持久化的模型调用顺序展示该轮调用，按调用身份关联工具和审计尝试。并行工具的列表位置只表示其原调用次序。模型耗时采用有记录的创建和结算时间，token 用量取自该次报告。工具分段耗时按实际审计时间计算，「执行至结算」包括执行开始后的验证和收尾。后续请求的清单与原工具结果身份都能核对时，才标明该结果被哪次请求携带。打开或刷新视图只读取本机记录。

Claude Code 通过调用 ID 关联工具决定与结果，区分等待授权与运行耗时，默认关闭原始请求/响应正文记录。Codex 也分别提供工具决定、结果与模型请求事件。Hilex 复用已有会话和审计记录，让用户直接从手机对话排查耗时；诊断归档无需另存聊天或工具正文。[Claude Code 监控](https://code.claude.com/docs/en/monitoring-usage) · [Codex 高级配置](https://developers.openai.com/codex/config-advanced/)

2026-12-05 验证：完整 Debug 门禁通过，Consumer 和 Developer 的 `TurnTraceTest` 各通过 3 项。API 36 模拟器上，Developer Debug 应用通过历史消息、完整 Turn ID 搜索与统一 logcat 入口的 2 项测试；会话模块另通过 1 项消息入口边界测试。历史数据使用同一会话下复用提供商调用 ID 的两轮合成记录，验证了轮次隔离、分段耗时和缺失审计的展示。

## Decision history — 2026-12-05：按会话定位轮次

统一日志支持按名称或 ID 选择会话，再按时间顺序查看轮次。轮次行提供序号、开始时间和可用的用户消息摘录。会话详情菜单可直接进入当前会话日志；从消息或准确 Turn ID 进入调用明细也显示所属会话和轮次。没有会话关联的进程和后台屏事件保留在全局日志中。浏览与刷新只读取设备已有记录。

Claude Code 的会话选择器按会话组织本地对话历史；Codex App Server 通过 `thread/list`、`thread/read` 和 `thread/turns/list` 分开读取会话与轮次。Hilex 在手机上沿用这一层级，用户无需先记住 Turn ID。[Claude Code 会话](https://code.claude.com/docs/en/sessions) · [Codex App Server](https://developers.openai.com/codex/app-server/)

完整 Debug 门禁通过；Consumer 和 Developer 的 `TurnTraceTest` 各通过 4 项。设备验证（API 36，Developer Debug）：`HistoricalTurnLogDeviceTest` 与 `IaAuthorityDeviceTest` 的 4 项界面用例覆盖当前会话入口、设置搜索、跨会话隔离、轮次摘录、返回路径和原有日志入口。`SessionSearchQueryDeviceTest` 的 2 项用例验证旧会话可继续加载和精确查找、同一开始时间的稳定轮序，以及正文缺失或版本不符时的摘录处理。

## Decision history — 2026-12-05：运行日志留存与 Android 日志实时查看

已确认[本地存储目标设计](../../architecture/session-history-and-logging.md)。会话与应用运行日志独立删除，授权决定适用普通事件的保留期。分段 JSONL 采用普通事件 14 天、故障及其同轮排障上下文 90 天的默认期限。Android logcat 只在查看期间读取当前进程，结束即释放，取消此前的快照归档和相应留存。以上为重构目标，实施与设备验收另行记录。
