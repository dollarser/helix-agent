# Agent 执行与上下文

[全部决策](../README.md) · [实施状态](../../development/status.md)

## 当前有效决定

- accepted [ADR-AGENT-001](001-turn-coordination.md)：TurnEngine、batch settlement、Queue/Steer、修订重发、UNKNOWN/review、successor-Turn recovery、runtime snapshot 与 receipt；Engine/Core 既有交付追溯 HXA-220/223/234。恢复导航 HXA-274 与原生资源 HXA-277 已有界交付。2026-10-15 接受应用命令与完整 Turn 合并目标（HXA-287）及执行/产物接缝（HXA-288），HXA-287 已交付，HXA-288 的剩余接缝按其任务记录追踪；完整宿主不再等待第二消费者。
- accepted [ADR-AGENT-002](002-context-compaction.md)：有效窗口、自动压缩的输入占比、发送前输出预留、手动压缩与聊天圆环的占用口径。
- accepted [ADR-AGENT-003](003-attachments.md)：附件快照与请求物化。
- accepted [ADR-AGENT-004](004-bounded-delegation.md)：有界只读委托与工作流边界。
- accepted [ADR-AGENT-005](005-session-jsonl-export.md)：会话执行追踪、request context manifest 与用户主动 JSONL 导出；HXA-211/217 已交付。
- accepted [ADR-AGENT-006](006-model-data-budget-boundaries.md)：整次请求的工具结果与可选内容预算、诊断和停止后从已有结果继续。
- accepted [ADR-AGENT-007](007-session-fork.md)：用户主动按消息创建会话分支，交付见 [HXA-213](../../completion-records/HXA-213.md)。

- accepted [ADR-AGENT-013](013-markdown-memory.md)：Global／Project 记忆作用域、摘要前缀与受控按需读取。

- accepted [ADR-AGENT-011](011-tool-multimodal-vision-feedback.md)：Agent 自主图片读取、工具视觉回填与数据披露；所有者于 2026-09-29 接受，主机交付及设备/模型边界见 [HXA-225](../../completion-records/HXA-225.md)。

历史独立编号 008/009/010/012 已按功能边界收敛到 ADR-AGENT-001/005；决策变化见各 ADR 的 `Decision history`，旧文件不再作为当前入口。

accepted 只表示设计决定；交付与验收查实施状态和对应任务。跨主题修改同时核对[权限](../permissions/README.md)、[执行域](../runtime/README.md)与[工作目录](../workspace/README.md)，不把一个主题的许可推导成另一个主题的授权。
