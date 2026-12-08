# ADR-PLATFORM-003: 领域值的严格存储编码

Status: accepted
Date: 2026-09-16
HXA: HXA-010, HXA-303
Deciders: Project owner（当前有效决定；授权按需求合并重编，不新增功能接受范围）

## Context

固定 shape 的领域值需要字节确定、人类可读和严格失败的存储编码，不能把用于 hash 的字符串误当可恢复数据。

## Decision

在 `core/model/src/main/kotlin/com/hilex/core/model/internal/Json.kt` 中提供 `internal` 可见的手写严格 canonical JSON 编码器/解析器，作为 `core:model` 中少量、固定 shape 领域值的存储编码基础设施：

- 写入：每个领域类型选择固定字段顺序（`toStorageString()` 中的 `FIELDS` 列表）；map 字段按键排序；RFC 8259 转义；仅 64-bit 整数；紧凑分隔符（`,` 后无空格）；空对象/数组输出 `{}`/`[]`；可选字段为 `null`。
- 解析：只接受上述子集；拒绝浮点数、前导零、超出 signed 64-bit 的整数、重复键、未转义控制字符、尾随内容；所有解码失败抛 `IllegalArgumentException`（调用方映射为 `HelixError`）。
- 边界：该编码器是 `internal` 的，不属于公开 API；本 ADR 不适用于 Provider/MCP wire DTO、导入导出格式或工具参数 canonical 哈希。工具参数 canonical 哈希（HXA-034）必须单独实现并单独评审，不得假设两者字节兼容。
- 具有双向编码的领域类型包括 `TurnBudgets`、`HelixError`、`ExecutionTargetDescriptor`、`ExecutionLimits`、`ToolExecutionEnvelope`。新增类型只有在具备已知向量、round-trip 和 malformed-input 测试后，才能把该 JSON 当作恢复来源。
- canonical writer 本身不是可恢复格式。`PlanArtifact` 已增加同域严格 decoder，并以开放 JSON 文件保存未批准正文；DB 只保存生命周期、内容身份和审批时的不可变证据。已批准执行读取当时快照，不追随文件修改。其他新增可恢复类型仍须补齐已知向量、round-trip 与 malformed-input 测试。

## Alternatives considered

默认通用 JSON 不是确定的存储字节格式；每个类型重复手写解析会漂移；二进制格式增加当前不需要的 schema 工具成本。网络 DTO 仍使用适合其协议的序列化库，不扩展本编码器承担所有 JSON。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

本次为现行决策整理，不新增功能通过结论。实现范围与实际命令结果以[实施状态](../../development/status.md)、对应 HXA 及完成记录为准；修改本契约后须覆盖成功、失败、取消、边界和恢复，不能用文档门禁代替设备/功能验收。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## Decision history — 2026-10-17

[HXA-303](../../completion-records/HXA-303.md) 将 TurnBudgets 规范存储收敛为 maxOutputTokens，GoalBudgets 收敛为 maxGoalRounds；删除旧内部字段与旧 shape decoder，不保默认迁移。会话配置的输出/续跑列与当前 Room v1 schema 同步变化，使不兼容旧预览库沿既有开发基线规则重建，而非留到某个任务恢复时才解析失败。数据库外文件不由此删除；配置偏好格式损坏/过时回落受限默认，合法当前显式值重载不自动抬高。同版本 Room 事务、原调用来源和恢复事实仍须验证；源码与 AndroidTest 编译不代替设备执行。

## Decision history — 2026-10-17 预览升级确认

[HXA-304](../../completion-records/HXA-304.md) 明确：不兼容旧设计不授权静默删除现有用户数据。旧预览库在容器和恢复启动前只读检查，前台说明删除范围并明确确认后才重建；取消、重启或后台入口不授予确认。确认绑定已检查的数据库且只能消费一次，文件变化或普通读取/腐败错误拒绝自动重置。通过文件复核后、删除前先取消原数据库所属的 WorkManager 提醒及已发通知；取消与删除之间失败时不宣称回滚。运行默认值须落盘成功后才向 UI 发布已保存，失败不能冒充成功。当前版本正常重开，数据库外文件不由该操作删除；不增加旧 schema 迁移、兼容 decoder 或持久化的自动重置开关。HXA-303 所述既有自动重建路径由此替换。

## Decision history — 2026-10-27 统一旧预览状态重置

Owner 授权将旧主库及不兼容的 Mobile Use 操作范围、终端宿主控制记录纳入同一个启动前只读检查和明确确认入口。主库已经单独清除时，仍检查数据库外残留；当前有效状态不因覆盖安装而重置。不新增旧格式 reader 或 App 迁移链，内部版本保持 1。

确认绑定本次检查的精确快照，执行前复核所有项目。Mobile Use 仅移除不兼容的全局操作范围键，不清 OS 权限或默许全手机范围；使用前须重新保存范围。终端只处理宿主 `execution-admission` 下已识别的控制文件，空记录可重置；非空或无法辨认的记录须先观察到严格更晚的系统启动，证明旧本地进程已停止，原字节另存私有未知结果凭据，不宣称命令成功、失败或副作用回滚。该证明不涵盖远端或外部 App。

共享文档、模型、Linux 环境、账号凭据及无关有效配置保留。主库最后重置，避免先清库后丢失剩余控制记录的发现依据；某一步失败不报全部成功，重新检查后需再确认剩余范围。取消、后台启动和覆盖安装本身不授予重置许可。主机夹具与实际设备验收分别记录，未执行的设备清理不记为通过。

## Decision history — 2026-12-01 覆盖安装后的启动

覆盖安装后，主库可用即进入应用。旧终端记录和 Mobile Use 范围保留在原处，读取失败由对应功能报告。终端按照窗口身份读取绑定，一个旧窗口的记录不妨碍其他窗口。共享执行登记的局部恢复见下节。启动不会重放旧命令，也不会扩大 Mobile Use 权限。主库确需重建时，继续执行精确快照复核、前台确认以及非空终端记录的停机证明，最后重置主库。

API 36 独占模拟器使用 v0.0.13 Developer Debug，写入非空旧窗口记录后冷启动，复现要求重启手机的页面。覆盖安装修复包后回到原正常页面，系统开机计数相同，旧记录字节一致。普通 Debug 设备测试另验证不兼容主库仍需确认才重建。覆盖安装回执在 `build/explicit-repeat/device36/upgrade.json`。

## Decision history — 2026-12-01 新操作与旧登记的恢复

共享执行登记的普通文件可读但内容损坏时，下一次登记保留原件，从仍有效的独立窗口绑定恢复可识别身份，并记录仍有未知归属。查询本身不改写登记。用户新建终端使用新的执行身份，物理容量由运行时判断。旧命令的结果保持原样，恢复过程不提交命令。同一次系统启动中，整套配置替换仍须处理未知执行可能占用配置的情况。新原生脚本的实际占用由 [QuickJS 服务](../runtime/003-quickjs.md#decision-history--2026-12-01-共享登记损坏后的原生执行)在提交前判断。严格更晚的 Android 开机计数可以证明该本地进程已经退出，旧命令的外部效果继续标为未知。窗口编号仅供显示，编号损坏时按可连接的窗口重排。

API 36 Developer Debug 专用包验证了两种历史状态：未知记录多于物理槽位，以及共享登记截断且两个旧窗口编号冲突。两项均打开真实 PTY，写入命令并读回 `FRESH_SHELL_OK`。损坏用例核对只有新窗口获得编号 1，旧记录仍是 `UNKNOWN`，绑定未变。本轮 Debug 门禁通过，日用 API 36 Developer 覆盖安装后已核对设备 APK 摘要。重新构建的专用包在独立 API 36 模拟器上两项复测通过。回执分别在 `build/fresh-operation/debug-verified.log`、`build/fresh-operation/daily.json` 和 `build/fresh-operation/pty-retest/device36/instrumentation.txt`。

## Decision history — 2026-12-01 同次开机清除应用数据

主库可用时直接进入。旧库不兼容且能局部重置时，继续展示具体清单并保留范围外的数据。若旧执行的状态使局部重置暂不可用，前台允许用户选择清除当前渠道的全部应用数据。确认前说明会丢失登录状态、会话、配置及应用专属文件，并提示清理后重新打开 Helix。共享文档保留，Android 会撤销运行时权限和 URI 授权，并清除通知。取消保留现场。确认后由 Android 处理整个应用的清理，无需先重启手机；系统受理请求不能作为清理完成的证据。旧命令不会被重新提交，已发生的外部操作也不会因清理而撤销。[Android ActivityManager.clearApplicationUserData](https://developer.android.com/reference/android/app/ActivityManager#clearApplicationUserData())

## Decision history — 2026-12-01 将启动重置限定到主库

覆盖安装沿用 Android 保留的应用数据。主库可用即进入；只读检查确认 Room 结构不兼容时，用户可以保留数据并退出，或确认重建主库。此操作复核数据库及 WAL 快照，取消旧库所属提醒并重建数据库。启动维护不读取、移动或删除终端登记，不根据包内进程名或手机的开机计数决定是否可重建数据库。原执行的归属和结果由相应运行时处理，用户新开会话或终端不触发旧命令重放。数据库外的权限范围、登录凭据、模型和 Linux 文件保留。

## Decision history — 2026-12-02 本机关系与历史投影

主库继续保存执行身份、一次决策及已验证结果，正文按内容身份外置；不建立第二份可写会话历史。独立提醒的发生项归属于条目；定时尝试归属于完整的 `(ruleId, revision, dueAt)` 发生身份，不允许匹配到同一规则的其他修订。原规则修改不能删除历史；定时历史限制删除父记录，提醒的显式删除级联其事件。Room 使用非替换式写入，以免把更新解释成删除。覆盖安装后分别检查提醒库和定时库的 Room 身份。主库可用时仍可创建会话。提醒页面显示受影响的库，只有在用户确认且库文件和 WAL 仍与所见快照一致时才可重置该库。不可读的库只允许重新检查。内部仍为 1，不为预览数据保留兼容链，不代表正式发布。

证据层次：核读 [OpenCode 会话 schema](https://github.com/anomalyco/opencode/blob/e2bdcaea9b80eb296dc709a8a02e9c96f8814a29/packages/core/src/session/sql.ts#L89-L126) 的归属外键、会话内序号及消息分段身份；[Hermes Agent](https://github.com/NousResearch/hermes-agent/blob/76d832d38/hermes_state_schema.py#L712) 的会话子项也使用 SQLite 外键；[Codex 可见历史索引](https://github.com/openai/codex/blob/76d282ae2ee10d1f8bd297eb29ffb2a3809dd3b8/codex-rs/state/migrations/0036_threads_visible_sort_indexes.sql) 按查询条件和排序定义，而非把所有列索引化。这些证明的是关系与读取实现，不是移动端通知、后台动作或跨库 ACID 先例。Helix 本地选择是按影响区分删除规则，并为恢复中的状态查找、最近历史和发生身份建索引；不让清理一条会话撤销外部副作用。Android 应用的文件、系统权限及 OS 调度仍不是 SQLite 事务的一部分。

API 29（SQLite 3.22.0）及 API 36（3.44.3）模拟器使用实际 Room schema，在提醒事件、定时发生项、定时尝试各 50,000 行的合成库上执行 DAO 查询。按提醒取最近 30 项、取最近 100 条发生项及 200 条尝试均命中对应索引，均无需临时排序。每组计 30 次，按上述顺序，两台设备的最大读数分别为 1/1/2 ms 和 1/1/10 ms。中位数均低于 shell 毫秒显示精度；测量范围限于 SQLite。原始计划与样本位于 `build/persistence-cleanup/Helix_API_{29,36}/queries.json`。

## Decision history — 2026-12-03 最近历史的同刻边界

提醒编辑器订阅本条目最近 30 个事件，按记录时间、修订、到期时间降序。定时发生列表取最近 100 项，按记录时间、到期时间、修订、规则 ID 降序。最近尝试取 200 项，按创建时间、尝试 ID 降序。ID 只决定同刻的稳定位置。上限仅约束读取；窗口外记录继续按原身份参与恢复和显式操作。

定时列表在同一读取中按发生项保存的 lastAttemptId 和完整发生身份关联状态。其他规则或同一规则的其他发生项产生更多尝试后，列表中原发生项仍可显示其停止入口；找不到归属匹配时只显示发生事实。停止仍经服务重新核对当前状态。

同层依据：[Codex 的 SQLite 列表查询](https://github.com/openai/codex/blob/76d282ae2ee10d1f8bd297eb29ffb2a3809dd3b8/codex-rs/state/src/runtime/threads.rs#L1674-L1705) 在需要同值稳定排序时将 thread ID 放在排序字段之后，再取 LIMIT。Helix 的复合身份与各窗口大小来自本机账本。Room 的[可观察查询](https://developer.android.com/training/data-storage/room/async-queries#observable)在关联表变更后重新读取，使已打开的提醒详情能反映投递与恢复结果。

本轮 SQL 回执：旧索引不能覆盖新增的同刻排序键，三条查询都需临时 B-tree，发生项还需全表扫描。将三个历史索引分别扩展到对应的完整排序键后，已逐条核对两份 Room `1.json` 的索引 DDL 和数据库身份与 Debug KSP 生成实现一致。用导出 schema 建库，提醒事件、定时发生项和定时尝试各 50,000 行；在自启动只读 Helix_API_29（5690，SQLite 3.22.0）及 Helix_API_36（5692，3.44.3）上执行实际 DAO SQL。两端均按 reminderId 索引查找返回 30 行；发生项和尝试均按复合索引顺序读取至 LIMIT，分别返回 100、200 行；发生项关联按尝试主键查找。六个查询计划均无临时 B-tree。

各查询预热两次后采样 30 次，中位数均显示为 0 ms（shell 毫秒精度，不表示零耗时）。按提醒、发生项、尝试顺序，API 29 实测最大值为 1/10/1 ms，API 36 为 1/2/3 ms。原始计划与样本在 `build/lifecycle-optimization/sql/Helix_API_{29,36}/queries.json`。此回执仅覆盖系统 SQLite，不代表页面或 Room Flow 端到端耗时。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history — 2026-10-26 文档优先

Owner 授权整体文档优先改造。知识、笔记与原件固定共享；Agent 记忆、会话、计划及批准事实仍私有。计划新增严格 `PlanArtifact.parse`，删除规范化正文列及 `plan_steps`：提案正文为私有开放 JSON，Room 保留索引、状态和批准快照，批准事务不因原文件后来编辑/删除而重新绑定。正文发布而 Room 事务失败可留下无执行资格的文件；不能宣称文件写入被 DB 回滚。当前内部 schema 仍为 1，不加旧测试数据迁移/兼容读取器，也不自动清数据。验证及未完成边界见[文档优先记录](../../development/document-first-storage.md)。
