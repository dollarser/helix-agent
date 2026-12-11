# 项目、会话与记忆存储重构草案

2026-12-09 · 已选路线 B，详细设计待评审。当前实现遵循已接受的 ADR。本次授权范围为修订方案；原型和生产改动须另行批准。

## 建议与适用场景

采用路线 B 作为重构目标：从第一条已持久化消息起，每个会话就有一份可读、可追加的 JSONL。重开同一会话沿用原 ID 和文件。即使用户从未导出，也可以从日志重建对话时间线，并按调用 ID 找到已经发布的工具结果。手机上的执行恢复仍以 Room 中的运行事实为准。档案交付属于独立的路线 A，可在以后按需评估。

## 对照依据

| 产品 | 查到的行为 | 对 Hilex 的意义 |
|---|---|---|
| Claude Code | 本地会话将消息、工具使用和结果写入 JSONL。恢复原会话沿用原 ID，分支获得新 ID。项目自动记忆使用 Markdown，跨同仓库 worktree 共享，启动时仅读取有界的入口内容。 | 可借鉴人能读的会话和记忆、稳定会话身份。截图中的 `custom-title.json` 与 `tool-results/` 是本机可观察布局，官方说明并未将这些文件名定义为跨客户端协议。[会话](https://code.claude.com/docs/en/how-claude-code-works#work-with-sessions) · [记忆](https://code.claude.com/docs/en/memory#auto-memory) |
| Codex | 本地 rollout 是持久 JSONL。SQLite 历史投影按行序号和字节位置追赶，派生行与消费位置在同一事务提交。该段源码能证实增量追赶，对整库重建能力不作推断。 | 真正选择日志为主存时，需要明确哪一侧先落盘、索引能落后多远、重启如何接续。仅增加一次文件写入无法得到这些性质。[历史投影源码，main 浮动分支](https://github.com/openai/codex/blob/main/codex-rs/thread-store/src/local/thread_history.rs) |
| Gemini CLI | 按项目根目录派生标识，在项目的 `chats/` 下保存会话，用户可浏览、选择并恢复。官方会话页未规定单个会话的文件格式。 | 按项目找到会话有直接先例。Android 项目主目录可能是系统文档提供器授予的资源，Hilex 已有显式项目归属，适合保留稳定 `projectId`。[会话管理](https://geminicli.com/docs/cli/session-management/) |

以上三项在起草时核对。历史研究还记录了 OpenCode 的关系表与 OpenHands SDK 的会话状态和事件文件，说明主流实现对底层介质存在分歧。下文的文件布局和故障处理是 Hilex 的候选设计。Codex 的投影机制为日志读取提供了先例；Android 的执行恢复要用本项目自己的故障测试验证。[既有存储对照](../research/topics/session-storage-review-2026-10-16.md#2-与竞品的差异)

## 文件布局与事实归属

下列位置都在应用私有存储中。会话文件以稳定 ID 命名，项目列表通过既有成员关系找到文件。已有会话加入、移出或更换项目只改变归属；无项目会话使用同一路径规则。普通桌面程序读取手机私有文件仍需要显式导出或其他已授权的交付方式。

```text
sessions/<sessionId>.jsonl        会话历史，恢复对话后继续追加
memory/global/                   全局 Markdown 记忆
memory/projects/<projectId>/     按逻辑项目共享的 Markdown 记忆
helix-content/                   现有按内容寻址的正文、附件等
```

| 数据 | 事实源与写入责任 | 读取与重建 |
|---|---|---|
| 已发布的对话历史 | 会话 JSONL 保存用户和助手消息、模型调用与工具批次的历史记录、工具结果或内容引用、压缩边界。沿用已有 session、turn、message、modelCall、toolCall 身份及顺序字段。 | 会话时间线、模型历史装配及导出从同一组已发布记录读取。并行工具按原调用顺序回填，物理追加顺序不能代替调用顺序。 |
| 搜索和分页 | Room/SQLite 保存从 JSONL 派生的行、序号和已消费位置。 | 搜索索引可以落后。重放完整记录即可重建；补齐前不得把不完整的查询结果显示成完整历史。 |
| 执行与授权 | Room 保有输入准入、队列、运行中 Turn、审批、工具执行与结果回执、取消、UNKNOWN 和核查结论。 | 宿主从原请求、原调用的持久事实决定可以做什么。日志里的审批或成功记录仅供阅读，索引重建不触发模型或工具。 |
| 项目、会话元数据与记忆 | 项目归属、会话标题等继续由现有 Room 表维护。记忆正文继续使用作用域内的 Markdown，沿用读取与自动写入设置。 | 移动会话保留历史和原工作目录；同名项目仍按 ID 隔离。重建搜索索引时保留人工标题、归属和授权。 |
| 大正文和工具产物 | 复用现有 ContentStore 和制品生命周期。先发布并校验内容，再把稳定引用写入日志。 | 使用原调用 ID、内容引用及摘要定位结果。内容缺失或已变更时如实显示；回收前应同时覆盖已提交日志及待写记录持有的引用。 |

[项目归属](../adr/workspace/005-projects.md) · [记忆作用域](../adr/agent/013-markdown-memory.md) · [内容存储](../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/content/ContentStore.kt) · [执行协调](../adr/agent/001-turn-coordination.md)

## 一次写入怎样完成

以工具执行结束为例。难点是工具可能已经修改文件，而 Room 事务和 JSONL 追加无法原子提交。建议原型按以下顺序验证。

1. 宿主先按原调用身份持久化执行和授权状态。工具返回后，在同一 Room 事务中提交可证实的结果回执及一条待追加记录，固定其记录身份、顺序、正文或内容引用。已受理输入等同时涉及运行状态与对话历史的变更也走该边界。待追加区只承担可靠交接，完成后可回收。
2. 每个会话的写入者按序追加完整行并确认文件持久化。目标是保留可确认的消息及工具批次边界。界面可在执行中显示流式片段，但读者只能把已发布的记录当作可恢复历史。每会话串行写文件不限制其他会话或工具并行执行。
3. 在一个短数据库事务内提交派生索引、消费位置及交接完成状态。恢复时从已确认位置检查尾部，凭稳定记录身份与内容核对已追加的行。重复投递复用原记录；用户显式重试按新请求身份正常准入。下一次模型请求须包含它所依赖的已确认历史，不能因索引落后而漏掉工具结果。

| 中断点 | 重开应用后的预期 |
|---|---|
| 外部效果可能已发生，Room 缺少可证实结果 | 保留原调用及 UNKNOWN，走已有核查，不自动再执行，也不写成功结果。 |
| Room 已提交，JSONL 尚未追加 | 从待追加区按原身份补写；只做存储修复。 |
| JSONL 已落盘，索引事务尚未提交 | 核对完整行，推进索引和交接状态。调用结果在时间线和下一次模型输入中各出现一次。 |
| 写到半行、磁盘已满或同步失败 | 完整前缀仍可读，未确认记录保留待写。只在确定是未提交尾部时修复；内部损坏或同一身份内容冲突时，隔离受影响的会话并报告边界。其他会话仍可使用。 |

逐 token 持久化、行内大内容阈值、批量同步频率应由原型测量决定。日志只记录当前产品允许持久化的内容，复用已有披露与敏感数据边界。现有单会话导出仍是带脱敏、缺失状态和完成标识的一致快照；内部追加日志与用户导出格式各自保持版本 1。[导出契约](../adr/agent/005-session-jsonl-export.md)

## 复审结论与实现指引

路线 B 符合“运行时自然留下历史，重开后继续写”的目标。Claude Code 为这个用户操作提供依据，Codex 为增量读取提供源码先例。保留按 `sessionId` 定位的日志，可以让同一会话移入或移出项目后继续追加。Gemini CLI 的项目根目录分组只用于对照浏览体验。Hilex 的记忆仍按全局和逻辑项目分别加载已启用的 `memory_summary.md`，详细 Markdown 按需读取。人工标题继续访存 Room，截图中的标题旁文件和子代理目录均无须成为此次切换的前置条件。[项目契约](../adr/workspace/005-projects.md) · [记忆契约](../adr/agent/013-markdown-memory.md)

OpenCode 的关系表把带序号的消息和待处理输入分开；OpenHands SDK 把会话状态和增量事件分开。这支持分别界定“已经发生什么”和“还有什么可以做”。两者都没有给出本文的 Room 待追加事务。Codex 的搜索也有扫描 rollout 的路径，不能据其历史投影推断所有搜索都走 SQLite。Hilex 保留数据库搜索的理由是已有定位、分页和查询行为；是否达到现有时延和覆盖范围应与同一份长会话基线比较。[OpenCode 会话表，dev](https://github.com/anomalyco/opencode/blob/dev/packages/core/src/session/sql.ts) · [OpenHands SDK 持久化](https://docs.openhands.dev/sdk/guides/convo-persistence) · [Codex 搜索，main](https://github.com/openai/codex/blob/main/codex-rs/thread-store/src/local/search_threads.rs)

### 固定版本源码复核：Codex 与 DeepSeek Harness

2026-12-09 核对 Codex `fdabd8d7` 的本地 thread store 和 DSH `d7432673` 的 JSONL 后端。两者都让存储层拥有每个会话的写入顺序，但一次调用返回时，已经完成的工作不同。下列测试引用是上游用例的源码，本轮未运行。

| 同一操作 | Codex | DSH |
|---|---|---|
| 创建、续写 | 本地创建安装带写锁的 recorder；恢复时对已有 rollout 路径建立 recorder。新文件可延迟建立，显式 `flush` 遇到尚无待写项的延迟写入器可直接返回。[创建](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/thread-store/src/local/create_thread.rs#L11-L42) · [恢复](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/thread-store/src/local/live_writer.rs#L92-L181) · [flush](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/rollout/src/recorder.rs#L1804-L1827) | `create` 先返回写句柄；第一次追加发布头和首批事件，显式 `flush` 空会话可以只发布头。首次发布避免覆盖同 ID 的已有文件。默认使用带校验的 Zstandard 帧，选择 `compression: 'none'` 才能直接按文本行读取。[后端契约](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence-jsonl/README.md#L74-L84) · [首次发布](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence-jsonl/src/index.ts#L1183-L1248) |
| 追加、批量与确认 | `append_items → write_and_project` 持有线程级锁，筛选要保存的记录，分配顺序，入队后推进游标，再等待 `recorder.flush()`。普通 flush 等待写入任务；`realtime_sync_pending` 成立时才额外执行文件 `sync_data` 和 Unix 待同步目录的 `sync_all`。不能把普通 append 的返回解释成每批都已执行 fsync。[调用链](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/thread-store/src/local/live_writer.rs#L532-L591) · [写入器](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/rollout/src/recorder.rs#L1788-L1827) | 显式 append 在排队前固定事件内容；实时事件在句柄内短暂合批，同时只排空一个批次，失败时把该批放回队首。后端对后续批次写入并同步，成功后 append 才返回。实现中的 200 ms 是实时事件合批的调度参数。[句柄与批次](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence-jsonl/src/storage.ts#L183-L208) · [排空与失败](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence-jsonl/src/storage.ts#L268-L337) · [文件同步](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence-jsonl/src/index.ts#L1280-L1382) |
| 写入失败或进程中断 | 写待办首次失败后重开句柄再尝试一次，仍失败则返回错误。逐项记录已写数量，内存队列移除成功前缀。分页模式恢复测试分别覆盖完整 JSON 缺换行与未写完 JSON，并核对续写序号。[写入重试](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/rollout/src/recorder.rs#L1836-L1861) · [成功前缀](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/rollout/src/recorder.rs#L1929-L1957) · [尾部测试](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/rollout/src/recorder_tests.rs#L1239-L1285) | 捕获追加或同步失败时尝试截回先前长度并同步。进程突然死亡则按实际编码识别损坏尾部；完整压缩帧校验失败按损坏处理。恢复契约还区分 `TOOL_NOT_STARTED` 和 `TOOL_OUTCOME_UNKNOWN`，已记录调用却缺少结果时保留不确定性。[故障契约](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence-jsonl/README.md#L74-L84) · [工具恢复语义](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/session/session-persistence-jsonl/README.md#L140-L146) |

**Codex 的索引值得直接参考。** 在启用相应分页投影的路径上，日志写入器先完成 flush，再投影后缀；投影失败记警告。`apply_projection` 在写事务内复读数据库游标：整批已覆盖就退出，部分重叠就跳过已投影的行，起点越过游标则报错。派生行和下一字节位置、下一序号一起提交。它还防止已删除文件的迟到批次在检查点清除后重新创建历史。这为 Hilex 的重复追赶、位置缺口和删除竞态提供了具体用例。[投影触发条件](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/thread-store/src/local/live_writer.rs#L562-L587) · [读取游标与重叠处理](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/thread-store/src/local/thread_history.rs#L150-L208) · [事务提交](https://github.com/openai/codex/blob/fdabd8d78e4a84117808043c0d564e9ec47b8e16/codex-rs/thread-store/src/local/thread_history.rs#L293-L311)

**对 Hilex 的取舍。** 第一条持久消息出现时建立明文会话日志，沿用按会话串行、按批次确认、按连续位置追赶的做法。借鉴 DSH 把同步放在批次边界的思路，在 Android 上测量一次工具回填等待多久，不直接采用其时间窗口或压缩默认值。搜索可以落后；续聊必须等其依赖的批次完整可读。仅在历史发布还要与准入、工具结算或下一轮状态共同提交时评估 Room 待追加记录。上述两个版本都没有为 Hilex 这段跨介质交接提供直接实现依据。其价值要用进程被杀后仍能补历史、不会再执行工具的原型结果来判断。

### 沿一次工具调用接入

| 接入点及当前职责 | 原型要改动的边界与核对方法 |
|---|---|
| **输入准入与消费**。`SessionInputRepository.accept` 检查原输入 ID 并入队。`RoomTurnRoundStore.appendSteering` 将消息、附件、引用快照与 `markAppended` 关联。 | 从一条合成用户消息开始，在实际消费输入的外层事务中固定历史记录及绑定。同一输入重复投递、排队后撤回、相同正文显式重发应分别得到一次、零次、两次独立提交对应的历史。覆盖普通首条输入和执行中追加输入两个入口。[准入](../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/repository/SessionInputRepository.kt) · [消费与轮次提交](../../app/src/main/kotlin/com/hilex/app/infrastructure/agent/RoomTurnRoundStore.kt) |
| **单个工具结算**。`RoomToolSettlementWriter.persist` 在事务内按内部调用行 ID 查回执、写结果、更新调用状态并结算 Goal 用量。 | 在该事务中交接可证实的结算事实，引用已发布正文。区分内部调用行 ID、协议调用 ID 和消息 ID。补写日志只能使用原身份；正常、提前结束和恢复路径均须盘点，不能只改 `appendPrepared`。[正常结算](../../app/src/main/kotlin/com/hilex/app/infrastructure/tools/RoomToolSettlementWriter.kt) · [其他结算入口](../../app/src/main/kotlin/com/hilex/app/infrastructure/tools/RoomToolSettlementStore.kt) · [恢复](../../app/src/main/kotlin/com/hilex/app/infrastructure/agent/TurnRecovery.kt) |
| **整批结果回填**。`RoomTurnRoundStore.openNextModelCall` 按收到的草稿顺序追加消息，校验视觉制品所属会话、Turn 和摘要。 | 在批次提交处记录实际回填给模型的消息及原调用关联。单次结算和批次回填允许分别留痕，只有后者形成模型的工具角色消息。让 A、B 两个调用按 B、A 完成，再核对下一次请求中按 A、B 各出现一次；同时测取消时的轮次状态。[批次事务](../../app/src/main/kotlin/com/hilex/app/infrastructure/agent/RoomTurnRoundStore.kt) |
| **续聊与修订**。`ChatRequestAssembler.persistedHistory` 从 `ContextHistory.load` 取得消息与压缩边界，结合当前 Turn、恢复关系和图片绑定生成请求。`TurnAdmission.applyHistoryMutation` 在准入事务中调用 `MessageRepository.reviseFrom` 或 `regenerateLatest`，将所选用户消息或最新助手回复起的后续消息标为已替代。 | 为每次已提交变更固定可重复交付的记录身份。编辑、取代和压缩用新记录表达，并保留作用对象和范围。按事件身份去重，同内容的新请求和同一消息的后续修订均应保留。索引落后时先追到请求依赖的发布位置，或读取已确认日志补齐；无法核对则暂停该请求。验证旧答案退出有效上下文，且图片仍属于原消息。[装配](../../app/src/main/kotlin/com/hilex/app/chat/ChatRequestAssembler.kt) · [消息修订](../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/repository/MessageRepository.kt) |
| **查询、交付与回收**。`SessionSearchRepository` 提供搜索与定位，`SessionHistoryRepository` 检查调用者及跨会话引用范围。制品登记按 ID、相对路径和绑定维护。 | 保留这些读入口的授权和选择边界。导出固定同一历史位置及对应运行快照，沿用脱敏和完整性标识。逐类核对正文引用、制品 ID、共享路径的所有者；删除项目须保留成员历史。永久删除会话须先协调待追加项与写入者，防止旧日志重现；其他会话仍引用的对象应可读。[搜索](../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/repository/SessionSearchRepository.kt) · [历史访问](../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/repository/SessionHistoryRepository.kt) · [制品](../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/repository/ArtifactRepository.kt) · [导出](../adr/agent/005-session-jsonl-export.md) |

### 判定一次历史发布是否完成

原型先用合成夹具贯通“用户消息 → 工具调用 → 手机端可独立计数的一次文件写入 → 工具结果 → 下一次请求”。在没有运行状态需要同步改变的历史写入上，可评估直接有序追加。凡涉及准入、绑定、结算或下一轮状态的写入，都要在其原事务内固定交接内容。完成后仅保留运行回执所需字段和可重建投影，核算待写正文积压与清理后的空间，避免 Room 长期再存一份完整日志。

以一条或一批完整记录确认为持久化的边界发布历史。首次建文件也要验证目录项的持久性。索引记录会话、已消费的连续序号及末条完整记录之后的字节偏移；仅看见换行不足以确认文件已同步。重启若发现完整但尚未确认的行，先和待写身份及内容核对并确认持久化，再推进索引。游标超出文件或中段损坏时保留原件和最后可信位置，阻止依赖损坏区段的续聊；不得将该处之后的历史当作可裁剪尾部。同步批量和大正文阈值留给原型测量，导出大小上限只适用于用户交付。

验收时分别观察私有日志中的一次结算、夹具中的一次实际效果、UI 中的一条回填、导出中可披露的对应记录，以及后续请求里对应调用 ID 的工具角色与合成标记。请求侧只记录匹配结果和计数。强停测试覆盖进程死亡，不能据此宣称设备掉电持久性已经验证。

## 改动量与持久化保证

**生产切换属于大改，隔离原型可以很小。** 原型只需打通一条输入、一次有可观察效果的工具调用、一次结果回填和一次续聊。生产工作量集中在三处：逐个接入会改变运行状态的写事务；让分页、搜索、模型装配、压缩和导出各自读到正确的历史位置；协调待写引用、共享正文、删除和恢复。项目归属与 Markdown 记忆可沿用现有实现。排期应在原型测出每轮同步开销、长会话追赶时间和积压峰值后估算。

### 平台证据及其对设计的影响

| 一手资料与源码观察 | 路线 B 的实施要求 |
|---|---|
| SQLite 文档区分了应用进程退出和系统掉电。WAL 模式下，`synchronous=NORMAL` 能在应用崩溃后保留已提交事务；掉电后数据库可保持一致，但最近的提交可能消失。`FULL` 在每次提交时额外同步 WAL。现有导出索引中的 `synchronous=OFF` 只属于该索引。[SQLite 同步级别](https://www.sqlite.org/pragma.html#pragma_synchronous) · [导出索引](../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/export/SessionExportIndex.kt) | 原型分别记录目标 Android 上主库**实际写连接**的 `journal_mode`、`synchronous` 和测试故障类型。若产品要承诺掉电后仍保有执行回执，先核实数据库、正文和日志三者的落盘顺序与底层支持；单独同步 JSONL 仍可能留下“日志已有成功、数据库缺少回执”的状态。此时保留历史，运行恢复不能从日志创建成功回执或批准。 |
| Linux `fsync` 等待文件数据及相关元数据写回，首次创建或改名还涉及父目录项。先前写入成功后，同步阶段仍可能报告 I/O 错误。当前 `FileContentStore.writeContent` 对临时文件做摘要校验后改名，这条路径没有显式同步文件或目录。[Linux fsync(2)](https://man7.org/linux/man-pages/man2/fsync.2.html) · [正文发布源码](../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/content/ContentStore.kt) | 若验收覆盖掉电，首次发布大正文要覆盖临时文件、改名和新建目录项的持久化，再发布引用；首次建立会话日志同样核查目录项。摘要验证只能证明当时可读的内容一致。同步报错时保留待写记录，重新核对文件再决定补写，不可因一度读到完整行就确认交接。 |
| Android `AtomicFile` 的契约是写完整新文件、同步后替换原件。调用者负责互斥；该 API 不提供追加日志和 Room 事务之间的协调。[Android AtomicFile](https://developer.android.com/reference/android/util/AtomicFile) | 避免每轮复制整份长会话。明确由哪个宿主入口拥有每个会话的追加、尾部修复和删除权，涵盖所有实际写进程。数据库事务中只固定交接数据；会话文件同步在事务外进行，慢盘不会因该次同步长期占住数据库写事务。 |

### 原型怎样验证这些保证

- **进程被杀。** 在回执提交前后、文件写完但未同步、同步后尚未确认索引、索引确认后分别终止并重开，再重复恢复一次。用独立夹具计数外部效果，核对待写项、连续日志记录、索引位置与下一次请求。恢复只修复存储；效果无法证实时沿用 UNKNOWN 核查流程。
- **部分批次。** 让并行调用按 B、A 完成，在含两条回填的同一批次写完第一条后打断。即使第一条 JSON 完整，续聊也须等到该批次全部确认；核对所属模型调用及原调用顺序后，下一次请求中 A、B 各出现一次。
- **慢盘、空间不足与竞争。** 分别在正文写入、日志写入、日志同步和索引提交处注入失败。释放空间后仅补未确认记录。暂停某会话的写入者，同时发起删除、内容回收及另一会话提交，核对旧日志没有复活、共享正文可读、其他会话能继续。测量从回执提交到允许续聊的时延及待写区峰值。
- **系统掉电。** 强制停止仅验证进程中断。若要求掉电保证，另用可控制持久写入边界的故障环境，覆盖数据库最近提交丢失、文件尾部缺失和新目录项缺失。分别说明故障注入覆盖和实际设备覆盖；在缺少对应证据时，验收结论只承诺已验证的故障类型。

## 实施顺序与验收门槛

| 阶段 | 可交付范围 | 通过条件 |
|---|---|---|
| 1 · 隔离原型 | 选择同一组合成会话，对比现行 Room/ContentStore 与候选日志。覆盖长文本、并行工具乱序完成、大结果引用和活动会话。 | 核对稳定 ID、消息内容、工具顺序及引用一致。记录长会话首屏、续聊装配、搜索、写入量、峰值空间、索引重建耗时；据基线评审能否接受。 |
| 2 · 故障验证 | 在写入表中的每个边界强制终止进程，并覆盖短写、空间不足、索引丢失、历史中段损坏、并发提交及取消。 | 已确认历史可恢复。删除合成夹具的派生索引后能重建相同历史，不删除运行表。以独立可观察的工具效果核对没有重放；无法证实的结果保持 UNKNOWN。 |
| 3 · 接入现有读写入口 | 原型通过并获实施批准后，切换历史发布、会话分页、搜索、模型上下文、压缩、单会话导出及内容回收。区分可去掉的正文副本与仍承担运行职责的持久回执。 | 使用同一会话逐入口核对。工具结果既出现在正确的界面位置，也出现在后续真实请求的正确调用批次。移动或删除项目、重开会话、内容缺失、共享引用回收均保持原语义。 |
| 4 · Android 候选验收 | 在同一 Debug 源码构建的 Standard 和 Developer 上执行代表性 API 36 旅程，包含强制停止后重开。 | 两渠道分别验证正常续聊、执行中断、显式重试、大结果读取和 JSONL 导出。确认只有派生数据可由日志重建，授权与执行不能由日志创建。 |

生产切换前须修订现有执行协调及会话追踪 ADR，记录新的权威边界和 Decision history。预发布测试库按既有政策使用独立测试夹具或定向干净安装；无需在应用中长期并行维护两套历史实现。原型若出现无法解释的历史缺口、重复效果或不可接受的恢复成本，应停在原型阶段，继续使用现行生产存储。

路线 A 的项目 ZIP 可在出现批量携带或离线阅读需求时单独评审。它可消费路线 B 的持久历史，实施顺序不依赖先做 ZIP。本轮交付仅为本草案。
