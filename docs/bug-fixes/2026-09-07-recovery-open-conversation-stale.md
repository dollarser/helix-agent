# Bug Fix: Open conversation missed the startup recovery commit

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: Application startup recovery, ChatService observable state

## Problem

A conversation opened while the asynchronous startup recovery was running could read the pre-recovery Turn/model-call state. Recovery later committed INTERRUPTED, but did not publish a refreshed conversation snapshot. The subscription recovery entry could remain absent.

## Impact

The user could not reach recovery actions until another operation happened to refresh the conversation. In the API36 result-recovery UI test, the database contained INTERRUPTED rows while the screen's recovery list remained empty.

## Root cause

HelixApplication invoked RecoveryCoordinatorApp on a background thread without notifying ChatService after the durable recovery transaction. ChatService's initial and open-session reads were not live Room subscriptions.

## Fix and invariants

After recovery commits, Application calls ChatService.onRecoveryCompleted. The service refreshes session rows and the currently open conversation on its own scope. This publishes persisted state without resuming a Goal, dispatching a tool, querying Runtime, granting approval or replaying a model request.

## Alternatives considered

Making the test wait for recovery before opening the screen would hide the product race. Polling Runtime or reopening the session automatically would add unnecessary effects or change user navigation. A post-commit service notification updates only the affected observable state.

## Regression verification

`RecoveryPublicationDeviceTest` opens a CREATED conversation, commits INTERRUPTED and triggers the production notification. Check that the recovery entry appears and sending clears. Kill the main process at the result handoff boundaries, use the production ChatScreen query/recover buttons and check HELIX_OK while Turn and ModelCall remain INTERRUPTED.

## Residual risk

These result-recovery UI fixtures seed call bindings and are not complete Goal-budget executions. Full Goal successful-result handoff and Runtime-unavailable local-result access remain separate follow-ups.

## Related records

- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [Result recovery gap](../evidence/development/cli-result-durable-recovery-gap.md)
- [HXA-102](../completion-records/HXA-102.md)
