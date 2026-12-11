# DSH 预算契约对齐

日期：2026-10-07。来源：所有者要求预算部分完全参考 DSH，并明确允许按新契约更新断言、完整回归。参考固定提交 `0d1f50007f9bca3f52b06e1c3074fa14d5fb0720` 的 agent-loop、goal、goal-round-driver 与 compaction-basic 文档及实现；参考材料未复制为项目代码。

## 实现范围

- 普通 Turn 不再由累计输入/输出 token、模型调用数或工具轮数终止；用量仍持久记录。单次输出上限、模型窗口容量和协议边界继续生效。
- 普通请求及摘要请求均不再读取旧的独立输入额度。压缩按模型上下文窗口判断，与累计任务用量分离；本次不替换 Helix 已接受的摘要内容、选择及图像策略。
- Goal 只保留自动轮数限制，默认 256。按持久化 run/turn 绑定计算，人工输入与恢复不消耗自动轮数，取消不退还已经开始的轮数。第 257 轮准入被阻止；显式提高额度后可解除阻塞。
- 旧配置字段保留读取兼容，不再作为执行额度。无需变更数据库 schema。资源账本、预留身份、恰好一次结算、取消、UNKNOWN 核查和运行时租期继续保留。
- 异常失败不自动重试；旧本地额度失败不会自动创建后继 Turn。设置页只展示单次输出与 Goal 自动轮数两个对应选项。

有效契约见 [模型数据边界](../../adr/agent/006-model-data-budget-boundaries.md)、[Goal 生命周期](../../adr/goal/001-lifecycle-and-completion.md)和[上下文压缩](../../adr/agent/002-context-compaction.md)。

```sh
./gradlew spotlessApply test detekt \
  :app:assembleDeveloperDebug :app:assembleConsumerDebug \
  :app:assembleDeveloperDebugAndroidTest :app:assembleConsumerDebugAndroidTest \
  :app:lintDeveloperDebug :app:lintConsumerDebug --offline
```

- runner：`scripts/run-owned-emulator.py`，instrumentation 为 `com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner`，`--raw-results --timeout 900`。运行 GoalRoundAllowance、GoalRunCoordinator、GoalContinuation、GoalUsageReservations、GoalTimeLease、GoalLeaseClock、GoalModelCancellation、RunControlSettingsUi、GoalReminderControls 九个 DeviceTest 类。
