# HXA-211 会话导出设计与验证方法

导出契约见 [ADR-AGENT-005](../../adr/agent/005-session-jsonl-export.md)，历史范围见[任务规格](#history-hxa-211-task-specification-2026-09-20)。

## 已接入的代码路径

- `HelixStorage.sessionExports` 在单次 Room 事务中暂存选定会话关系，再在事务外物化 JSONL；输出有版本、稳定记录 ID、连续序号和完成尾。
- Provider 只提取历史模型身份，不输出 endpoint 或配置。历史模型结束原因、工具到模型的关联缺失明确标注；预算审计按实际 `modelCallId` 关联。
- 小正文验证字节数与 SHA-256，明确缺失、变化、脱敏与超限。大正文仅引用，标注未读取验证。原始与导出正文 hash 分开。
- 消息历史和派生压缩记录分别输出；已有用量标明层级及来源未知边界，不将未知记为零或跨层重复相加。
- `PreparedSessionExport` 流式复制并验证暂存字节；目标关闭成功后才正常返回。应用 `SessionExportService` 接系统文档输出及中断清理，进程重启不自动重导出。
- 会话页接入导出弹窗、系统创建文件入口、进度、取消和结果。common 代码用于两个 flavor；三份语言资源同步。

## 系统文档、取消与真实进程恢复专项

新增 `SessionExportJourneyDeviceTest`、`SessionExportUiDeviceTest`、`SessionExportRecoveryDeviceTest`。测试文档 Provider 仅在测试 APK 中：通过所属进程创建合成文档并授予具体 URI，生产导出使用普通应用权限，未放宽生产 Manifest。UI 驱动系统创建文件的返回边界，随后真实写入并回读 Provider 文件；选择器取消不启动导出。

专项发现并修正：

- 仅在输出块间检查取消不能中断阻塞写入。现在取消会关闭当前文件句柄；先记录取消原因，避免 API36 的传播竞态将 `InterruptedIOException` 上报成普通 I/O 失败。正常成功不会向 Provider 发送取消。
- 在目标支持时，仅为本次新建文件保留写权限，供进程死亡后的清理使用；完成/清理后释放，不释放原先已有的授权。临时授权不支持持久保留或目标撤权时，保留“不完整文件可能残留”的结果边界。
- 输出关闭前检查已报告的远端错误；写入/关闭失败、拒绝访问、ProxyFileDescriptor 实际返回 `ENOSPC` 均不报告成功。`ENOSPC` 是受控文件系统回调注入，不是把设备物理存储填满。
- 两阶段测试在首次写入块后调用真实 `Process.killProcess`，新 PID 检查半成品缺少完成尾，随后只清理输出/暂存/本次写授权。核对原会话消息全部保留，不重导出。

Android 行为参考：[ParcelFileDescriptor](https://developer.android.com/reference/android/os/ParcelFileDescriptor)、[DocumentsProvider](https://developer.android.com/reference/android/provider/DocumentsProvider)。实际可用性以上述设备证据为准。

构建命令：`./gradlew :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest :app:testConsumerDebugUnitTest --tests 'com.hilex.app.export.*' detekt`。

## 引用与独立解析专项

新增只针对固定快照的临时 SQLite 身份索引，与关系快照共用 128 MiB 暂存限额，不扫描其他会话，不建立执行事实源。关系保留目标 ID，并区分 included、not_in_selected_snapshot、not_recorded、omitted_limit。新增跨会话 Turn 引用、已删除压缩模型来源的真实 Room 检验；不输出其目标对象，也不猜测删除原因。缺失工具到模型的历史关联继续明确为空。

[格式规范](../../architecture/session-export.md)、[合成样例](../../../scripts/fixtures/session-export-v1.jsonl)、[独立校验器](../../../scripts/validate-session-export.py) 已加入。校验器使用标准库临时 SQLite，退出关闭并删除，仅读取选定 JSONL。反例测试涵盖主版本、混合身份、序号、缺尾/假统计、引用缺失与错配、正文篡改、重复 JSON 键、BOM、末行 LF；新增真实缺失引用的有效但不完整分支。测试已接入 `check-all.sh --source/--all`。

## 实际选择器与窄屏

新增 `SessionExportPickerDeviceTest`，不拦截 Activity result：在实际 DocumentsUI 中修改合成文件名并点击保存，导出到新建 Downloads 文件；通过测试 shell 独立回读，仅删除本次 UUID 文件。回读 JSONL 再由独立解析器校验。原应用的数据访问权限未扩张。

导出弹窗正文增加滚动，按钮保持可见。 在 320dp 宽、150% 字体下用系统选择器完成保存，检查说明和按钮可达。

## 大数据压力与查询内存修正

新增 `SessionExportResourceDeviceTest`，使用磁盘 Room 合成数据库：10,000 条消息与 3,000 个各约 24 KiB 参数的工具调用，实际写出并核对完成尾的消息/调用计数。另一场景用 3,000 个约 48 KiB 参数，触发生产默认 128 MiB 快照限额，确认失败、删除本次暂存且源调用仍存在。JVM `productionFileCapIsEnforcedWithoutAccumulatingOutputInMemory` 另验证默认 128 MiB 最终输出上限，失败后不能补写完成尾。

首次压力测量发现 SQL `DISTINCT` 与 `ORDER BY` 把大参数放进临时树。只去掉无必要的 DISTINCT 有收益，但仍按大正文整批排序；最终改为原顺序的 128 键分页，再逐条投影正文。整个读取继续处于同一个 Room 事务内，无 schema 迁移，未牺牲稳定排序或跨会话范围。保存的 EXPLAIN 计划区分原双临时树、仅去重移除、当前只排序有界键三种查询。

最终边界复查修正两处行为：自由文本以方括号/花括号开头但不是 JSON 时，保留普通业务说明；严格结构字段仍按结构规则处理。打开目标期间主动取消时，将 Android OperationCanceledException 按已记录取消原因结算；未主动取消的异常仍为失败。新增 slow-open Provider 旅程真实复现前者的取消路径，不跳过失败测试。

<a id="history-hxa-211-task-specification-2026-09-20"></a>

## HXA-211 原任务规格：按会话导出 JSONL 执行记录

前置条件：[ADR-AGENT-005](../../adr/agent/005-session-jsonl-export.md) 已接受；不依赖 191/207/206、PRoot 或真实模型账号。

### 范围与验收要求

- 应用能力：用户在会话中发起，通过应用服务导出；不注册 Agent 工具，不调用模型，不重放工具。
- 允许 core/storage 的只读快照与来源映射、应用服务、会话导出入口与系统文档输出、合成格式样例和独立校验器、测试/docs。避免修改 191 主题和 207 扩展文件；共享入口改动在集成时单独核对。
- 格式遵循 ADR：消息、Turn、模型调用、工具调用/结果、压缩边界、用量/终止原因、稳定 ID、大内容引用、版本、完成尾。历史缺失显式 unknown，不推测补值。
- 首版固定上限：内联文本最多 32 KiB UTF-8；单行最多 256 KiB；关系快照暂存和最终 JSONL 各最多 128 MiB；流式交付缓冲 32 KiB。阈值超限按 ADR 显式引用/省略或失败，不能静默截断后显示完整。
- 选定单会话的一致关系快照先落本地有界暂存；不在数据库事务中等待 SAF 输出。内容在事务外按稳定引用校验；并发删除或变更显式可见。
- 首版为单个 JSONL，大内容 reference_only 可能需要原设备，不承诺自包含备份。字段排除与自由正文脱敏边界按 ADR；不导出凭据配置、Secret、认证 header/cookie 或可复用授权证明。
- 取消、磁盘满、目标撤权、写入/关闭失败、进程死亡不能报告成功；仅清理本次暂存和新建的不完整目标。

### 验证入口

原实施要求遵循[公共验收规则](../../development/verification-matrix.md)。

| 验收面 | 命令或证据入口 |
| --- | --- |
| 主机 | `./scripts/check-all.sh --all`；新增格式编码/解析测试，覆盖转义、稳定身份、版本、限额和完成尾 |
| 数据快照 | 新增 SessionExportSnapshotDeviceTest：活动调用/压缩/删除竞态、旧数据、跨会话隔离、引用完整性 |
| Android 输出 | 新增 SessionExportJourneyDeviceTest：API29/36 × consumer/developer，实际创建/读取 JSONL、取消、写入/关闭失败及两阶段进程死亡 |
| 独立消费 | 合成样例和独立解析器重建消息顺序及调用关系；大内容未获取时报告材料不完整 |
| 资源 | 大会话、单行/总量/暂存上限、慢目标取消；保存制品身份及峰值证据，不以小 fixture 代替压力验证 |

### 交付

代码、[格式规范](../../architecture/session-export.md)、合成样例、校验器和任务专属证据一起提交。通过后更新完成记录与索引；外部 Provider/OEM 未验证项保留。不得将源检查或 accepted ADR 当成功能交付。

## 复跑入口

- `./gradlew :app:testConsumerDebugUnitTest --tests 'com.hilex.app.export.*' :app:assembleConsumerDebug :infrastructure:storage:testDebugUnitTest :infrastructure:storage:assembleDebugAndroidTest detekt`
- `python3 scripts/with-host-slot.py -- ./scripts/check-all.sh --all`
