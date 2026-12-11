# Bug Fix: CLI model Jobs lost their production Turn association

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: developer subscription provider, main model collection and recovery tests

## Problem

RuntimeSubscriptionJobExecutor generated a Job ID only in memory. Main-process death lost the association between the production model call and its Runtime Job.

## Impact

The defect obstructed production subscription recovery or caused the requested model/lifecycle behavior to differ from the persisted user selection.

## Root cause

RuntimeSubscriptionJobExecutor generated a Job ID only in memory. Main-process death lost the association between the production model call and its Runtime Job.

## Fix and invariants

ChatService now installs a local coroutine context containing the Turn and model-call IDs while collecting the stream. RuntimeSubscriptionJobExecutor records a versioned cli.job_prepared event before submitting. The stable event ID prevents silently replacing the same model-call binding. Session-correlated metadata includes platform, original Job and request hash, never the body or credentials. The context is not a ModelRequest field and is not serialized to providers. Probes without Turn ownership retain their existing behavior.

## Alternatives considered

An in-memory map or success-only logging cannot survive the boundary. Reissuing a model request would create another Job instead of reconciling the original. The write-ahead event states preparation, not acceptance or completion.

## Regression verification

`CliGoalProcessKillDeviceTest` and `run-cli-goal-process-kill.py` use an account-free DEBUG wait model with the production Goal, Chat, subscription adapter and independent Runtime. Kill the main process with an active Job. Check that the original binding and request hash survive, no new `cli.job_prepared` appears, Goal stays PAUSED and budget stays charged. Cancel and reconcile the original Job, then restore the fixture settings.

## Residual risk

User-facing reconciliation remains separate. Validation uses the Runtime DEBUG fixture and production Goal/Chat/adapter pipeline, not paid-account inference.

## Related records

- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
