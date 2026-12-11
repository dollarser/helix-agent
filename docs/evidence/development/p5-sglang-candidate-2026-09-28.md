# P5 SGLang Harness 候选验证（2026-09-28）

## 修复归属与诊断

- **真实工具面缺陷**：接续另一端提交 `4e634c67`。先完成 mode、session disabled、Memory、MCP discovery 等过滤，再优先排列核心文件工具、Goal 生命周期、结果回读与发现入口，最后保持 `MAX_TOOLS = 64` 截断。未增加上限、放宽 permission 或改变 Dispatcher/effect owner。
- **file-001 证据缺陷**：同提交将无 Turn 时的 `.last()` 崩溃改为 `NO_TURN_CREATED` 失败证据。
- **JS oracle 漂移**：timeout/cancel 后 executor 退出未被证明，保留 call/result/Turn 的 NEEDS_REVIEW，分别验证 audit `TIMEOUT`、`CANCELLED_AFTER_START`。测试等待边界同时接纳 NEEDS_REVIEW，避免非终态导致无效等待 180 秒。未改 Runtime/Dispatcher 安全语义。
- **Goal continuation**：按 `AgentRuntime.submit(continuousGoal=false)` 返回的 Turn ID 核验单轮续跑。增加预算后若已 BLOCKED，先执行 `recheckGoalBlocker`。断言累计用量增加 1，续跑 Turn 恰有 1 条 model-call 记录。
- **Goal plan-only oracle**：数据集目标是“拆出检查点”，不是“完成审计”。无结构化完成报告的单轮应 PAUSED/RUN_FINISHED；仅当有效报告被正常结算时允许 COMPLETED/MODEL_COMPLETED。仍要求三份文档对应的三个 checkpoint、Turn 正常完成、恰好一个 Turn，且无业务工具执行。没有引入自然语言关键词硬门禁或放宽真实审计目标的完成条件。
- **Goal approval**：生命周期 metadata 查询不再被误当成业务写入；仍要求真实 approval pending、所有业务 call 未 RUNNING/COMPLETED、目标文件不存在、Goal 未 COMPLETED。
- **证据与 runner**：工具版本清单跟随当前过滤/优先级；支持 `HELIX_P5_CASES` 定向子集，子集不标 baselineComplete；完整采集仍有失败时非零退出，不再把“收集齐”当 gate 通过。

复现完整候选：

```bash
python3 scripts/debug/2026-09-28/run-p5-sglang-harness-baseline.py \
  --output build/p5-full-candidate --emulator-port 5574
```

输出目录必须不存在；定向调用在相同命令前设置 `HELIX_P5_CASES=goal-001,goal-002,goal-003` 并使用独立输出目录。
