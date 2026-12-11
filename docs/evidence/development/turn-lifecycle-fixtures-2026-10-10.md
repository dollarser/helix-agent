# 测试生命周期夹具与生产桥隔离（2026-10-10）

HXA-256，起点 `045be56e`。所有者要求继续完成架构/测试维护审查，逐项提交，允许自有模拟器及现有模型验证。当前切片不改变生产预算、授权、Room schema 或 Engine 执行身份。

## 实施与测试保留

32 个设备测试文件的原 163 个测试保留。三个 deprecated TurnCoordinator 桥移入 AndroidTest；测试结算、review 和终态事务回调经真实 TurnEngine，构造归属保留原 Room、可变时钟和 ID 闭包。未绑定 coordinator 必须失败，不猜全局容器。生产 TurnSettlement 的无调用包装移除，其实际事务实现保留。新增两项设备回归验证原时钟/ID 以及未注册无副作用失败。

依据 accepted ADR-AGENT-001 单一 Engine、持久状态与取消语义；采用[审查](../../research/topics/architecture-and-test-maintenance-audit-2026-10-10.md)中的 Codex 真实实现测试组织原则，未复制竞品代码。用 WeakHashMap 保存测试构造归属，不存执行状态、Job 或新授权。

旧预算用例按所有者已批准的 DSH 契约改名和更新：累计用量恢复结算一次，重复恢复不重复结算，PAUSED 可启动新轮；取消和原用量仍核对。Goal continuation 首次自动轮为 `1/maxGoalRounds`，人工首轮不计；负断言改为检查新格式前缀，避免格式变化让旧负断言失效。未删除测试或降低 256 轮边界。

旧 UI 模型夹具曾继承其他测试的 128 输出上限，诊断明确为 OUTPUT_TOKEN_LIMIT；改为独立有限默认预算、等待配置持久状态，结束恢复原预算。真实压缩夹具明确 8192 输出上限，仍核对三次摘要、原约束、无消息删除和无 pending 请求。直接 Room seed 后通过正常 openSession 刷新同会话，再等待界面 idle 与同 Engine 无 active execution；不将缓存界面的拒绝入口误判为模型请求已发出。

原始 instrumentation 的 `sendStatus(0, {stream})` 是诊断输出而非测试。解析器只忽略这一精确组合，不制造 pass；缺 class/test、未结束、diagnostic-only、其他额外字段继续失败。

## 主机与制品

完整默认构建命令：`python3 scripts/with-host-slot.py -- ./gradlew spotlessApply test detekt spotlessCheck lintConsumerDebug lintDeveloperDebug :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest`。
进程恢复初次 after-script 失败原因另记：seed 的历史时间使会话在首屏以下，旧脚本不滚动；后续发现旧 host 文本含连字符，中文 IME 生成全角且与当前设备断言 `214001214` 不一致。修正 host 导航和精确 fixture 输入，不修改恢复、取消、UNKNOWN 或禁止重执行的断言。恢复阶段仍需实际 PID 死亡/重开证据，Activity 重建不能代替。
