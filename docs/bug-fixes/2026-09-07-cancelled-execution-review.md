# Bug Fix: Dispatcher 执行后取消、超时和输出拒绝的效果分类

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102

以下按独立缺陷保留当时的原因、失败与验收范围；各节的 fixed 只指原候选，不合并测试计数或把后续通过回填到早期失败。当前契约仍查主题 ADR。

## Problem

<a id="case-2026-09-07-cancelled-execution-review"></a>

### Cancellation after execution lost its unknown-effect review signal

Affected modules: tools/framework

The dispatcher described cancellation after execution as having unknown side effects but returned requiresReview=false. ChatService derives NEEDS_REVIEW from this flag when settling returned failures.

<a id="case-2026-09-07-timeout-execution-boundary"></a>

### Timeout outcomes did not distinguish executor submission

Affected modules: tools/framework

An expired budget before executor submission and a timeout after submission returned indistinguishable effect flags. The former did not confirm zero effects; the latter did not request review.

<a id="case-2026-09-07-invalid-output-effect-review"></a>

### Invalid executor output lost the effect-review signal

Affected modules: tools/framework

Output-schema rejection runs after the executor completes. It returned INVALID_OUTPUT with requiresReview=false, so ChatService could settle the call as ordinary FAILED despite possible effects from execution.

## Impact

### Cancellation after execution lost its unknown-effect review signal

An interrupted executor could have made changes before cancellation, yet its call would be settled as ordinary FAILED instead of NEEDS_REVIEW.

### Timeout outcomes did not distinguish executor submission

ChatService could settle an execution timeout as ordinary FAILED even though the worker might already have produced effects. A never-submitted attempt also lost its known zero-effect classification.

### Invalid executor output lost the effect-review signal

Rejecting an invalid result does not undo the operation. The persistent call state must preserve that distinction for review and Goal settlement.

## Root cause

### Cancellation after execution lost its unknown-effect review signal

The Cancelled executor branch used the default ExecutionFailed.requiresReview value despite explicitly declaring unknown effects in its detail.

### Timeout outcomes did not distinguish executor submission

executeWithinDeadline returned the same TimedOut singleton for both boundaries, and its conversion to ExecutionFailed used default flags.

### Invalid executor output lost the effect-review signal

The post-execution bindOutput failure used the default review flag, even though it could no longer verify a successful outcome.

## Fix and invariants

### Cancellation after execution lost its unknown-effect review signal

The Cancelled branch now sets requiresReview=true and retains sideEffectFree=false and CANCELLED_AFTER_START. Cancellation before execution continues to return the distinct Cancelled dispatch outcome. No automatic retry or approval behavior is added.

### Timeout outcomes did not distinguish executor submission

The private deadline helper now returns null only when the deadline expires before submission. The caller emits TIMEOUT with sideEffectFree=true and requiresReview=false for that case. Submitted or executor-reported timeouts keep TIMEOUT with sideEffectFree=false and requiresReview=true. Interrupt remains best effort. Existing bounded retry limits and proof handling are unchanged; confirming zero effects is not an unlimited retry permission.

### Invalid executor output lost the effect-review signal

INVALID_OUTPUT now carries requiresReview=true and retains sideEffectFree=false. The invalid payload remains rejected, no output hash is published, and this change does not permit technical retry or expand approval authority. ChatService already maps this signal to NEEDS_REVIEW.

## Alternatives considered

### Cancellation after execution lost its unknown-effect review signal

Changing every failure to require review would conflate known terminal failures with uncertain effects. The correction targets the executor cancellation contract, which explicitly declares uncertainty.

### Timeout outcomes did not distinguish executor submission

Marking every timeout uncertain would discard the explicit never-submitted boundary. Marking submitted timeouts effect-free would claim knowledge the framework does not have. The nullable private result keeps this distinction internal without expanding public executor result variants.

### Invalid executor output lost the effect-review signal

Accepting malformed output would bypass the registered schema. Treating rejection as no execution would deny effects that may already exist. Explicitly preserving uncertainty keeps validation and execution facts separate.

## Regression verification

Exercise cancellation before start, executor-reported cancellation and watchdog interruption of a blocked executor. Check review and effect flags against whether the executor was entered. Exhaust the budget before submission and check both flags without entering the executor. For a watchdog timeout, verify the deadline and a single executor entry. Feed invalid output after execution and check that validation preserves uncertainty and review.

For invalid output, increment an executor-side counter and assert `INVALID_OUTPUT`, no output hash, review required and `sideEffectFree=false`.

## Residual risk

### Cancellation after execution lost its unknown-effect review signal

This verifies dispatcher behavior with an actual blocked JVM worker, not device process death. The ChatService flag-to-NEEDS_REVIEW path was inspected, not newly exercised end to end in this change. Timeout and other execution boundaries remain separately under review.

### Timeout outcomes did not distinguish executor submission

Tests cover JVM submission/deadline behavior, not file-write SIGKILL or a new device-level conversation recovery run. The executor can continue after a best-effort interrupt, which is why the submitted outcome remains uncertain.

### Invalid executor output lost the effect-review signal

The ChatService mapping was source-checked; this change does not add a new device-level malformed-output scenario. The preceding2620-test full-repository snapshot predates this correction and remains separately scoped.

## Related records

- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
