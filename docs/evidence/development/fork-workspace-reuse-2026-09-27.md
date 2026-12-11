# Fork 复用 Workspace

> 后续所有者调整了不可用目录行为：改为新空目录恢复，见[后续变更与审查](recoverable-workspace-2026-09-27.md)。本文测试计数为此前快照，不代表后续变更验收。

日期：2026-09-27。所有者明确要求 fork 复用来源 Workspace；按当前 [ADR-AGENT-007](../../adr/agent/007-session-fork.md) 与 [ADR-WORKSPACE-004](../../adr/workspace/004-workspace-binding.md) 实施。保留此前 HXA-227 未提交改动，不把其旧设备通过结果外推到本次新行为。

## 行为与边界

- fork 在原有 Room 事务内读取来源绑定，用相同 workspaceId 与 relativePath 创建新会话；不额外分配默认目录，不复制文件或创建 worktree。
- source directoryRef 与绑定必须一致，绑定缺失、不一致或 Workspace 非 READY 时失败并回滚；实际 Path/SAF 能力与系统授权在使用时照常检查。
- 两会话共享实时文件，原始 owner 不变；独立 binding revision，之后切换目录互不跟随。新会话权限/RunControl 使用已有默认规则，不复制授权、审批、执行状态或 Goal。
- 既有会话、产物和请求引用继续保护共享目录，删除来源不能因 owner 消失清理分支仍引用的资源。默认新会话仍创建独立目录；既有 fork 的绑定不批量改写。
- 不修改 Room v1 schema、Dispatcher、permission/effect owner 或 cleanup owner。
