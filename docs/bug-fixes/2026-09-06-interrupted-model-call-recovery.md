# Bug Fix: Turn 恢复后模型调用仍显示运行中

Status: fixed
Date: 2026-09-06
Related HXA: HXA-102
Affected modules: app, core/storage

## Problem

实际 HTTP 模型流 SIGKILL 后，原恢复代码可以把 Turn/run 关闭、Goal 暂停并结算预留，却没有关闭 model_calls 中的 RUNNING 记录。新增真实 Room 回归明确失败：expected INTERRUPTED but was RUNNING。旧版本已经恢复过的 INTERRUPTED Turn 同样可能保留这类模型调用。

## Impact

同一次调用的持久状态互相矛盾：外层已经中断，模型调用仍显示运行。诊断及后续状态读取无法正确判断该次请求是否仍活跃。

## Root cause

RecoveryCoordinatorApp 只处理 Turn、ToolCall、Goal/run 与预算预留，没有处理 ModelCall。只在本次活动 Turn 上补写仍会遗漏旧版本留下的孤立运行状态。

## Fix and invariants

在同一个恢复事务中，将所属 Turn 已为 INTERRUPTED 的 RUNNING 模型调用改为 INTERRUPTED。SQL 同时覆盖本次关闭和历史遗留记录；保留 usage/requestId，不修改已完成调用、不重复提交请求、不伪造模型实际用量。仅有记录实际变化时新增一条有界计数审计，重复恢复不重复写入。未修改持久表结构或 Room 版本。

## Alternatives considered

只更新本次恢复计划内的 Turn 会遗漏历史记录；把所有终态调用重写为 INTERRUPTED 会破坏正常完成状态和已知结果。现使用所属 Turn 状态与调用状态的双条件，只修改确实遗留的运行标记。

## Regression verification

用 `ModelCallRecoveryDeviceTest` 核对当前及历史记录、已完成状态、usage/requestId 与审计幂等。让独立 HTTP fixture 持有生产 ChatService 的请求，在预算预留持久化后 SIGKILL 主进程并观察 socket EOF。重复启动后检查 Turn/run/ModelCall 为 INTERRUPTED、Goal 为 PAUSED，用量保守计账，无挂起预留或 ToolCall；对比服务端 POST 计数检查未重发。

设备回归入口包括 `ProcessRecoveryTest`、`GoalUsageReservationsDeviceTest` 和 `GoalProcessKillDeviceTest`。

- `./gradlew :core:storage:testDebugUnitTest :app:testConsumerDebugUnitTest :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest :app:lintConsumerDebug spotlessCheck detekt --continue`

## Residual risk

宿主 HTTP fixture 可在 Chat/Responses/Anthropic 的响应头等待或部分正文阶段注入 SIGKILL。配套 runner 提供模型输出并观察 socket；其他网络阶段、工具后端中断和真实服务行为需要各自的观测。

## Related records

- [ADR-GOAL-001](../adr/goal/001-lifecycle-and-completion.md)
- [HXA-102](../completion-records/HXA-102.md)
- [当时优化跟进](../evidence/development/main-optimization-todo.md)
