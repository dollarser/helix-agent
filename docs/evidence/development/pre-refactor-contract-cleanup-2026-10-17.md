# 重构前契约清理与任务收敛

Date: 2026-10-17
Task: [HXA-303](../../completion-records/HXA-303.md)

## 起点与范围

起点 `684fbcd8`，main 干净；无既有未提交差异。CodeGraph 可用但索引滞后，以当前源码和调用者复核。没有本地技能目录；未修改历史记忆、未操作设备或真实服务，未提交/推送/发布。

## 实现与决策

- 删除 Turn/Goal 的无效预算字段和旧默认值转换，仅保存输出限额与自动轮数；用量事实和恢复流程继续独立保存。移除旧审计枚举与已无消费者的三语文案。
- 预算 shape 与会话配置列同步更新到当前预览基线，不添加旧 decoder、迁移链或双写。数据库仍为 v1，versionCode 不变；安装新构建后，不兼容预览库按既有规则重建，数据库外文件不由此删除。本轮未安装构建。
- 能力提供方声明发现配套，宿主不再按插件 ID/工具名选择配套组。配套只从当前允许的同来源描述中展开；已撤销或替换的原描述不能重新进入工作集。有限图中的环正常去重，不把互相配套误作运行依赖错误。
- 发现提示不进入安全 contractHash；发布时冻结集合，改变提示不能增加权限或修改执行语义。目标完整贡献协议仍归 286。
- 更新 286/287/288/293/294 的替换清单及行为验收；最小 Room 联合集成之后优先接 Mobile Use 完整观察/动作/恢复路径。收拢 status 的重复已完成段落，历史任务和原证据仍保留。
- 同步 Goal/压缩/输入恢复夹具：自动轮数与累计用量分开，额外模型请求检测仍保留。固定 Goal 评测记录独立 verifierVersion；保留历史数据集与原提示，禁止将修改判定器后的分数和历史预算耗尽结果作同条件对比，见 [Eval 说明](https://github.com/dollarser/helix-agent/blob/9e9b69123e0ccbb792ee22e58a8a05f0491205f4/evals/m10/README.md#current-goal-verifier)。

## 主要改动文件

| 范围 | 实现与回归入口 |
| --- | --- |
| 有效预算 | [TurnBudgets](../../../core/model/src/main/kotlin/com/hilex/core/model/TurnBudgets.kt)、[GoalBudgets](../../../core/model/src/main/kotlin/com/hilex/core/model/GoalBudgets.kt)、[RunControlStore](../../../app/src/main/kotlin/com/hilex/app/runcontrol/RunControlStore.kt)、[偏好回归](../../../app/src/test/kotlin/com/hilex/app/runcontrol/RunControlStoreTest.kt)；其余构造调用和夹具同步 |
| 当前存储基线 | [SessionRunControlEntity](../../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/entity/SessionRunControlEntity.kt)、[Repository](../../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/repository/SessionRunControlRepository.kt)、Room 导出 schema 及契约测试 |
| 插件配套声明 | [ToolDescriptor](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/ToolDescriptor.kt)、[发布快照](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/ToolDescriptorSnapshot.kt)、[工作集](../../../app/src/main/kotlin/com/hilex/app/mcp/ToolDiscoveryWorkset.kt)；Mobile Use/Browser/Documents/PRoot Job 贡献方 |
| 新反例 | [发现闭包](../../../app/src/test/kotlin/com/hilex/app/mcp/ToolDiscoveryCompanionsTest.kt)、[发布及权限不变](../../../tools/framework/src/test/kotlin/com/hilex/tools/framework/ToolDiscoveryContractTest.kt)，以及实际插件声明回归 |
| 后续任务 | [Harness 第 23.7.4 节](../../architecture/harness-refactor-plan.md#2374-当前清理基线与替换验收)、286/287/288/291/293/294、状态与索引；Tools/Goal/Storage 原主题 ADR 及 Decision history |

## 审查结论

- 本轮删除的是已失效的内部配置/审计兼容负担，未重新引入累计用量阻断或自动重试；有效输出/续跑轮数及持久用量各有回归。
- 插件贡献提供发现线索，实际授权和执行仍经过既有 Dispatcher；同源闭包、发布不可变、禁用/替换过滤和实际插件声明分别验证。
- 旧 Turn/Goal 宿主准入类型和遗留不可达分支已在 287 列出具体删除责任；完整结果/产物、MCP Resources 与上下文策略没有被局部交付宣称完成。

完整 Turn 宿主、类型化执行结果、文件/执行环境映射、MCP Resources 正文读取和统一可选上下文预算仍由各后续任务实施。当前交付不等于 286～294 完成，不改变暂缓发布或整体重构顺序。

对不兼容旧库的清空须在产品启动前明确确认。
