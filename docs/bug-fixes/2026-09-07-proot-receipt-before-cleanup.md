# Bug Fix: PRoot reconciliation recorded receipt before payload cleanup

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: PRoot journal reconciliation

## Problem

ProotJobStore.reconcile wrote reconciledAtEpochMs before deleting payload files and ignored deleteRecursively failures.

## Impact

A receipt could claim cleanup despite retained payload. Repeated reconciliation could also replace the original receipt timestamp.

## Root cause

The commit preceded its required filesystem operation, and deletion return values were not checked.

## Fix and invariants

Reconciliation now checks all payload deletions before writing the receipt, keeps the first receipt on repetition, and leaves expired evidence unchanged. The new exact-acknowledgement method accepts only the original terminalCommit and serializes with reconciliation. A failed cleanup propagates and does not stamp the record. This does not prove App-side persistence; the product must persist verified output before calling the new ACK interface.

## Alternatives considered

Ignoring cleanup failures violates the receipt's meaning. Deleting the whole Job record loses original execution identity. Updating the receipt on every retry obscures the first completed acknowledgement.

## Regression verification

Make a payload subdirectory read-only and attempt reconciliation. Check that cleanup failure leaves the original record intact. Exercise wrong, exact and repeated acknowledgements, result retrieval and reconciliation of a real PRoot job.

## Residual risk

Partial cleanup may already have removed some files when another deletion fails; no receipt is fabricated and no job is replayed. New ACK cross-UID transport and App durable-result integration remain unverified. Legacy callers can still request reconciliation without proving App persistence, so the new product flow must use durable import followed by exact ACK.

## Related records

- [Result recovery gap](../evidence/development/proot-result-durable-recovery-gap.md)
- [Runtime lifecycle](../adr/runtime/001-execution-domains.md)
- [HXA-102](../completion-records/HXA-102.md)
