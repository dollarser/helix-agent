# Bug Fix: 手动上下文压缩与 Goal 执行隔离

Status: fixed
Date: 2026-09-29
Related HXA: HXA-174, HXA-176, HXA-177
Affected modules: app

## Problem

Goal 模式发送 `/compact` 仍走普通输入准入，可能创建/绑定 Goal，并在压缩结束后自动续跑；用户观察到 get_goal/update_goal。压缩请求本身没有工具，错误在其外层目标生命周期与后继调度。

## Impact

只想压缩历史的用户可能意外启动目标执行、消耗目标预算或改变目标状态。

## Root cause

Turn 准入依据会话模式选择 Goal，没有区分手动维护指令；重试仍读取当前会话配置，且普通成功 Turn 会进入自动续跑调度。

## Fix and invariants

- 在统一 Turn 准入识别手动压缩及原始消息为 `/compact` 的重试，使用仅该 Turn 生效的 CHAT/无工具配置，不改变会话模式。
- 手动压缩不创建或绑定 Goal，不登记目标编辑的直接用户授权；成功准入后解除旧的进程内自动续跑资格，不修改持久 Goal。
- 仍使用现有压缩、模型预算、持久 checkpoint 与取消结算路径。已有目标状态和累计用量保持不变。
- 任务内按上下文压力触发的自动压缩不受此分支影响，继续计入原 Turn/Goal。

## Alternatives considered

不通过提示词要求模型忽略 Goal，也不隐藏活动记录掩盖调用。入口按钮单独绕过不足以覆盖手输和重试；隔离放在共同准入边界。

## Regression verification

用 `GoalInputSchedulingDeviceTest`、`ContextCompactionDeviceTest` 和 `LongTurnCompactionDeviceTest` 经过真实 ChatService/Room，覆盖无 Goal、已有暂停 Goal、运行中取消及无可压缩历史后重试。准备三轮历史以满足最近历史保护，重试等待 `retryTargetTurnId` 指向目标。检查摘要无工具、无 Goal 绑定/新建/续跑，既有 Goal、用量和所选 GOAL 模式不变。入口为 `run-compact-goal-checks.py`。

## Residual risk

使用本机 loopback 测试服务，不调用真实模型或账号。设备验证仅限 API36 定向范围，不证明所有模型或 OEM 表现。未自动提交、推送或替换已发布 APK；README 的待提交升级提醒保留。

## Related records

- [上下文压缩 ADR](../adr/agent/002-context-compaction.md)
- [输入恢复审查](2026-09-29-interaction-recovery-audit.md)
