# Bug Fix: Chat requests ignored the stored session model

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: main ChatService request construction

## Problem

Both initial and tool-backfill requests used ProviderConfig.model even though SessionEntity.modelId stored the selected model. A distinct per-session selection did not reach the provider.

## Impact

The defect obstructed production subscription recovery or caused the requested model/lifecycle behavior to differ from the persisted user selection.

## Root cause

Both initial and tool-backfill requests used ProviderConfig.model even though SessionEntity.modelId stored the selected model. A distinct per-session selection did not reach the provider.

## Fix and invariants

Both request builders now use the stored session model, with the Provider default only for a legacy null model. No wire format, provider binding or credential changes were made.

## Alternatives considered

Changing the Provider default to match each session would mutate other sessions. Discarding the stored selection would preserve the wrong product behavior.

## Regression verification

`CliGoalProcessKillDeviceTest` and `run-cli-goal-process-kill.py` use an account-free DEBUG wait model with the production Goal, Chat, subscription adapter and independent Runtime. Kill the main process with an active Job. Check that the original binding and request hash survive, no new `cli.job_prepared` appears, Goal stays PAUSED and budget stays charged. Cancel and reconcile the original Job, then restore the fixture settings.

## Residual risk

Set the Provider default to `helix-fixture` and the selected model to `helix-fixture-wait`. Check both a differing selection and a legacy null model on the initial request and two tool backfills, including duplicate-wire-ID execution and result assertions. Runtime OOM is a separate failure mode.

## Related records

- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
