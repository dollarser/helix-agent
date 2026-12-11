# Bug Fix: CLI Runtime eagerly initialized four TLS clients on cold bind

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: runtime cli-app service lifecycle

## Problem

API29 Runtime cold creation crashed with OutOfMemoryError while initializing OkHttp certificate chains in OkHttpGrokDeviceTransport. onCreate eagerly constructed all four OAuth transports/controllers, including for account-free fixture Jobs and status queries.

## Impact

The defect obstructed production subscription recovery or caused the requested model/lifecycle behavior to differ from the persisted user selection.

## Root cause

API29 Runtime cold creation crashed with OutOfMemoryError while initializing OkHttp certificate chains in OkHttpGrokDeviceTransport. onCreate eagerly constructed all four OAuth transports/controllers, including for account-free fixture Jobs and status queries.

## Fix and invariants

OAuth transports and controllers now initialize lazily when the selected platform needs them. onDestroy closes only initialized transports and does not create unused clients while cleaning up. There are no TLS trust, certificate-validation, credential or dependency changes.

## Alternatives considered

Increasing the heap or suppressing OOM would hide the unnecessary work. Initializing all platforms for every bind is not needed for the active Job. On-demand initialization retains each platform implementation and its resource cleanup.

## Regression verification

`CliGoalProcessKillDeviceTest` and `run-cli-goal-process-kill.py` use an account-free DEBUG wait model with the production Goal, Chat, subscription adapter and independent Runtime. Kill the main process with an active Job. Check that the original binding and request hash survive, no new `cli.job_prepared` appears, Goal stays PAUSED and budget stays charged. Cancel and reconcile the original Job, then restore the fixture settings.

## Residual risk

The successful cold/debug recovery matrix does not establish paid-account network memory acceptance. Real transport/refresh behavior remains covered by the existing JVM tests; user-excluded paid calls were not performed.

## Related records

- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
