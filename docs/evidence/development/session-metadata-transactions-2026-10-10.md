# 会话元数据事务职责验证

日期：2026-10-10。范围：[HXA-258](../../completion-records/HXA-258.md)，承接架构/测试维护审查；所有者授权继续实施、逐项提交、自有模拟器验证。没有覆盖日常APK、操作真机或调用真实模型。

## 实现与取舍

SessionCatalog集中原会话创建、草稿持久化、分支、标题、归档、工作区绑定审计，以及模型默认/运行配置的Room原子事务。共享原storage、clock、ID、SessionRunControlStore、工作区恢复与目录解析器。ChatService保留原动作队列、turnGate/submissionGate、输入归属、Provider可选性、Dispatcher重验、取消与页面反馈；同一Engine和冻结的执行配置不变。原相关会话写入不再散落于ChatService，读取和必要应用仲裁继续保留，不能称最终薄facade。

参考[OpenCode的职责及持久准入边界](https://raw.githubusercontent.com/anomalyco/opencode/dev/AGENTS.md)和[Android分层与单一事实来源](https://developer.android.com/topic/architecture/recommendations)，选取实际事务边界而非每个点击一层use case；没有复制参考代码或引入新框架。Room回滚不证明文件系统副作用也回滚。

## 主机

默认命令：`python3 scripts/with-host-slot.py -- ./gradlew spotlessApply test detekt spotlessCheck lintConsumerDebug lintDeveloperDebug :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest`。

Provider 夹具按真实接口补齐 imageSource、testStatus 和 ID，普通回答夹具显式设置会话额度。
`OUTPUT_TOKEN_LIMIT` 可来自 TurnBudgetTracker 的实际输出上限，也可来自 ModelStreamState 收到的 `finishReason=length`。归因需核对实际 max_tokens、有效上下文与 provider 用量。
