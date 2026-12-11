# Bug Fix: Goal 保存吞掉取消且重试遗留错误

Status: fixed
Date: 2026-09-06
Related HXA: HXA-102
Affected modules: app

## Problem

GoalEditor 与 GoalReminderControls 将 IllegalStateException 转为本地化错误，但 CancellationException 也属于该类型。保存回归中主动抛出取消后，操作 Job 正常结束而不是取消，修复前断言 Save cancellation must propagate 失败。另从源码确认保存开始时未重置 failed，失败后成功重试会保留旧错误。

## Impact

离开界面或取消操作时，协程取消语义被吞掉并可能写入不应显示的失败状态；保存重试成功后仍显示旧错误，用户无法判断操作是否完成。

## Root cause

错误映射先捕获通用状态异常，缺少取消的显式重新抛出。保存的 saving 状态在 finally 复位，但 failed 没有在新尝试开始时复位。

## Fix and invariants

保存与提醒首先重新抛出 CancellationException。保存的验证/状态异常处理独立成函数，取消不会调用失败回调；每次显式保存先清除旧失败状态。保留输入校验、按钮忙碌保护及既有持久服务调用，未改变 Goal/run/预算或审批规则。错误文本增加稳定测试标记。

## Alternatives considered

扩大异常捕获会进一步吞掉取消；只隐藏错误文本不能恢复协程语义。现保留窄异常映射和取消传播，并仅在用户发起新尝试时清除旧错误。

## Regression verification

在 Compose 测试中检查取消后保存 Job.isCancelled 且没有错误状态；用稳定状态标记定位错误，再重试并检查旧错误被清除。

- `./gradlew :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest :app:testConsumerDebugUnitTest :app:lintConsumerDebug spotlessCheck detekt --continue`

## Residual risk

取消注入回归直接覆盖保存操作；提醒分支按相同异常继承关系修正，并执行正常提醒 UI 回归，不据此声称已覆盖所有提醒取消竞态。未执行所有 API、真实模型界面、模型 SIGKILL、真机或长稳。

## Related records

- [HXA-102](../completion-records/HXA-102.md)
- [当时优化跟进](../evidence/development/main-optimization-todo.md)
