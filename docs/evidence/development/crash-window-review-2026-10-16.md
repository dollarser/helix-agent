# 发布前崩溃窗口与结果结算审查

日期：2026-10-16。Owner 要求解释三个崩溃窗口并在发版前修复当前可复现缺陷，允许有界 ARM64 模拟器验证，真实模型按需；不跑长稳、不改服务器、不推送发布或启动整体重构。起点为干净 `main / 91bb9e35`，原 ARM64 候选保留。

## 窗口与当前证据

原文归 [HXA-287 联合检查点](../../completion-records/HXA-287.md#原共同集成检查点)、[HXA-288](../../completion-records/HXA-288.md) 和 [Agent ADR](../../adr/agent/001-turn-coordination.md)。它们是执行前、效果后提交前、提交后通知前的故障注入时点；不是三个已知 Bug，也不是只约束未来版本。

| 窗口 | 当前路径及用户后果 | 本轮审查分类 |
| --- | --- | --- |
| 开始屏障前 | Dispatcher 的 `onExecutionStarting` 先提交 RUNNING，再调用 executor；PENDING/AWAITING_APPROVAL 恢复为开始前取消 | 已有机制；写入失败零执行有 JVM 回归，本轮增加真实 Room 故障/重开验证。屏障提交后、executor 调用前死亡则保守不确定 |
| 效果后、结果提交前 | `ToolSettlementWriter` 将结果、验证位、调用状态和 Goal 计费原子提交；外部文件/点击不在事务内 | 已有机制；SQL 失败回滚及重开后不重放验证。实际外部效果不假称已回滚 |
| 结果提交后、通知前 | 已提交结果应保留，旧 Turn 不复活；界面可以重建 | 本轮复现通知异常从 `ChatToolSettlement` 向执行循环传播，已当前修复，不留给 287 |

邻近入口还确认 `ChatToolCalls.dispatchToolCall` 未沿批量入口读取 `ExecutionFailed.requiresReview`，把执行器明确声明的不确定结果保存成 FAILED。生产模型批量入口已有判断，不能夸大为所有模型调用均丢失核查状态；直接入口仍必须一致。

## 修复与验证结果

修复限制于具名调用结果分类和可丢的界面投影：直接入口复用原批量核查判断；持久提交仍先执行且异常向上传播，界面刷新异常单独记录，不改写执行结果；批次先记录原调用结算再通知 UI。没有增加重放、第二账本、全局锁或新执行层。

独立 R8 测试生成源码移至 `build/`，避免全仓静态检查将生成文件作为生产源码扫描。

`ACTION_CLICK` 未触发复合导航项，夹具改用同一可见控件的真实触屏后四项通过。生产 APK 未变。

Room 故障注入验证精确的开始/提交/投影异常；R8 验证真实进程死亡及已提交结果恢复，后者并非精确杀在通知前。两类证据分别成立，不能互相替代。没有重跑上一候选的完整 UI、Mobile Use、真实 Qwen 或长稳矩阵；旧证据保留原来源，不自动迁移为本候选通过。

## 收口与边界

生产改动仅 `ChatToolCalls.kt`、`ChatToolSettlement.kt`；新增 5 项回归在 `ExecutionEffectBoundaryDeviceTest.kt`、`ToolSettlementRecoveryDeviceTest.kt`，另修正 `ProcessRecoveryTest.kt` 和 `TurnCommitStoreDeviceTest.kt` 的 4 项过时夹具。架构基准/窗口解释更新原 Harness 计划、策略与 Agent ADR，不新增兼容层或整体重构。

## 设计基准

不兼容旧版是可直接替换的许可；目标是当前职责合理、未来扩展/集成成本低和有实战依据。删除 ADR 的旧 v29/review-resume 兼容条款，不删除当前授权、取消、幂等与同版本恢复要求。Codex 的 thread/turn/取消身份实践仍按[既有研究](../../research/topics/tool-and-plugin-competitive-review-2026-10-15.md#10-2026-10-16-预览后重构与能力复核)采用；[MCP 取消规范](https://modelcontextprotocol.io/specification/2025-11-25/basic/utilities/cancellation)提示取消与迟到结果的竞态，[SQLite 原子提交说明](https://www.sqlite.org/atomiccommit.html)只证明数据库事务边界，不覆盖外部工具副作用。本轮读取一手资料，不复制参考实现。

只读 SQLite 用于事实核对，没有写入数据库替代 UI/模型。原候选 BUILDINFO 保留原验收快照，本轮新增证明在上述补充证据中；未改生产源码或重新构建候选。

- 读取工具标题显示完整 `scope:ws-…` 内部引用，占用多行；建议主标题使用相对文件名，完整引用放详情中，保留来源/权限事实。
- 模型配置的“本机回环（数据不出设备）”不能覆盖代理转发场景，本轮就是反例。准确表达应是“连接本机回环地址”；仅凭 URL 不能断言后端不会转发。该文案准确性问题未在本轮修复，不将正常旅程通过解释为所有界面问题已清零。
