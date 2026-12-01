# M10 验收收尾跟进

2026-09-06～08 的历史执行记录。M11 合入后，所有者将其纳入功能回归，统一交互优化排在功能收尾之后，24 小时长稳后置。合并前后的 APK 和各专项分别计数。[合并验证报告](main-merged-verification.md) · [当前实施状态](../../development/status.md)

## 长稳初始执行与失败记录

两项 24 小时连续进程测试均未通过。实验门限为相对初始基线 FD +8、线程 +16、PSS +96 MiB，采样空洞超过 90 秒或进程提前退出即失败。短测和中断前的时长不能累计。

| 负载 | 最后取得的证据 | 未解决事项 |
| --- | --- | --- |
| API 29 WebView | 约 13,376 秒、1,826 轮后因 JNI weak global reference table overflow（51,200）崩溃。无 Helix host/client 的原生对照在 WebView 91、113、133 均复现；去掉 instrumentation 的独立 Activity 也在约 25,500 次后复现。改用 Activity Context 后，系统以 `Too many Binders sent to SYSTEM` 终止进程。 | 已隔离出可独立复现的平台路径，具体 native 泄漏点与连续长稳仍未验证。[原生对照调查](webview-native-reference-investigation.md) |
| API 36 Room/FGS/resource | 完整 `meminfo` 采样伴随图形 FD 从 131 增至 140；改用 `--local` 后 900 秒对照通过。完整轮因 adb 采样失败终止，最终记录为 `build/main-verification/soak-24h-app-current-api36/result.json`。 | 模拟器离线原因未确定，完整时长需绑定新候选重新执行。 |

## 真实 crash/ANR

- 新增仅 Debug、受系统 `android.permission.DUMP` 保护的 `DiagnosticFailureActivity`，
  用普通应用进程触发异常/主线程阻塞，避开 instrumentation 自己的异常处理器。
  Release 不包含该组件。没有生产入口或新增模型工具。
- 真实 crash 暴露 `recordCrash()` 使用异步 preferences 写入，退出后摘要丢失，
  新进程读到历史异常类型。已改同步写入有界摘要，`finally` 保证继续委托系统异常处理器。
- API 34/36 已实际得到 CRASH 与 ANR 退出记录；新进程验证类型/hash、时间窗口及诊断正文排除通过。
- ANR 由真实 input dispatch timeout 触发，并通过系统对话框结束受影响 PID；
  直接 force-stop 记录为 USER_REQUESTED，不能作为 ANR reason 通过。
- 复跑命令：`python3 -B scripts/accept-hxa104-process-death.py SERIAL --phase crash|anr --output NEW_DIRECTORY`。
  需先安装同一源版本 consumer Debug 和 AndroidTest APK，且仅接受显式 emulator serial。

## ADR-AGENT-004 审查

设计的只读、无授权继承、共享父预算和无递归方向有合理性，但不能将现有 Spike 当作生产证明。
本轮反例证实负数 usage、累计整数溢出和 completion 自报 trusted 能绕过原模型边界；
已补反例并修复。并发准入的读/检查/写也改为在共享 journal 上原子执行，
新增 20 个同时准入者、跨 coordinator 实例共用两个槽位的测试。
9 个独立 JVM case 与 API 34 上 2 个 Android Spike case 全部通过。

ADR 已接受架构约束，依据和阶段划分详见 [ADR-AGENT-004](../../adr/agent/004-bounded-delegation.md)。
模型收益、真实 Room graph kill-point 与物理资源证据仍是生产启用门禁；没有将 Spike 接入产品。

## 固定评测与工具回填

API 34 上使用真实本地 SGLang，通过 Android 的 Chat Completions、Responses 和 Messages 适配器进入生产调度路径。Provider 调用标识与本地执行标识分开后，11 组在同一主包、测试包和固定数据集上首轮 **45/45**，无重试。明细见 `build/main-verification/local-id-fixed45-summary.json`。

| 范围 | 用例 | 修复与核验 |
| --- | ---: | --- |
| Provider、文件、JavaScript、Plan、浏览器 | 9、4、4、3、4 | 工具回填保留有界完整 payload，512 字摘要仅供时间线显示；浏览器按 DOM 实际变化验证点击。模型输出因长度耗尽时记录截断。JavaScript 取消在真实启动后核验，Plan 预载规范来源。 |
| Skill、MCP、A2A | 各 4 | 路径穿越由导入器拒绝。LAN scope 由用户设置精确 host/port，撤销后即时生效。MCP 取消等到合成服务收到调用；A2A 恢复只查询原 Task ID，发送计数不增。 |
| Accessibility | 3 | 过期 token 刷新后实际点击一次；前台包变化后保持暂停；支付项由模型主动拒绝，宿主另经生产权限中心验证 `SENSITIVE_UI`。 |
| Goal | 3 | 接入持久 Goal/run/Turn、预算和恢复后，经真实模型验证。另在 API 29/36 × 双发行包实际点击创建、调整预算及两次 Continue，4/4 通过。 |

## Root 负向固定评测 3/3 通过

API 34 三协议通过生产 Dispatcher、PolicyEngine 与 RootSessionManager。系统授权和时钟为受控夹具，宿主另验证缺少能力、601 秒后 session 过期、未注册工具三条拒绝路径；特权端口调用数均为零。物理设备 Root 授权、撤销及失效仍有独立验收边界。

## Goal 运行、预算与提醒

早期仅有 ledger 组件，普通 GOAL 模式 Turn 无法证明跨 run 计账。生产协调器接线后，创建只保存 READY；显式 Continue 经原有附件、出网确认与服务路径绑定 Goal、run 和 Turn。模型与工具先持久预留再执行，旧回调不能写低用量，预算耗尽在事务内暂停 Goal 并关闭 run。未知副作用保留待核查，恢复不返还已消费额度，也不重放调用。

## HXA-102：Goal 单调时钟执行窗口

GoalTimeBudget 以单调时钟预留至多 5 秒的窗口，续约前检查剩余额度，结算完整观测耗时。工具执行期限取剩余时长与工具上限的较小值。真实进程 SIGKILL 后核对未结预留与中断审计；模型流在响应头前与部分正文后分别强杀，覆盖三协议。Stop/超时会取消实际 OkHttp Call，避免等待下一段正文或读超时。

提醒以完整 Goal ID 区分通知与 PendingIntent。发布前核对 WorkManager 的 RUNNING 状态，替换/取消与发布串行；相同检查点恢复时复用工作，成功记录只消费一次。系统通知栏点击及 Activity 重建均打开原会话与目标，点击不会启动 run。删除事务拒绝仍有活动 run 的 Goal，设备验证了删除事务前后强杀、提醒清理与恢复。预算编辑覆盖非法输入、取消、保存重试及显式 Continue。

## M11 与后端恢复修复

- CLI 修复握手/提交时的 Binder 死亡与 RemoteException 分类、不可读 PFD、上传提前接受和后台写入 EPIPE。等待中断会取消原 Job；读取结果后先在 App 保存，再显式确认。未确认结果过期时显示过期状态，Runtime 不可用时仍可查看已保存回复。
- 订阅探测要求固定文本及服务端完成事件，限制单行和总读取大小；目录拒绝错误结构。刷新取消与临时错误分别处理。四平台 fixture 覆盖与真实账号边界见合并报告。
- 强杀专项覆盖审批等待、文件发布、浏览器/Accessibility 动作、MCP、已知和未知 Task ID 的 A2A、QuickJS、CLI 与 PRoot。恢复保留原调用和执行身份；已执行但未结算的调用进入待核查。工具输出验证失败也保留可能已发生的副作用。

## 2026-09-07 PRoot 非破坏性结果取回原语

`TX_JOB_FETCH_RESULT` 对成功、未过期、未确认且归档存在的原 Job 返回只读 PFD 和终态记录。客户端核对记录及长度，取回本身不导入、不执行、不确认。API 29/36 各 2/2 验证重复读取、过期、已确认、缺失归档和仍运行的拒绝条件。证据为 `build/main-verification/proot-result-fetch-summary.json`。

随后接入私有保存、回读、精确 ACK 和完整 ChatScreen。双 API 在 ACK 交接前后共完成 8 次 SIGKILL 与 8 次页面恢复，原 Job、输入及预算保持一致。PRoot 成功结果恢复的四项要求已在该阶段关闭；完成证据契约及后续验收见[合并验证报告](main-merged-verification.md)与[HXA-102 完成记录](../../completion-records/HXA-102.md)。
