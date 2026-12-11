# Bug Fix: PRoot job could start before owner death registration

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: PRoot owned submission

## Problem

Owned submission queued the job before registering its owner Binder death listener.

## Impact

A command could run even when linkToDeath then reported that its owner was already dead.

## Root cause

submitOwned called the legacy submit method first. That method started asynchronous execution before owned submission established its lifecycle cancellation source.

## Fix and invariants

A shared synchronized admission path performs duplicate/budget checks, writes the original pending record, installs the cancellation flag and owner listener, and only then queues execution. Already-dead registration therefore marks the pending job cancelled before command launch. Duplicate submissions retain their original owner. Legacy callers continue through the same admission path without an owner.

## Alternatives considered

A separate isBinderAlive check races with subsequent death. Registering after queueing and then cancelling permits effects before cancellation. Registering before creating the pending identity would make the cancellation callback target an unknown job.

## Regression verification

Delay owner link registration and throw `RemoteException`. Check that the runner settles CANCELLED and the file the command would have created is absent.

## Residual risk

The dead-at-registration test uses a controlled Binder fixture and real runner execution, not a separate caller process. Real running-owner death has its own SIGKILL coverage. Queued-owner death and release/duplicate race coverage remain separate checks.

## Related records

- [Owner death handling](2026-09-07-proot-owner-death-not-cancelled.md)
- [Runtime lifecycle](../adr/runtime/001-execution-domains.md)
- [Result recovery gap](../evidence/development/proot-result-durable-recovery-gap.md)
