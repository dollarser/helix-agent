# DSH 预算收尾：压缩、恢复、渠道与日常安装

日期：2026-10-08。所有者要求完成预算改动剩余可完成事项，并要求后续优化和新功能尽量调研相关 Agent 竞品。预算行为仍参考 DSH 固定提交 `0d1f50007f9bca3f52b06e1c3074fa14d5fb0720`，不复制参考代码；前轮实现和主机结果见[预算对齐记录](dsh-budget-policy-2026-10-07.md)。

## 本轮范围与设计

普通 Turn 累计资源用量只统计、Goal 默认 256 自动轮次的生产实现未再次改动。本轮补全既有设备测试与回环模型夹具，完成压缩、实际进程死亡、双渠道/两 API 验证及日常模拟器安装。后台 AUTO 和用户 promotion 属于独立新功能，不作为预算验收的隐含实现；本轮不将其报告为已交付。

- `ChatCompactionFlowDeviceTest`：旧模型调用额度为 1 时摘要和后续请求仍完成；近窗口压力下旧输入额度、累计额度均为 1 仍完成两次摘要及原请求。保留手动摘要、取消、可恢复摘要失败重试和原文不变检查。Goal 摘要只记账，`goal.report` 通过原 Dispatcher 完成任务，超过旧模型调用额度不会阻塞。
- `LongTurnCompactionDeviceTest`：实际步骤用量、重复压缩、不可分段容量、无收益、原工具配对、取消/发布边界和数据库重开。
- `GoalProcessKillDeviceTest`：两次真实 SIGKILL 后记录自动轮数、预留用量及中断结果；不恢复进程内自动激活，不重复结算，不以旧时长/资源额度拒绝第三轮。
- 回环服务只在请求提供工具时生成 Goal 状态工具响应，摘要请求得到文本。夹具本身不授予权限；结果继续走生产准入、调度和审计路径。
- 项目现有服务/Room 测试检查目录共享、历史隔离、重开、删除保留、活动调用与事务回滚；不是完整项目 UI 或项目记忆端到端验收。

主机命令：`./gradlew test detekt spotlessCheck :app:lintDeveloperDebug :app:lintConsumerDebug --offline`，结果成功。双渠道 APK/AndroidTest APK、Storage AndroidTest APK 构建成功。文档/source 与 diff 检查另在收尾执行。

## 改动审查与剩余边界

预算生产改动集中于 `core/model`、`core/agent` 的预算/压缩/Goal 契约，以及 app 的准入、账本、恢复和预算设置页；本轮新增改动仅为上述两组设备测试、共享回环夹具、调试 runner 和证据。`GoalRoundAllowance.kt`、`GoalRoundAllowanceDeviceTest.kt` 属于前轮预算交付。工作树另有 Mobile Use 设置、插件/会话选择和启动优化，资源字符串及部分 UI 文件共享；提交时需按功能及共享 hunks 分组，不能整树纳入预算提交。

竞品参考要求已写入根 `AGENTS.md`：选择实现前尽量阅读相关 Agent 的一手文档/源码，结合 Android、权限、持久事实和当前范围记录采用点及取舍。未提交、推送、发布或调用真实账号。

## 2026-10-09 提交前复核

所有者授权每完成一项任务提交一次。当前工作树复跑 `./gradlew test detekt spotlessCheck :app:lintDeveloperDebug :app:lintConsumerDebug :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest --offline`，49 秒成功，940 个任务（21 执行）。预算 checkpoint 按生产/测试路径和共享资源键分组；Mobile Use、启动优化和其他历史调试脚本保留未暂存，不随此提交。历史设备矩阵仍按上文日期记录，未冒称本日重跑。

历史材料维护（2026-10-10）：本页提及的`dsh-install-daily.py`已退役；以上为当时执行记录，现行入口与删除来源见[整理摘要](historical-version-retirement-2026-10-10.md)。
