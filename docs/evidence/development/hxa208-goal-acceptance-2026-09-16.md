# HXA-208 Goal 连续运行与完整工具验收

设计决策见 [ADR-GOAL-001](../../adr/goal/001-lifecycle-and-completion.md)，实现范围见 [HXA-208 完成记录](../../completion-records/HXA-208.md)，当前入口见[实施状态](../../development/status.md)。

## 已实现契约

- Goal 模式发送创建或继续本会话目标；用户启动后，同一 AgentRuntime 在前轮持久结算后发起下一轮；同会话有多个目标时优先沿用最近实际使用的未完成目标，Activity 退后台不解除激活，FGS 跨轮保持。正常完成、阻塞、预算、取消、输入等待及异常仍由原状态机处理。
- `GoalContinuationDriver` 只拥有进程内激活、前轮身份与交接；Room/GoalRunCoordinator 拥有状态和累计账本；ForegroundController/Service 拥有 Android 运行窗口。没有第二套执行循环或预算。
- 停止及新用户输入先解除激活；新输入等待旧轮结算再准入。重复/旧前轮请求、会话或 Provider 快照变化不能多启动一轮。系统拒绝启动/提升前台服务、服务丢失、Android 超时均收口，`SYSTEM_PAUSED(FGS_*)` 有可读说明。
- `create_goal`、`get_goal`、`update_goal` 是生产 Registry/Dispatcher 工具。读取包含目标、状态、armed、revision、待结算编辑、上一结果及累计预算。创建、目标/预算编辑和 active/paused 必须来自当前直接用户请求；自动轮/重试没有该来源。原文引用检查不宣称独立理解或证明用户语义。
- `update_goal` 要求 id/expected_revision；目标最长 16,384 字符，预算包含模型调用、工具调用、总 token、总时长、单轮时长及既有重试配置。完成/进度/阻塞报告有 summary，兼容 `goal.report`，仍由正常 Turn 结算消费，不能替代实际工作。
- Room19 的 `goal_controls` 保存归属、CAS 和待结算修改。目标创建、归属和首次 UI run 准入同事务；模型创建的首次 run 在创建轮结束后才开始。创建轮保留原 Turn 预算，之后各 Goal run 共享持久 Goal 额度。
- 编辑在当前轮成功结算后原子应用目标/预算/版本；失败、取消和恢复丢弃尚未生效修改。UI 目标与预算编辑同样检查版本，禁止覆盖待结算修改；Plan 绑定目标不绕过计划审阅。删除检查待结算修改，会话永久删除清理其所属 Goal。
- 进程恢复保持未激活状态，清理待生效编辑、结算预算预留、保留已执行结果；不自动重放未知副作用。暂停解除激活，READY/BLOCKED/INPUT_REQUIRED 保留实际状态，活跃轮结算后停在 PAUSED；显式取消的既有终态语义不变。

## 验证方法

统一可重跑命令：`bash scripts/debug/2026-09-16/run-goal-acceptance.sh`，需配置 JDK17 和 Android SDK。该脚本串行执行 Gradle 写入，避免多个 Gradle 进程争用同一 Kotlin 增量缓存。

## 验收边界

没有引入定时或外部 Channel 自动激活，也不增加任何执行期授权。系统强停、进程回收、Doze/服务限额仍可中断运行，用户打开应用后显式继续；不承诺永久后台驻留。工具完成报告不是独立质量认证。真实账号、OEM 真机、长稳与发布属于各自验收，需分别验证。本次交付不复制 DSH 源码，也不把 Helix 改为 event sourcing。

## 复跑入口

- `./scripts/check-all.sh --all`
