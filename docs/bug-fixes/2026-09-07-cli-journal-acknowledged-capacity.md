# Bug Fix: Acknowledged CLI journal records exhausted capacity

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: CLI Runtime journal retention

## Problem

A Runtime that had accumulated 128 completed Job directories rejected new requests even when their results had already been acknowledged. Both dedicated API29/36 emulators reached this limit during Goal recovery verification.

## Impact

Provider connection probes and new subscription requests failed permanently until journal storage was manually cleared. Clearing all journal records would destroy pending recovery evidence.

## Root cause

CodexModelJobStore.canAcceptNew counted every retained directory against the 128-entry limit. Acknowledgement deleted payloads but retained metadata indefinitely; there was no acknowledged-record expiry or capacity reclamation.

## Fix and invariants

Before admission and startup recovery, reclaim only valid terminal records carrying a reconciliation receipt. Remove receipts older than seven days, or the oldest acknowledged records when the entry/metadata budget needs space. Active, unacknowledged and undecodable records remain protected and count against capacity. A failed deletion fails closed. This implements bounded acknowledged tombstones under ADR-RUNTIME-001; seven days is a maximum, not a guaranteed minimum retention period.

## Alternatives considered

Increasing the cap merely postpones exhaustion. Removing all terminal records could discard unread results. Clearing application data would also affect unrelated account configuration and was not used.

## Regression verification

`CodexJournalRetentionTest` fills the journal and checks oldest acknowledged eviction, expiry cleanup, preservation of fresh and unacknowledged records, and rejection at an all-unacknowledged cap. Use synthetic debug models to kill the owner during a running Job and after a successful result, then recover through the production Goal path.

## Residual risk

A journal containing only active or unacknowledged records can still refuse admission by design. Thirty-day unacknowledged evidence-expired markers remain a separate implementation follow-up; this fix never silently deletes those records. Old acknowledged Job IDs may be absent after reclamation, and clients must not resubmit them automatically. No physical-device or long-soak claim is made.

## Related records

- [Runtime lifecycle](../adr/runtime/001-execution-domains.md)
- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
