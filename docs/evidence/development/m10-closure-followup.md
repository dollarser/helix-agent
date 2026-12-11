# M10 验收收尾跟进

M11 合入后的功能回归、统一交互和长稳验证按阶段进行。[合并验证方法](main-merged-verification.md) · [实施状态](../../development/status.md)

## 连续长稳与原生对照

24 小时负载要求同一进程连续采样。实验门限为相对初始值 FD +8、线程 +16、PSS +96 MiB。采样中断超过 90 秒或进程提前退出须重新起算。WebView 的 JNI 弱引用增长可用移除 Helix host/client 和 instrumentation 的原生 Activity 隔离；改变 Activity Context 时还要观察 Binder 增长。Room/FGS 负载使用 `meminfo --local` 对照完整采样，检查采样动作本身是否增加图形 FD。[WebView 原生对照调查](webview-native-reference-investigation.md)

## 真实 crash/ANR

- 新增仅 Debug、受系统 `android.permission.DUMP` 保护的 `DiagnosticFailureActivity`，
  用普通应用进程触发异常/主线程阻塞，避开 instrumentation 自己的异常处理器。
  Release 不包含该组件。没有生产入口或新增模型工具。
- 真实 crash 暴露 `recordCrash()` 使用异步 preferences 写入，退出后摘要丢失，
  新进程读到历史异常类型。已改同步写入有界摘要，`finally` 保证继续委托系统异常处理器。
- ANR 用输入分发超时触发，经系统对话框结束进程。在新进程核对退出类型、摘要和时间窗口。直接 force-stop 产生 `USER_REQUESTED`，不能据此认定发生 ANR。

先安装同一源码构建的 Standard Debug 和 AndroidTest APK，将 `SERIAL` 设为目标模拟器序列号，`PHASE` 设为 `crash` 或 `anr`，`OUTPUT_DIR` 设为 `build/` 下尚未创建的目录。

```bash
python3 -B scripts/accept-hxa104-process-death.py "${SERIAL:?}" --phase "${PHASE:?}" --output "${OUTPUT_DIR:?}"
```

## ADR-AGENT-004 审查

设计的只读、无授权继承、共享父预算和无递归方向有合理性，但不能将现有 Spike 当作生产证明。
本轮反例证实负数 usage、累计整数溢出和 completion 自报 trusted 能绕过原模型边界；
已补反例并修复。并发准入的读/检查/写也改为在共享 journal 上原子执行，
新增 20 个同时准入者、跨 coordinator 实例共用两个槽位的测试。

ADR 已接受架构约束，依据和阶段划分详见 [ADR-AGENT-004](../../adr/agent/004-bounded-delegation.md)。
模型收益、真实 Room graph kill-point 与物理资源证据仍是生产启用门禁；没有将 Spike 接入产品。

## 固定评测与工具回填

Chat Completions、Responses 和 Messages 均经生产调度路径回填。Provider 调用标识与本地执行标识分别核对，模型收到有界完整 payload，时间线使用 512 字摘要。浏览器点击检查 DOM 变化，JavaScript 在实际启动后取消，Plan 预载规范来源，模型输出触及长度上限时标记截断。

Skill 导入检查路径穿越。LAN 授权绑定用户设置的 host/port 并支持即时撤销。MCP 取消以合成服务收到调用为观察点，A2A 恢复查询原 Task ID 并检查发送计数保持不变。Accessibility 另查旧 token 刷新、前台包切换后暂停，以及模型拒绝支付动作与宿主 `SENSITIVE_UI` 权限检查。

Root 负向用例以受控系统授权和时钟驱动生产调度链，分别检查缺少能力、会话过期和工具未注册时特权端口均未被调用。物理设备的授权与撤销需独立验证。

## Goal 运行、预算与提醒

早期仅有 ledger 组件，普通 GOAL 模式 Turn 无法证明跨 run 计账。生产协调器接线后，创建只保存 READY；显式 Continue 经原有附件、出网确认与服务路径绑定 Goal、run 和 Turn。模型与工具先持久预留再执行，旧回调不能写低用量，预算耗尽在事务内暂停 Goal 并关闭 run。未知副作用保留待核查，恢复不返还已消费额度，也不重放调用。

## HXA-102：Goal 单调时钟执行窗口

GoalTimeBudget 以单调时钟预留至多 5 秒的窗口，续约前检查剩余额度，结算完整观测耗时。工具执行期限取剩余时长与工具上限的较小值。真实进程 SIGKILL 后核对未结预留与中断审计；模型流在响应头前与部分正文后分别强杀，覆盖三协议。Stop/超时会取消实际 OkHttp Call，避免等待下一段正文或读超时。

提醒以完整 Goal ID 区分通知与 PendingIntent。发布前核对 WorkManager 的 RUNNING 状态，替换/取消与发布串行；相同检查点恢复时复用工作，成功记录只消费一次。系统通知栏点击及 Activity 重建均打开原会话与目标，点击不会启动 run。删除事务拒绝仍有活动 run 的 Goal，强杀用例分别在删除事务前后检查提醒清理与恢复。预算编辑覆盖非法输入、取消、保存重试及显式 Continue。

## M11 与后端恢复修复

- CLI 修复握手/提交时的 Binder 死亡与 RemoteException 分类、不可读 PFD、上传提前接受和后台写入 EPIPE。等待中断会取消原 Job；读取结果后先在 App 保存，再显式确认。未确认结果过期时显示过期状态，Runtime 不可用时仍可查看已保存回复。
- 订阅探测要求固定文本及服务端完成事件，限制单行和总读取大小；目录拒绝错误结构。刷新取消与临时错误分别处理。四平台 fixture 覆盖与真实账号边界见[合并验证方法](main-merged-verification.md)。
- 审批等待、文件发布、浏览器或 Accessibility 动作、MCP、A2A、QuickJS、CLI 与 PRoot 在中断恢复时保留原调用和执行身份。已执行但未结算的调用进入待核查，输出验证失败也要保留可能已发生的副作用。

## 2026-09-07 PRoot 非破坏性结果取回原语

`TX_JOB_FETCH_RESULT` 对成功、未过期、未确认且归档存在的原 Job 返回只读 PFD 和终态记录。客户端核对记录及长度，取回本身不导入、不执行、不确认。用例覆盖同一结果的重复读取，以及过期、已确认、归档缺失和仍运行时的拒绝条件。

结果须先私有保存并回读，再对原 Job 精确 ACK。在 ACK 交接前后分别强杀，从 ChatScreen 恢复后核对原 Job、输入及预算。[合并验证方法](main-merged-verification.md) · [HXA-102 完成记录](../../completion-records/HXA-102.md)
